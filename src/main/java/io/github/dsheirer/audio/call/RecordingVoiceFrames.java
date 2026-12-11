/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.call;

import java.util.List;

/** Original received-frame evidence for recording correlation, independent of decoded or filtered PCM. */
public record RecordingVoiceFrames(List<TimestampedVoiceFingerprint> fingerprints, boolean complete)
{
    public static final RecordingVoiceFrames UNAVAILABLE = new RecordingVoiceFrames(List.of(), false);

    public RecordingVoiceFrames
    {
        fingerprints = fingerprints != null ? List.copyOf(fingerprints) : List.of();
        complete &= !fingerprints.isEmpty();
    }
}
