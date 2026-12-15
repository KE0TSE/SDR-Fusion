/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.broadcast.p25;

import io.github.dsheirer.alias.Alias;
import io.github.dsheirer.alias.AliasConfigurationSnapshot;
import io.github.dsheirer.alias.id.talkgroup.Talkgroup;
import io.github.dsheirer.alias.id.talkgroup.P25FullyQualifiedTalkgroup;
import io.github.dsheirer.audio.broadcast.BroadcastConfiguration;
import io.github.dsheirer.audio.broadcast.BroadcastServerType;
import io.github.dsheirer.audio.broadcast.StreamingConfigurationCodec;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.module.decode.p25.phase1.DecodeConfigP25;
import io.github.dsheirer.module.decode.p25.phase1.DecodeConfigP25Conventional;
import io.github.dsheirer.protocol.Protocol;
import io.github.dsheirer.source.config.SourceConfigTuner;
import io.github.dsheirer.source.config.SourceConfigTunerMultipleFrequency;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;

/** Saved listener settings. Only current explicit alias assignments activate reserved ports. */
public final class P25ReflectorConfiguration extends BroadcastConfiguration
{
    private static final int DIRECTORY_PORT = 40999;
    private static final int UDP_START = 41000;
    private static final int UDP_BLOCK_SIZE = 1000;
    private long mAliasListId;
    private String mChannelConfigurationId;
    private boolean mPublishAliases;
    private int mFirstUdpPort = UDP_START;
    private int mLastUdpPort = UDP_START + UDP_BLOCK_SIZE - 1;
    private Map<Integer,Integer> mReservations = Map.of();

    public P25ReflectorConfiguration()
    {
        setPort(DIRECTORY_PORT);
    }

    @Override public BroadcastServerType getBroadcastServerType() { return BroadcastServerType.P25_REFLECTOR; }

    @Override public BroadcastConfiguration copyOf()
    {
        var copy = StreamingConfigurationCodec.copy(this);
        copy.regenerateConfigurationId();
        copy.setEnabled(false);
        return copy;
    }

    public long getAliasListId() { return mAliasListId; }
    public void setAliasListId(long id) { mAliasListId = id; }
    public String getChannelConfigurationId() { return mChannelConfigurationId; }
    public void setChannelConfigurationId(String id) { mChannelConfigurationId = id; }
    public boolean isPublishAliases() { return mPublishAliases; }
    public void setPublishAliases(boolean publish) { mPublishAliases = publish; }
    public int getFirstUdpPort() { return mFirstUdpPort; }
    public void setFirstUdpPort(int port) { mFirstUdpPort = port; }
    public int getLastUdpPort() { return mLastUdpPort; }
    public void setLastUdpPort(int port) { mLastUdpPort = port; }
    public Map<Integer,Integer> getReservations() { return mReservations; }
    public void setReservations(Map<Integer,Integer> reservations) { mReservations = Map.copyOf(reservations); }

    public record PortConflict(String message, int port, int firstUdpPort, int lastUdpPort) {}

    /** Disabled destinations keep their ports. A saved conflict can be repaired without moving the other range. */
    public PortConflict portConflict(Collection<BroadcastConfiguration> destinations)
    {
        BitSet http = new BitSet(), udpBlocks = new BitSet();
        String directoryOwner = null, rangeOwner = null;
        for(var destination: destinations)
        {
            if(!(destination instanceof P25ReflectorConfiguration other) ||
                other.getConfigurationId().equals(getConfigurationId())) continue;
            http.set(other.getPort());
            udpBlocks.set(other.getFirstUdpPort() / UDP_BLOCK_SIZE, other.getLastUdpPort() / UDP_BLOCK_SIZE + 1);
            if(other.getPort() == getPort()) directoryOwner = other.getName();
            if(other.getFirstUdpPort() <= mLastUdpPort && other.getLastUdpPort() >= mFirstUdpPort)
                rangeOwner = other.getName();
        }
        if(directoryOwner == null && rangeOwner == null) return null;

        int port = directoryOwner == null ? getPort() : http.previousClearBit(DIRECTORY_PORT);
        int first = mFirstUdpPort, last = mLastUdpPort;
        if(rangeOwner != null)
        {
            first = udpBlocks.nextClearBit(UDP_START / UDP_BLOCK_SIZE) * UDP_BLOCK_SIZE;
            last = first + UDP_BLOCK_SIZE - 1;
            if(last > 65535)
                throw new IllegalArgumentException("No free 1,000-port UDP range remains above 40999");
        }
        String message = directoryOwner != null ? "Directory HTTP port " + getPort() + " is reserved by “" + directoryOwner + "”." :
            "The UDP range overlaps ports reserved by “" + rangeOwner + "”.";
        return new PortConflict(message, port, first, last);
    }

