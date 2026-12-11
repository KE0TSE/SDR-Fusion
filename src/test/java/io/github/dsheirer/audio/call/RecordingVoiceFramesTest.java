/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.call;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecordingVoiceFramesTest
{
    @Test
    void persistentBatchesKeepEarlierHandoffsImmutableAndRestoreChronologicalOrder()
    {
        var first = RecordingFrameBatch.EMPTY.append(11L, 1_000L);
        var later = first.append(12L, 1_020L).append(13L, 1_040L);
        assertEquals(List.of(new TimestampedVoiceFingerprint(11L, 1_000L)), first.fingerprints());
        assertEquals(List.of(11L, 12L, 13L), later.fingerprints().stream()
            .map(TimestampedVoiceFingerprint::fingerprint).toList());
        assertTrue(first.complete());
        assertTrue(later.complete());
        var missing = later.append(0L, 1_060L);
        assertFalse(missing.complete());
        assertEquals(later.fingerprints(), missing.fingerprints());
        assertTrue(later.complete());
        assertFalse(later.append(14L, 0L).complete());
    }

    @Test
    void batchBoundsKeepTheAcceptedPrefixAndMissingCoverageVisible()
    {
        RecordingFrameBatch batch = RecordingFrameBatch.EMPTY;
        for(int index = 0; index < RecordingFrameBatch.MAXIMUM_FRAMES; index++)
            batch = batch.append(index + 1L, 1_000L + index);
        assertTrue(batch.complete());
        RecordingFrameBatch overflowed = batch.append(99_999L, 99_999L);
        assertEquals(RecordingFrameBatch.MAXIMUM_FRAMES, overflowed.size());
        assertFalse(overflowed.complete());
        assertSame(overflowed, overflowed.append(100_000L, 100_000L));
        assertEquals(batch.fingerprints(), overflowed.fingerprints());
    }

    @Test
    void evidenceIsDetachedAndCannotClaimAnEmptyCapture()
    {
        var frames = new ArrayList<>(List.of(new TimestampedVoiceFingerprint(11L, 1_000L)));
        var evidence = new RecordingVoiceFrames(frames, true);
        frames.clear();
        assertEquals(1, evidence.fingerprints().size());
        assertTrue(evidence.complete());
        assertFalse(new RecordingVoiceFrames(List.of(), true).complete());
        assertFalse(RecordingVoiceFrames.UNAVAILABLE.complete());
    }

    @Test
    void recordingIdentityDoesNotChangeTheSerializedCallLegContract()
    {
        var identities = new SimpleModule();
        identities.addSerializer(CallLegId.class, ToStringSerializer.instance);
        var mapper = new ObjectMapper().registerModule(identities);
        assertFalse(mapper.getSerializationConfig().introspect(mapper.constructType(AudioCallEvent.class))
            .findProperties().stream().anyMatch(property -> property.getName().equals("recordingFrames")));
        var leg = new CallLegSummary(new CallLegId(1L, 1L, 0), null, 1_000L, 2_000L,
            VoiceCallQuality.EMPTY, 160L, false, false, true, null);
        var evidence = new RecordingVoiceFrames(List.of(new TimestampedVoiceFingerprint(22L, 1_000L)), true);
        var recorded = leg.withActivityCallToken("physical-call").withRecordingVoiceFrames(evidence);
        assertEquals(mapper.valueToTree(leg), mapper.valueToTree(recorded));
        assertEquals("physical-call", recorded.activityCallToken());
        assertEquals(evidence, recorded.withActivityCallToken("updated-call").recordingVoiceFrames());
        assertEquals("physical-call", recorded.withRecordingVoiceFrames(RecordingVoiceFrames.UNAVAILABLE)
            .activityCallToken());
    }
}
