/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.broadcast.p25;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.dsheirer.audio.broadcast.AbstractAudioBroadcaster;
import io.github.dsheirer.audio.broadcast.AudioRecording;
import io.github.dsheirer.audio.broadcast.BroadcastState;
import io.github.dsheirer.audio.broadcast.p25.P25ReflectorConfiguration.Route;
import io.github.dsheirer.audio.call.CallLegId;
import io.github.dsheirer.audio.codec.mbe.decrypt.ImbeAdapter;
import io.github.dsheirer.audio.codec.mbe.decrypt.VoiceFrameDecryptionException;
import io.github.dsheirer.module.decode.p25.audio.P25VoiceEvent;
import io.github.dsheirer.stats.WebListener;
import io.github.dsheirer.util.concurrent.BoundedMpscReferenceQueue;
import io.github.dsheirer.web.http.EmbeddedHttpServerPolicy;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** One output worker owns the sockets, client leases and independent talkgroup clocks. */
public final class P25ReflectorBroadcaster extends AbstractAudioBroadcaster<P25ReflectorConfiguration>
{
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DIRECTORY = "/P25Hosts.json";
    private static final String ALIASES = "/P25Aliases.json";
    @FunctionalInterface
    public interface AliasDirectory
    {
        Map<String,Object> read(String channelConfigurationId, long aliasListId);
    }
    private static final int WORDS_PER_LDU = 9;
    private static final long FRAME_NS = 20_000_000L;
    private static final long LDU_NS = WORDS_PER_LDU * FRAME_NS;
    private static final long TIMEOUT_MS = 500;
    private static final long TIMEOUT_NS = TIMEOUT_MS * 1_000_000L;
    private final BoundedMpscReferenceQueue<P25VoiceEvent> mVoice = new BoundedMpscReferenceQueue<>(128);
    private final AtomicInteger mDropped = new AtomicInteger();
    private final BooleanSupplier mNetworkAccess;
    private final AliasDirectory mAliasDirectory;
    private final Map<Integer,Endpoint> mEndpoints = new TreeMap<>();
    private volatile Selection mSelection = new Selection(Map.of(), false);
    private volatile Status mStatus;
    private volatile boolean mRunning;
    private Thread mWorker;

    private record Selection(Map<Integer,Route> routes, boolean sourceAvailable) {}
    public record Status(int directoryPort, int clients, List<Talkgroup> talkgroups) {}
    public record Talkgroup(int talkgroup, int port, String name, int clients) {}

    public P25ReflectorBroadcaster(P25ReflectorConfiguration config, BooleanSupplier networkAccess,
                                   AliasDirectory aliasDirectory)
    {
        super(config);
        mNetworkAccess = networkAccess;
        mAliasDirectory = aliasDirectory;
        publishStatus();
    }

    public Status status() { return mStatus; }
    @Override public int getAudioQueueSize() { return mVoice.size(); }
    @Override public int getAudioErrorCount() { return super.getAudioErrorCount() + mDropped.get(); }
    @Override public boolean accepts(AudioRecording recording) { return false; }
    @Override public void receive(AudioRecording recording) { /* Live LDUs only. */ }

    public void update(Map<Integer,Route> routes, boolean sourceAvailable)
    {
        var selection = new Selection(Map.copyOf(routes), sourceAvailable);
        if(!selection.equals(mSelection)) mSelection = selection;
    }

    /** Decoder callback. No frame copying, socket access or per-client work. */
    public void offer(P25VoiceEvent event)
    {
        var config = getBroadcastConfiguration();
        if(mRunning && mSelection.routes().containsKey(event.talkgroup()) && event.radio() <= P25ReflectorPacket.MAX_RADIO_ID &&
            config.getAliasListId() == event.source().aliasListId() &&
            config.getChannelConfigurationId().equals(event.source().channelConfigurationId()) && !mVoice.offer(event))
            mDropped.incrementAndGet();
    }

    @Override public void start()
    {
        if(!getBroadcastConfiguration().isValid())
        {
            setBroadcastState(BroadcastState.CONFIGURATION_ERROR);
            return;
        }
        mRunning = true;
        mWorker = Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("p25-reflector").start(this::run);
    }

