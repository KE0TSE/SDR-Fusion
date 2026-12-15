/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.codec.mbe;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dsheirer.alias.Alias;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.alias.AliasListDefinition;
import io.github.dsheirer.alias.AliasListFamily;
import io.github.dsheirer.alias.id.AliasID;
import io.github.dsheirer.alias.id.radio.Radio;
import io.github.dsheirer.alias.id.talkgroup.Talkgroup;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.identifier.IdentifierUpdateNotification;
import io.github.dsheirer.identifier.IdentifierUpdateNotification.Operation;
import io.github.dsheirer.module.decode.dmr.audio.DMRCallSequenceRecorder;
import io.github.dsheirer.module.decode.dmr.identifier.DMRRadio;
import io.github.dsheirer.module.decode.dmr.identifier.DMRTalkgroup;
import io.github.dsheirer.module.decode.dmr.message.data.header.VoiceHeader;
import io.github.dsheirer.module.decode.dmr.message.data.lc.LCOpcode;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.UnitToUnitVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.CapacityMaxVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.CapacityPlusEncryptedVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.CapacityPlusWideAreaVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.MotorolaGroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.terminator.Terminator;
import io.github.dsheirer.module.decode.dmr.message.voice.VoiceAMessage;
import io.github.dsheirer.module.decode.dmr.sync.DMRSyncPattern;
import io.github.dsheirer.preference.UserPreferences;
import io.github.dsheirer.preference.directory.DirectoryPreference;
import io.github.dsheirer.protocol.Protocol;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmrMbeAliasRecordingTest
{
    @TempDir Path directory;
    private final AliasList aliases = new AliasList(new AliasListDefinition("Test", AliasListFamily.DMR));

    @Test void capacityMax() throws Exception
    {
        checkAliases(LCOpcode.FULL_CAPACITY_MAX_GROUP_VOICE_CHANNEL_USER, 123456, 234567);
    }

    @Test void capacityPlusEncryptedOpcodeStillUsesVoiceServiceOptions() throws Exception
    {
        checkAliases(LCOpcode.FULL_CAPACITY_PLUS_ENCRYPTED_VOICE_CHANNEL_USER, 12345, 23456);
    }

    @Test void capacityPlusWideArea() throws Exception
    {
        checkAliases(LCOpcode.FULL_CAPACITY_PLUS_WIDE_AREA_VOICE_CHANNEL_USER, 12345, 92);
    }

    private void checkAliases(LCOpcode opcode, int otherRadio, int otherGroup) throws Exception
    {
        select(new Radio(Protocol.DMR, 77));
        select(new Talkgroup(Protocol.DMR, 91));
        var saved = record(async -> {
            call(async, opcode, 1000, 1, 77, otherGroup, true);  // Sender only
            call(async, opcode, 2000, 2, otherRadio, 91, false); // Destination only
            async.getMessageListener().receive(new Terminator(DMRSyncPattern.BASE_STATION_DATA,
                new CorrectedBinaryMessage(288), null, null, 2500, 1, null));
            call(async, opcode, 3000, 1, 91, 77, true); // IDs reversed, neither matches
        });
        assertEquals(2, saved.size());
        checkRecording(saved, 1, 77, otherGroup, true, "GROUP");
        checkRecording(saved, 2, otherRadio, 91, false, "GROUP");
    }

    @Test void selectingOnlyTheSecondGroupSavesNoneOfTheFirstGroupsFrames() throws Exception
    {
        select(new Talkgroup(Protocol.DMR, 92));
        var group = LCOpcode.FULL_MOTOROLA_GROUP_VOICE_CHANNEL_USER;
        var saved = record(async -> {
            call(async, group, 1000, 1, 77, 91, true);
            call(async, group, 2000, 1, 77, 92, false);
        });
        assertEquals(1, saved.size());
        var frames = checkRecording(saved, 1, 77, 92, false, "GROUP");
        assertEquals(2060, frames.get(0).required("time").longValue());
        assertEquals(2160, frames.get(5).required("time").longValue());
    }

    @Test void nextPrivateCallCannotHideSelectedGroupWithSameId() throws Exception
    {
        checkDestinationChange(true, true);
    }

    @Test void nextGroupCallCannotHideSelectedRadioWithSameId() throws Exception
    {
        checkDestinationChange(false, false);
    }

    @Test void selectingTheNextRadioDoesNotSaveAnEarlierGroupWithTheSameId() throws Exception
    {
        checkDestinationChange(true, false);
    }

    private void checkDestinationChange(boolean groupFirst, boolean selectGroup) throws Exception
    {
        select(selectGroup ? new Talkgroup(Protocol.DMR, 91) : new Radio(Protocol.DMR, 91));
        var group = LCOpcode.FULL_MOTOROLA_GROUP_VOICE_CHANNEL_USER;
        var radio = LCOpcode.FULL_MOTOROLA_UNIT_TO_UNIT_VOICE_CHANNEL_USER;
        var saved = record(async -> {
            var updates = async.getIdentifierUpdateListener();
            var first = groupFirst ? DMRTalkgroup.create(91) : DMRRadio.createTo(91);
            var next = groupFirst ? DMRRadio.createTo(91) : DMRTalkgroup.create(91);
            updates.receive(new IdentifierUpdateNotification(first, Operation.ADD, 1));
            call(async, groupFirst ? group : radio, 1000, 1, 77, 91, true);
            // No terminator. Decoder identifiers already describe the next call when its header arrives.
            updates.receive(new IdentifierUpdateNotification(first, Operation.REMOVE, 1));
            updates.receive(new IdentifierUpdateNotification(next, Operation.ADD, 1));
            call(async, groupFirst ? radio : group, 2000, 1, 78, 91, false);
        });
        assertEquals(1, saved.size());
        boolean firstSelected = groupFirst == selectGroup;
        checkRecording(saved, 1, firstSelected ? 77 : 78, 91, firstSelected, selectGroup ? "GROUP" : "INDIVIDUAL");
    }

    private void select(AliasID id)
    {
        var alias = new Alias("Selected " + id.getClass().getSimpleName());
        alias.setMatchIdentifier(id);
        alias.setRecordMbe(true);
        alias.setRecordable(false);
        aliases.addAlias(alias);
    }

    private List<Path> record(Consumer<AsyncMbeRecorder> calls) throws Exception
    {
        var preferences = new UserPreferences()
        {
            private final DirectoryPreference recording = new DirectoryPreference(type -> {})
            { @Override public Path getDirectoryRecording() { return directory; } };
            @Override public DirectoryPreference getDirectoryPreference() { return recording; }
        };
        var recorder = new DMRCallSequenceRecorder(preferences, 451000000, "Test", "Test");
        var async = new AsyncMbeRecorder(recorder, aliases, false);
        async.start();
        try { calls.accept(async); }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        try(var files = Files.list(directory)) { return files.toList(); }
    }

    private static void call(AsyncMbeRecorder async, LCOpcode opcode, long start, int slot, int from, int to,
                             boolean encrypted)
    {
        var bits = new CorrectedBinaryMessage(72);
        bits.load(0, 8, opcode.getValue());
        bits.load(8, 8, opcode.getVendor().getValue());
        bits.load(16, 8, encrypted ? 0x40 : 0);
        bits.load(24, 24, to);
        bits.load(48, 24, from);
        // Exercise header metadata on slot 1 and late embedded link control on slot 2.
        long time = slot == 1 ? start : start + 120;
        var control = switch(opcode)
        {
            case FULL_MOTOROLA_GROUP_VOICE_CHANNEL_USER -> new MotorolaGroupVoiceChannelUser(bits, time, slot);
            case FULL_MOTOROLA_UNIT_TO_UNIT_VOICE_CHANNEL_USER -> new UnitToUnitVoiceChannelUser(bits, time, slot);
            case FULL_CAPACITY_MAX_GROUP_VOICE_CHANNEL_USER -> new CapacityMaxVoiceChannelUser(bits, time, slot);
            case FULL_CAPACITY_PLUS_ENCRYPTED_VOICE_CHANNEL_USER -> new CapacityPlusEncryptedVoiceChannelUser(bits, time, slot);
            case FULL_CAPACITY_PLUS_WIDE_AREA_VOICE_CHANNEL_USER -> new CapacityPlusWideAreaVoiceChannelUser(bits, time, slot);
            default -> throw new AssertionError(opcode);
        };
        var messages = async.getMessageListener();
        if(slot == 1) messages.receive(new VoiceHeader(DMRSyncPattern.BASE_STATION_DATA,
            new CorrectedBinaryMessage(288), null, null, start, slot, control));
        for(int burst = 1; burst <= 2; burst++)
        {
            messages.receive(new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE,
                new CorrectedBinaryMessage(288), null, start + 60L * burst, slot)
            { @Override public boolean isValid() { return true; } });
        }
        if(slot == 2) messages.receive(control);
    }

    private static JsonNode checkRecording(List<Path> files, int slot, int from, int to, boolean encrypted,
                                           String type) throws Exception
    {
        String suffix = "_TS" + slot + "_" + to + "_" + from + (encrypted ? "_encrypted" : "") + ".mbe";
        Path file = files.stream().filter(path -> path.getFileName().toString().endsWith(suffix))
            .findFirst().orElseThrow(() -> new AssertionError("Expected " + suffix + " in " + files));
        var json = new ObjectMapper().readTree(file.toFile());
        assertEquals(type, json.path("call_type").asText());
        assertEquals(Integer.toString(from), json.path("from").asText());
        assertEquals(Integer.toString(to), json.path("to").asText());
        assertEquals(encrypted, json.required("encrypted").booleanValue());
        assertEquals(6, json.path("frames").size());
        return json.get("frames");
    }
}
