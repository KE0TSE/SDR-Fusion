/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.broadcast.p25;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dsheirer.audio.broadcast.BroadcastState;
import io.github.dsheirer.audio.call.CallLegId;
import io.github.dsheirer.audio.call.CallLegSource;
import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.configuration.ChannelConfigurationPolicy.ChannelKind;
import io.github.dsheirer.module.decode.DecoderType;
import io.github.dsheirer.module.decode.p25.audio.P25VoiceEvent;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDU1Message;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDU2Message;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDUMessage;
import io.github.dsheirer.module.decode.traffic.TrunkedIdentityDomain;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.MembershipKey;
import java.nio.channels.spi.SelectorProvider;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class P25ReflectorBroadcasterTest
{
    private static final int GROUP = 1201;
    private static final int RADIO = 123456;

    @Test void aliasesAreOptInAndRefreshOnReadWithoutAffectingHosts() throws Exception
    {
        for(boolean publish: new boolean[]{false, true})
        {
            var config = new P25ReflectorConfiguration();
            config.setChannelConfigurationId(UUID.randomUUID().toString());
            config.setAliasListId(17);
            assertFalse(config.isPublishAliases());
            config.setPublishAliases(publish);
            try(var tcp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
                config.setPort(tcp.getLocalPort());
            }
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            var reflector = new P25ReflectorBroadcaster(config, () -> false, (channel, list) -> {
                assertEquals(config.getChannelConfigurationId(), channel);
                assertEquals(17L, list);
                int count = reads.incrementAndGet();
                if(count == 3) throw new IllegalStateException("Private source detail");
                return Map.of("system", "p25:abcde:123", "aliases", Map.of("123456", count == 1 ? "Engine" : "Rescue"));
            });
            reflector.update(Map.of(), true);
            try(var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build())
            {
                reflector.start();
                await(() -> reflector.getBroadcastState() == BroadcastState.CONNECTED);
                URI base = URI.create("http://127.0.0.1:" + config.getPort());
                var hosts = HttpRequest.newBuilder(base.resolve("/P25Hosts.json")).build();
                var aliases = HttpRequest.newBuilder(base.resolve("/P25Aliases.json")).build();
                var body = HttpResponse.BodyHandlers.ofString();
                var json = new ObjectMapper();
                var directory = json.readTree(http.send(hosts, body).body());
                assertTrue(directory.path("reflectors").isArray());
                assertEquals(publish, directory.has("aliases"));
                assertEquals(0, reads.get());
                if(!publish)
                {
                    assertEquals(404, http.send(aliases, body).statusCode());
                    assertEquals(0, reads.get());
                    continue;
                }
                assertEquals("P25Aliases.json", directory.get("aliases").textValue());
                var first = http.send(aliases, body);
                assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("Engine", json.readTree(first.body()).at("/aliases/123456").textValue());
                assertEquals("Rescue", json.readTree(http.send(aliases, body).body()).at("/aliases/123456").textValue());
                var unavailable = http.send(aliases, body);
                assertEquals(503, unavailable.statusCode());
                assertTrue(unavailable.body().isEmpty());
                assertEquals(200, http.send(hosts, body).statusCode());
                assertEquals(404, http.send(HttpRequest.newBuilder(base.resolve("/P25Aliases.json/extra")).build(), body).statusCode());
                reflector.update(Map.of(), false);
                assertFalse(json.readTree(http.send(hosts, body).body()).has("aliases"));
                assertEquals(404, http.send(aliases, body).statusCode());
                assertEquals(3, reads.get());
            }
            finally
            {
                reflector.stop();
            }
        }
    }

    @Test void aStalledOutputCannotBlockTheDecoder() throws Exception
    {
        var config = new P25ReflectorConfiguration();
        config.setChannelConfigurationId(UUID.randomUUID().toString());
        config.setAliasListId(17);
        var ready = new CountDownLatch(1);
        var reflector = new P25ReflectorBroadcaster(config, () -> {
            try { ready.await(); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            return false;
        }, null);
        reflector.update(Map.of(GROUP, new P25ReflectorConfiguration.Route(GROUP, 41000, "Dispatch")), true);
        var event = new P25VoiceEvent(new CallLegId(1, 1, 0), source(config.getChannelConfigurationId(), 17),
            GROUP, RADIO, new LDU1Message(new CorrectedBinaryMessage(1568), 0x123, System.currentTimeMillis()));
        try(var tcp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()))
        {
            config.setPort(tcp.getLocalPort());
            reflector.start();
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                for(int i = 0; i < 256; i++) reflector.offer(event);
            });
            assertTrue(reflector.getAudioErrorCount() > 0);
            assertEquals(256, reflector.getAudioQueueSize() + reflector.getAudioErrorCount());
        }
        finally
        {
            ready.countDown();
            reflector.stop();
        }
    }

    @Test void overflowBeforeFirstPlayoutDoesNotCountAQueuedCall() throws Exception
    {
        var reflector = new P25ReflectorBroadcaster(new P25ReflectorConfiguration(), () -> false, null);
        try(var channel = new TestChannel())
        {
            var endpoint = reflector.new Endpoint(new P25ReflectorConfiguration.Route(GROUP, 41000, "Test"), channel);
            endpoint.control();
            // The worker drains events before ticking. A fourth fresh block discards the first three.
            var event = voiceEvent();
            for(int i = 0; i < 4; i++) endpoint.accept(event, 0);
            endpoint.tick(0);
            assertEquals(1, reflector.getAgedOffAudioCount());
            assertEquals(0, channel.voiceAttempts);
            assertEquals(0, reflector.getStreamedAudioCount());
        }
    }

    @Test void onlyAcceptedVoiceCountsEvenWhenEndPacketsSucceed() throws Exception
    {
        var reflector = new P25ReflectorBroadcaster(new P25ReflectorConfiguration(), () -> false, null);
        try(var channel = new TestChannel())
        {
            var endpoint = reflector.new Endpoint(new P25ReflectorConfiguration.Route(GROUP, 41000, "Test"), channel);
            endpoint.control();
            channel.acceptOne = true;
            endpoint.accept(voiceEvent(), 0);
            endpoint.tick(0);
            endpoint.finish();
            assertEquals(1, reflector.getStreamedAudioCount());

            // The next call gets only zero-byte results. The previous success must not carry over.
            endpoint.accept(voiceEvent(), 0);
            endpoint.tick(0);
            endpoint.finish();
            assertEquals(1, reflector.getStreamedAudioCount());

            channel.failVoice = true;
            endpoint.accept(voiceEvent(), 0);
            endpoint.tick(0);
            endpoint.finish();
            assertEquals(27, channel.voiceAttempts);
            assertEquals(3, channel.ends);
            assertEquals(9, reflector.getAudioErrorCount());
            assertEquals(1, reflector.getStreamedAudioCount());
        }
    }

    private static P25VoiceEvent voiceEvent()
    {
        return new P25VoiceEvent(new CallLegId(1, 1, 0), source(UUID.randomUUID().toString(), 17), GROUP, RADIO,
            new LDU1Message(new CorrectedBinaryMessage(1568), 0x123, System.currentTimeMillis()));
    }

    @Test void idleDirectoryAndLiveVoiceFollowTheSameAssignment() throws Exception
    {
        var local = InetAddress.getByName("127.0.0.1");
        var config = new P25ReflectorConfiguration();
        config.setChannelConfigurationId(UUID.randomUUID().toString());
        config.setAliasListId(17);
        config.setEnabled(true);
        config.setName("Loopback");
        try(var tcp = new ServerSocket(0, 1, local); var udp = new DatagramSocket(0, local);
            var other = new DatagramSocket(0, local))
        {
            config.setPort(tcp.getLocalPort());
            config.setFirstUdpPort(Math.min(udp.getLocalPort(), other.getLocalPort()));
            config.setLastUdpPort(Math.max(udp.getLocalPort(), other.getLocalPort()));
        }
        int port = config.getFirstUdpPort();
        var reflector = new P25ReflectorBroadcaster(config, () -> false, null);
        reflector.update(Map.of(GROUP, new P25ReflectorConfiguration.Route(GROUP, port, "Transit"),
            GROUP + 1, new P25ReflectorConfiguration.Route(GROUP + 1, config.getLastUdpPort(), "Dispatch")), true);
        try(var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
            var first = new DatagramSocket(0, local); var second = new DatagramSocket(0, local))
        {
            reflector.start();
            await(() -> reflector.getBroadcastState() == BroadcastState.CONNECTED);
            JsonNode rows = directory(http, config.getPort());
            assertEquals(2, rows.size());
            var row = rows.get(0);
            assertEquals(GROUP, row.get("designator").intValue());
            assertEquals("Transit", row.get("name").textValue());
            assertEquals("Loopback", row.get("sponsor").textValue());
            assertEquals(GROUP + 1, rows.get(1).get("designator").intValue());
            assertEquals("Dispatch", rows.get(1).get("name").textValue());
            assertEquals("Loopback", rows.get(1).get("sponsor").textValue());
            assertEquals("Transit", reflector.status().talkgroups().getFirst().name());
            assertEquals(local.getHostAddress(), row.get("ipv4").textValue());
            assertEquals(port, row.get("port").intValue());
            poll(first, local, port, "N0CALL");
            poll(second, local, port, "N1CALL");

            byte[] returned = P25ReflectorPacket.voice(RADIO, GROUP, 0, new byte[11]);
            first.send(new DatagramPacket(returned, returned.length));
            var source = source(config.getChannelConfigurationId(), 17);
            var leg = new CallLegId(1, 1, 0);
            long now = System.currentTimeMillis();
            var wrong = new LDU1Message(new CorrectedBinaryMessage(1568), 0x123, now);
            for(var other: new CallLegSource[]{source(UUID.randomUUID().toString(), 17),
                source(config.getChannelConfigurationId(), 18)})
                reflector.offer(new P25VoiceEvent(leg, other, GROUP, RADIO, wrong));
            reflector.offer(new P25VoiceEvent(leg, source, GROUP, RADIO,
                new LDU1Message(new CorrectedBinaryMessage(1568), 0x123, now - 2_000)));
            second.setSoTimeout(150);
            assertThrows(SocketTimeoutException.class, () -> receive(second));
            await(() -> reflector.getAgedOffAudioCount() == 1);
            assertEquals(0, reflector.getStreamedAudioCount());
            second.setSoTimeout(2_000);

            // Known transmitted IMBE vectors from ImbeAdapterTest. Enqueue both LDUs together to exercise pacing.
            var one = voiceBits("751A1E8BFFF7BA782328B33789A23B9F833D");
            var two = voiceBits("6862E95DE2E82E83E3D981F9BE23B18EF004");
            var hex = HexFormat.of();
            byte[] word1 = hex.parseHex("7FAC5FE5EBA4CFFE963858");
            byte[] word2 = hex.parseHex("040CFD7BFB7DF37B399E4C");
            now = System.currentTimeMillis();
            long[] received = new long[18];
            reflector.offer(new P25VoiceEvent(leg, source, GROUP, RADIO, new LDU1Message(one, 0x123, now)));
            reflector.offer(new P25VoiceEvent(new CallLegId(2, 1, 0), source, GROUP, RADIO + 1,
                new LDU1Message(two, 0x123, now)));
            reflector.offer(new P25VoiceEvent(leg, source, GROUP, RADIO, new LDU2Message(two, 0x123, now + 180)));
            reflector.offer(new P25VoiceEvent(leg, source, GROUP, RADIO, null));
            for(int i = 0; i < 18; i++)
            {
                byte[] expected = P25ReflectorPacket.voice(RADIO, GROUP, i, i < 9 ? word1 : word2);
                assertArrayEquals(expected, receive(first));
                received[i] = System.nanoTime();
                assertArrayEquals(expected, receive(second));
            }
            // Each LDU travels as nine separate datagrams together. The worker
            // must still keep two already queued LDUs a block interval apart.
            for(int i: new int[]{0, 9})
            {
                assertTrue(received[i + 8] - received[i] < Duration.ofMillis(100).toNanos(),
                    "Worker still spaces the words inside an LDU");
            }
            assertTrue(received[9] - received[0] >= Duration.ofMillis(140).toNanos(),
                "Queued LDUs were released together");
            assertArrayEquals(P25ReflectorPacket.end(), receive(first));
            assertArrayEquals(P25ReflectorPacket.end(), receive(second));
            await(() -> reflector.getStreamedAudioCount() == 1);
            reflector.update(Map.of(), true);
            await(() -> reflector.status().talkgroups().isEmpty());
            assertTrue(directory(http, config.getPort()).isEmpty());
            try(var released = new DatagramSocket(port, local)) { assertTrue(released.isBound()); }
        }
        finally
        {
            reflector.stop();
        }
    }

    private static void await(BooleanSupplier ready) throws InterruptedException
    {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while(!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(ready.getAsBoolean());
    }

    private static CallLegSource source(String channel, long list)
    {
        return new CallLegSource(DecoderType.P25_PHASE1, channel, "Transit", null, list, null,
            TrunkedIdentityDomain.STANDARD, ChannelKind.TRUNKED, true);
    }

    private static CorrectedBinaryMessage voiceBits(String transmitted)
    {
        var bits = new CorrectedBinaryMessage(1568);
        var word = BinaryMessage.from(HexFormat.of().parseHex(transmitted));
        for(int offset: new int[]{LDUMessage.IMBE_FRAME_1, LDUMessage.IMBE_FRAME_2, LDUMessage.IMBE_FRAME_3,
            LDUMessage.IMBE_FRAME_4, LDUMessage.IMBE_FRAME_5, LDUMessage.IMBE_FRAME_6, LDUMessage.IMBE_FRAME_7,
            LDUMessage.IMBE_FRAME_8, LDUMessage.IMBE_FRAME_9}) bits.load(offset, word);
        return bits;
    }

    private static JsonNode directory(HttpClient http, int port) throws Exception
    {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/P25Hosts.json"))
            .timeout(Duration.ofSeconds(2)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        JsonNode rows = new ObjectMapper().readTree(response.body()).get("reflectors");
        assertTrue(rows.isArray());
        return rows;
    }

    private static void poll(DatagramSocket socket, InetAddress local, int port, String callsign) throws Exception
    {
        socket.connect(local, port);
        socket.setSoTimeout(2_000);
        byte[] poll = " %-10s".formatted(callsign).getBytes(StandardCharsets.US_ASCII);
        poll[0] = (byte)0xF0;
        socket.send(new DatagramPacket(poll, poll.length));
        byte[] reply = receive(socket);
        assertEquals((byte)0xF0, reply[0]);
        assertTrue(P25ReflectorPacket.isControl(reply, reply.length));
    }

    private static byte[] receive(DatagramSocket socket) throws Exception
    {
        var packet = new DatagramPacket(new byte[64], 64);
        socket.receive(packet);
        return Arrays.copyOf(packet.getData(), packet.getLength());
    }

    /** One simulated listener, with deterministic nonblocking send results and no network I/O. */
    private static final class TestChannel extends DatagramChannel
    {
        int voiceAttempts, ends;
        boolean acceptOne, failVoice;

        TestChannel() { super(SelectorProvider.provider()); }

        @Override public SocketAddress receive(ByteBuffer data)
        {
            data.put((byte)0xF0).put("N0CALL    ".getBytes(StandardCharsets.US_ASCII));
            return new InetSocketAddress(InetAddress.getLoopbackAddress(), 12345);
        }

        @Override public int send(ByteBuffer data, SocketAddress destination) throws IOException
        {
            int kind = data.get(0) & 0xFF;
            if(kind == 0x80) ends++;
            else if(kind != 0xF0)
            {
                voiceAttempts++;
                if(failVoice) throw new IOException("Simulated voice send failure");
                if(!acceptOne) return 0;
                acceptOne = false;
            }
            int count = data.remaining();
            data.position(data.limit());
            return count;
        }

        @Override protected void implCloseSelectableChannel() {}
        @Override protected void implConfigureBlocking(boolean block) { throw new AssertionError(); }
        @Override public DatagramChannel bind(SocketAddress address) { throw new AssertionError(); }
        @Override public DatagramChannel connect(SocketAddress address) { throw new AssertionError(); }
        @Override public DatagramChannel disconnect() { throw new AssertionError(); }
        @Override public DatagramSocket socket() { throw new AssertionError(); }
        @Override public boolean isConnected() { throw new AssertionError(); }
        @Override public SocketAddress getLocalAddress() { throw new AssertionError(); }
        @Override public SocketAddress getRemoteAddress() { throw new AssertionError(); }
        @Override public <T> T getOption(SocketOption<T> option) { throw new AssertionError(); }
        @Override public <T> DatagramChannel setOption(SocketOption<T> option, T value) { throw new AssertionError(); }
        @Override public Set<SocketOption<?>> supportedOptions() { throw new AssertionError(); }
        @Override public MembershipKey join(InetAddress group, NetworkInterface nic) { throw new AssertionError(); }
        @Override public MembershipKey join(InetAddress group, NetworkInterface nic, InetAddress source)
        { throw new AssertionError(); }
        @Override public int read(ByteBuffer data) { throw new AssertionError(); }
        @Override public int write(ByteBuffer data) { throw new AssertionError(); }
        @Override public long read(ByteBuffer[] buffers, int offset, int length) { throw new AssertionError(); }
        @Override public long write(ByteBuffer[] buffers, int offset, int length) { throw new AssertionError(); }
    }
}