    @Override public void stop()
    {
        mRunning = false;
        if(mWorker != null)
        {
            try { mWorker.join(); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    @Override public void dispose() { stop(); }

    private void run()
    {
        try
        {
            EmbeddedHttpServerPolicy.configureBeforeServerInitialization();
            while(mRunning) listen(mNetworkAccess.getAsBoolean());
        }
        catch(IOException | RuntimeException e)
        {
            incrementErrorAudioCount();
            setBroadcastState(BroadcastState.ERROR);
        }
        finally
        {
            mRunning = false;
        }
    }

    private void listen(boolean networkAccess) throws IOException
    {
        HttpServer http = HttpServer.create(WebListener.createBindAddress(getBroadcastConfiguration().getPort(),
            networkAccess), 0);
        try(Selector selector = Selector.open())
        {
            http.createContext(DIRECTORY, this::directory);
            if(getBroadcastConfiguration().isPublishAliases()) http.createContext(ALIASES, this::directory);
            http.start();
            Selection applied = null;
            long expiryCheck = 0;
            while(mRunning && networkAccess == mNetworkAccess.getAsBoolean())
            {
                var selection = mSelection;
                if(applied != selection)
                {
                    reconcile(selector, selection, networkAccess);
                    applied = selection;
                }
                long now = System.nanoTime();
                for(int i = 0; i < mVoice.capacity(); i++)
                {
                    var event = mVoice.poll();
                    if(event == null) break;
                    var endpoint = mEndpoints.get(event.talkgroup());
                    if(endpoint != null) endpoint.accept(event, now);
                }
                long wait = 10_000_000L;
                boolean changed = false;
                for(Endpoint endpoint: mEndpoints.values())
                {
                    if(now >= expiryCheck)
                        changed |= endpoint.clients.values().removeIf(peer -> now - peer.poll > 30_000_000_000L);
                    wait = Math.min(wait, endpoint.tick(now));
                }
                if(now >= expiryCheck) expiryCheck = now + 1_000_000_000L;
                if(changed) publishStatus();
                selector.select(Math.max(1, (wait + 999_999) / 1_000_000));
                for(var key: selector.selectedKeys())
                {
                    try { ((Endpoint)key.attachment()).control(); }
                    catch(IOException e) { incrementErrorAudioCount(); }
                }
                selector.selectedKeys().clear();
            }
        }
        finally
        {
            http.stop(0);
            for(var endpoint: mEndpoints.values()) endpoint.close();
            mEndpoints.clear();
            mVoice.clear();
            publishStatus();
        }
    }

    private void reconcile(Selector selector, Selection selection, boolean networkAccess) throws IOException
    {
        var routes = selection.routes();
        var entries = mEndpoints.entrySet().iterator();
        while(entries.hasNext())
        {
            var entry = entries.next();
            if(!routes.containsKey(entry.getKey()))
            {
                entry.getValue().close();
                entries.remove();
            }
        }
        for(Route route: routes.values())
        {
            var existing = mEndpoints.get(route.talkgroup());
            if(existing != null)
            {
                existing.name = route.name();
                continue;
            }
            var socket = DatagramChannel.open();
            try
            {
                socket.configureBlocking(false);
                socket.bind(WebListener.createBindAddress(route.port(), networkAccess));
                var endpoint = new Endpoint(route, socket);
                socket.register(selector, SelectionKey.OP_READ, endpoint);
                mEndpoints.put(route.talkgroup(), endpoint);
            }
            catch(IOException e)
            {
                socket.close();
                incrementErrorAudioCount();
            }
        }
        publishStatus();
        setBroadcastState(!selection.sourceAvailable() ? BroadcastState.CONFIGURATION_ERROR :
            mEndpoints.size() == routes.size() ? BroadcastState.CONNECTED : BroadcastState.ERROR);
    }

    private void publishStatus()
    {
        var groups = mEndpoints.values().stream().map(e -> new Talkgroup(e.talkgroup, e.port, e.name,
            e.clients.size())).toList();
        mStatus = new Status(getBroadcastConfiguration().getPort(), groups.stream().mapToInt(Talkgroup::clients).sum(),
            groups);
    }

    private void directory(HttpExchange exchange) throws IOException
    {
        try(exchange)
        {
            var config = getBroadcastConfiguration();
            String path = exchange.getRequestURI().getPath();
            boolean publish = config.isPublishAliases() && mSelection.sourceAvailable() && mAliasDirectory != null;
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if(!"GET".equals(exchange.getRequestMethod()) || !(DIRECTORY.equals(path) || publish && ALIASES.equals(path)))
            {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if(ALIASES.equals(path))
            {
                // Only an explicit HTTP read touches the database, never voice delivery.
                Map<String,Object> snapshot;
                try
                {
                    snapshot = mAliasDirectory.read(config.getChannelConfigurationId(), config.getAliasListId());
                }
                catch(RuntimeException unavailable)
                {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                sendJson(exchange, snapshot);
                return;
            }
            // The address the gateway reached is usable even when listening on every interface.
            String host = exchange.getLocalAddress().getAddress().getHostAddress();
            String sponsor = getBroadcastConfiguration().getName();
            var entries = mStatus.talkgroups().stream().map(group ->
                Map.of("designator", group.talkgroup(), "name", group.name(), "sponsor", sponsor,
                    "ipv4", host, "port", group.port())).toList();
            sendJson(exchange, publish ? Map.of("reflectors", entries, "aliases", ALIASES.substring(1))
                : Map.of("reflectors", entries));
        }
    }

    private static void sendJson(HttpExchange exchange, Map<String,?> data) throws IOException
    {
        byte[] json = JSON.writeValueAsBytes(data);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, json.length);
        exchange.getResponseBody().write(json);
    }

    private static final class Peer
    {
        long poll;
        boolean listening;
    }

    final class Endpoint
    {
        final int talkgroup;
        final int port;
        String name;
        final DatagramChannel socket;
        final ByteBuffer input = ByteBuffer.allocate(12);
        final Map<SocketAddress,Peer> clients = new HashMap<>();
        final ArrayDeque<byte[][]> blocks = new ArrayDeque<>();
        CallLegId leg;
        int radio, index;
        long due, lastVoice;
        boolean ending;
        boolean sentVoice;

        Endpoint(Route route, DatagramChannel channel)
        {
            talkgroup = route.talkgroup();
            port = route.port();
            name = route.name();
            socket = channel;
        }

        void control() throws IOException
        {
            var address = socket.receive(input.clear());
            if(address == null || !P25ReflectorPacket.isControl(input.array(), input.position())) return;
            if(input.get(0) == (byte)0xF1)
            {
                if(clients.remove(address) != null) publishStatus();
                return;
            }
            var peer = clients.get(address);
            if(peer == null)
            {
                if(clients.size() >= 32) return;
                peer = new Peer();
                clients.put(address, peer);
                publishStatus();
            }
            peer.poll = System.nanoTime();
            socket.send(input.flip(), address);
        }

        void accept(P25VoiceEvent event, long now)
        {
            if(clients.isEmpty() || leg != null && !leg.equals(event.leg())) return;
            if(event.ldu() == null)
            {
                if(leg != null) ending = true;
                return;
            }
            // Allow the decoder's three-LDU batch, but never build a replay backlog.
            if(System.currentTimeMillis() - event.ldu().getTimestamp() > TIMEOUT_MS || blocks.size() >= 3)
            {
                incrementAgedOffAudioCount();
                finish();
                return;
            }
            if(leg != null && radio != event.radio()) finish();
            if(leg == null)
            {
                leg = event.leg();
                radio = event.radio();
                due = now;
            }
            lastVoice = now;
            try
            {
                var frames = event.ldu().copyIMBEFrames();
                byte[][] block = new byte[WORDS_PER_LDU][];
                for(int i = 0; i < block.length; i++) block[i] = ImbeAdapter.decode18ToPacked11(frames.get(i));
                blocks.add(block);
            }
            catch(VoiceFrameDecryptionException e)
            {
                incrementErrorAudioCount();
                finish();
            }
        }

        long tick(long now)
        {
            if(leg == null) return Long.MAX_VALUE;
            if(clients.isEmpty() || blocks.isEmpty() && (ending || now - lastVoice > TIMEOUT_NS))
            {
                finish();
                return Long.MAX_VALUE;
            }
            if(blocks.isEmpty()) return Long.MAX_VALUE;
            if(now >= due)
            {
                // A decoded LDU is already complete. Keep one datagram per word
                // and leave individual word playout to the receiving gateway.
                for(byte[] word: blocks.remove())
                {
                    sentVoice |= send(P25ReflectorPacket.voice(radio, talkgroup, index, word));
                    index = (index + 1) % (2 * WORDS_PER_LDU);
                }
                // Recover at most one frame per block after a delayed wakeup.
                due = Math.max(due + LDU_NS, now + LDU_NS - FRAME_NS);
            }
            return due - now;
        }

        private boolean send(byte[] packet)
        {
            boolean sent = false;
            for(var client: clients.entrySet())
            {
                if(packet[0] == 0x62) client.getValue().listening = true;
                if(!client.getValue().listening) continue;
                try { sent |= socket.send(ByteBuffer.wrap(packet), client.getKey()) > 0; }
                catch(IOException e) { incrementErrorAudioCount(); }
            }
            return sent;
        }

        void finish()
        {
            if(leg == null) return;
            send(P25ReflectorPacket.end());
            // A queued leg can be dropped before playout. An end packet alone is not voice delivery.
            if(sentVoice) incrementStreamedAudioCount();
            leg = null;
            index = 0;
            ending = false;
            sentVoice = false;
            blocks.clear();
        }

        void close() throws IOException
        {
            finish();
            socket.close();
        }
    }
}
