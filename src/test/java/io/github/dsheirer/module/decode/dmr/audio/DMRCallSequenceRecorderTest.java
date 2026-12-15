/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.module.decode.dmr.audio;

import static org.junit.jupiter.api.Assertions.*;

import io.github.dsheirer.audio.codec.mbe.MBECallSequence;
import io.github.dsheirer.audio.codec.mbe.VoiceFrame;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.dmr.message.data.header.VoiceHeader;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.FullLCMessage;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.GroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.UnitToUnitVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.hytera.HyteraGroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.CapacityMaxTalkerAlias;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.CapacityMaxVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.MotorolaGroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.terminator.Terminator;
import io.github.dsheirer.module.decode.dmr.message.voice.VoiceAMessage;
import io.github.dsheirer.module.decode.dmr.sync.DMRSyncPattern;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DMRCallSequenceRecorderTest
{
    private final List<MBECallSequence> calls = new ArrayList<>();
    private final DMRCallSequenceRecorder recorder = new DMRCallSequenceRecorder(null, 0, "Test", "Test")
    {
        @Override protected void writeCallSequence(MBECallSequence sequence, String tag, int slot)
        {
            if(sequence.hasAudio()) calls.add(sequence);
        }
    };

    @Test void newHeaderAfterVoiceEndsOnlyThatSlotEvenWithIdenticalCallers()
    {
        recorder.receive(header(group(1, 77, 91, true)));
        recorder.receive(header(group(1, 77, 91, true)));
        recorder.receive(header(group(2, 88, 92, false)));
        burst(1, 1000);
        burst(2, 1030);
        burst(1, 1060);
        assertTrue(calls.isEmpty());

        recorder.receive(header(group(1, 77, 91, true)));
        assertEquals(1, calls.size());
        checkCall(0, "GROUP", "77", "91", true, 1000);
        burst(2, 1090);
        burst(1, 1200);
        burst(1, 1260);
        recorder.stop();

        assertEquals(3, calls.size());
        checkCall(1, "GROUP", "77", "91", true, 1200);
        checkCall(2, "GROUP", "88", "92", false, 1030);
    }

    @Test void replacedHeaderWithoutPayloadCannotLendItsSenderOrProtectionToAnotherCall()
    {
        recorder.receive(header(group(1, 77, 91, true)));
        recorder.receive(header(group(1, 0, 92, false)));
        burst(1, 1000);
        burst(1, 1060);
        recorder.stop();

        assertEquals(1, calls.size());
        checkCall(0, "GROUP", null, "92", false, 1000);
    }

    @Test void invalidOuterHeaderIsIgnoredButValidHeaderWithDamagedControlStartsFresh()
    {
        recorder.receive(header(group(1, 77, 91, true)));
        burst(1, 1000);
        var invalid = header(group(1, 88, 92, false));
        invalid.setValid(false);
        recorder.receive(invalid);
        burst(1, 1060);

        var damaged = group(1, 88, 92, false);
        damaged.setValid(false);
        recorder.receive(header(damaged));
        burst(1, 1200);
        burst(1, 1260);
        recorder.stop();

        assertEquals(2, calls.size());
        checkCall(0, "GROUP", "77", "91", true, 1000);
        checkCall(1, null, null, null, false, 1200);
    }

    @Test void shortCallIsDiscardedWithoutAttachingItsFramesToTheNextCall()
    {
        recorder.receive(header(group(2, 77, 91, true)));
        burst(2, 1000);
        recorder.receive(header(group(2, 88, 92, false)));
        burst(2, 1200);
        burst(2, 1260);
        recorder.stop();
        assertEquals(1, calls.size());
        checkCall(0, "GROUP", "88", "92", false, 1200);
    }

    @Test void lateControlCanFillGapsButCannotRelabelRecordedFrames()
    {
        recorder.receive(header(group(1, 0, 91, false)));
        burst(1, 1000);
        recorder.receive(group(1, 99, 92, false));
        recorder.receive(new CapacityMaxVoiceChannelUser(bits(16, 16, 77, 91, true), 1030, 1));
        burst(1, 1060);
        recorder.receive(terminator(group(1, 88, 91, false)));
        assertEquals(1, calls.size());
        checkCall(0, "GROUP", "77", "91", true, 1000);
    }

    @Test void terminatorCanSupplyMissingDetailsAndTalkerAliasIsNotVoiceControl()
    {
        burst(1, 1000);
        recorder.receive(new CapacityMaxTalkerAlias(bits(20, 16, 99, 92, true), 1030, 1));
        burst(1, 1060);
        recorder.receive(terminator(new CapacityMaxVoiceChannelUser(bits(16, 16, 77, 91, false), 1120, 1)));
        assertEquals(1, calls.size());
        checkCall(0, "GROUP", "77", "91", false, 1000);
    }

    @Test void matchingLateClearCannotEraseProtectionAndPrivateTargetCannotBecomeAGroup()
    {
        recorder.receive(header(new UnitToUnitVoiceChannelUser(bits(3, 16, 77, 91, true), 940, 1)));
        burst(1, 1000);
        recorder.receive(new UnitToUnitVoiceChannelUser(bits(3, 16, 77, 91, false), 1030, 1));
        burst(1, 1060);
        recorder.receive(terminator(group(1, 77, 91, false)));
        assertEquals(1, calls.size());
        checkCall(0, "INDIVIDUAL", "77", "91", true, 1000);
    }

    @Test void standardAndHyteraKeepTheirExistingProtectionSources()
    {
        recorder.receive(header(new GroupVoiceChannelUser(bits(0, 0, 77, 91, true), 940, 1)));
        burst(1, 1000);
        burst(1, 1060);
        var hytera = bits(0, 0x68, 88, 92, false);
        hytera.set(0);
        recorder.receive(header(new HyteraGroupVoiceChannelUser(hytera, 1140, 1)));
        burst(1, 1200);
        burst(1, 1260);
        recorder.stop();
        assertEquals(2, calls.size());
        checkCall(0, "GROUP", "77", "91", true, 1000);
        checkCall(1, "GROUP", "88", "92", true, 1200);
    }

    private void checkCall(int index, String type, String from, String to, boolean encrypted, long start)
    {
        var call = calls.get(index);
        assertEquals(type, call.getCallType());
        assertEquals(from, call.getFromIdentifier());
        assertEquals(to, call.getToIdentifier());
        assertEquals(encrypted, call.isEncrypted());
        assertEquals(List.of(start, start + 20, start + 40, start + 60, start + 80, start + 100),
            call.getVoiceFrames().stream().map(VoiceFrame::getTimestamp).toList());
    }

    private void burst(int slot, long time)
    {
        recorder.receive(new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE, new CorrectedBinaryMessage(288),
            null, time, slot)
        {
            @Override public boolean isValid() { return true; }
        });
    }

    private static VoiceHeader header(FullLCMessage control)
    {
        return new VoiceHeader(DMRSyncPattern.BASE_STATION_DATA, new CorrectedBinaryMessage(288), null, null,
            control.getTimestamp(), control.getTimeslot(), control);
    }

    private static Terminator terminator(FullLCMessage control)
    {
        return new Terminator(DMRSyncPattern.BASE_STATION_DATA, new CorrectedBinaryMessage(288), null, null,
            1120, control.getTimeslot(), control);
    }

    private static MotorolaGroupVoiceChannelUser group(int slot, int from, int to, boolean encrypted)
    {
        return new MotorolaGroupVoiceChannelUser(bits(0, 16, from, to, encrypted), 940, slot);
    }

    private static CorrectedBinaryMessage bits(int opcode, int vendor, int from, int to, boolean encrypted)
    {
        var bits = new CorrectedBinaryMessage(72);
        bits.load(0, 8, opcode);
        bits.load(8, 8, vendor);
        bits.load(16, 8, encrypted ? 0x40 : 0);
        bits.load(24, 24, to);
        bits.load(48, 24, from);
        return bits;
    }
}