    public void validateListener()
    {
        if(getPort() < 1 || getPort() > 65535 || mFirstUdpPort < 1 || mLastUdpPort > 65535 ||
            mFirstUdpPort > mLastUdpPort)
            throw new IllegalArgumentException("Choose a valid directory port and UDP port range");
    }

    @Override public boolean isValid()
    {
        try { validateListener(); }
        catch(IllegalArgumentException e) { return false; }
        return mAliasListId > 0 && mChannelConfigurationId != null && !mChannelConfigurationId.isBlank();
    }

    public static boolean eligible(Channel channel)
    {
        return channel.isStandardChannel() && (channel.getDecodeConfiguration() instanceof DecodeConfigP25 ||
            channel.getDecodeConfiguration() instanceof DecodeConfigP25Conventional) &&
            (channel.getSourceConfiguration() instanceof SourceConfigTuner ||
                channel.getSourceConfiguration() instanceof SourceConfigTunerMultipleFrequency);
    }

    public boolean hasSource(Collection<Channel> channels)
    {
        return channels.stream().anyMatch(c -> c.getConfigurationId().equals(mChannelConfigurationId) &&
            c.getAliasListId() == mAliasListId && eligible(c));
    }

    public boolean accepts(Alias alias)
    {
        return mAliasListId > 0 && alias.getAliasListId() == mAliasListId &&
            alias.getMatchIdentifier() instanceof Talkgroup tg && !(tg instanceof P25FullyQualifiedTalkgroup) &&
            (tg.getProtocol() == Protocol.APCO25 || tg.getProtocol() == Protocol.APCO25_PHASE2) &&
            tg.getValue() > 0 && tg.getValue() <= 65534;
    }

    /** Run before commit from either editor. Removing an assignment reserves its port for that same TGID. */
    public Map<Integer,Integer> reserve(AliasConfigurationSnapshot proposed)
    {
        String id = getConfigurationId();
        for(var list: proposed.definitions())
        {
            if(list.getUnmatchedTalkgroupPolicy().getStreamDestinations().stream().anyMatch(d -> id.equals(d.getConfigurationId())) ||
                list.getNewAliasBehavior().getStreamDestinations().stream().anyMatch(d -> id.equals(d.getConfigurationId())))
                throw new IllegalArgumentException("Assign individual P25 talkgroups to a reflector instead of list defaults");
        }
        Map<Integer,Integer> ports = new TreeMap<>(mReservations);
        ports.values().removeIf(port -> port < mFirstUdpPort || port > mLastUdpPort);
        var used = new HashSet<>(ports.values());
        int next = mFirstUdpPort;
        for(Alias alias: proposed.aliases())
        {
            if(!alias.hasBroadcastConfiguration(id)) continue;
            if(!accepts(alias))
                throw new IllegalArgumentException("Assign only individual P25 talkgroups from the reflector’s Alias List");
            int tg = ((Talkgroup)alias.getMatchIdentifier()).getValue();
            if(ports.containsKey(tg)) continue;
            while(used.contains(next)) next++;
            if(next > mLastUdpPort)
                throw new IllegalArgumentException("Expand the reflector UDP port range to reserve more talkgroups");
            ports.put(tg, next++);
        }
        return Map.copyOf(ports);
    }

    public record Route(int talkgroup, int port, String name) {}

    public Map<Integer,Route> routes(Collection<Alias> aliases)
    {
        Map<Integer,Route> routes = new TreeMap<>();
        for(Alias alias: aliases)
        {
            if(!alias.hasBroadcastConfiguration(getConfigurationId()) || !accepts(alias)) continue;
            int tg = ((Talkgroup)alias.getMatchIdentifier()).getValue();
            Integer port = mReservations.get(tg);
            if(port != null) routes.put(tg, new Route(tg, port, alias.getName()));
        }
        return Map.copyOf(routes);
    }
}
