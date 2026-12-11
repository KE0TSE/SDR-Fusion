/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.call;

import java.util.ArrayList;
import java.util.List;

/** Bounded persistent original-frame metadata; producer append is fixed-cost and never copies its history. */
public final class RecordingFrameBatch
{
    public static final int MAXIMUM_FRAMES = 30_000;
    public static final RecordingFrameBatch EMPTY = new RecordingFrameBatch(null, 0, true);
    private final Node mHead;
    private final int mSize;
    private final boolean mComplete;

    private RecordingFrameBatch(Node head, int size, boolean complete)
    {
        mHead = head;
        mSize = size;
        mComplete = complete;
    }

    public RecordingFrameBatch append(long fingerprint, long carrierTimestamp)
    {
        if(fingerprint == 0L || carrierTimestamp <= 0L || mSize >= MAXIMUM_FRAMES)
            return mComplete ? new RecordingFrameBatch(mHead, mSize, false) : this;
        return new RecordingFrameBatch(new Node(fingerprint, carrierTimestamp, mHead), mSize + 1, mComplete);
    }

    public int size() { return mSize; }
    public boolean complete() { return mComplete; }

    /** Worker-only chronological projection; no traversal occurs while the producer appends or detaches a batch. */
    public List<TimestampedVoiceFingerprint> fingerprints()
    {
        if(mSize == 0) return List.of();
        List<TimestampedVoiceFingerprint> frames = new ArrayList<>(java.util.Collections.nCopies(mSize, null));
        int index = mSize;
        for(Node node = mHead; node != null; node = node.previous)
            frames.set(--index, new TimestampedVoiceFingerprint(node.fingerprint, node.carrierTimestamp));
        return List.copyOf(frames);
    }

    @Override public boolean equals(Object value)
    {
        if(this == value) return true;
        if(!(value instanceof RecordingFrameBatch other) || mSize != other.mSize || mComplete != other.mComplete)
            return false;
        Node first = mHead, second = other.mHead;
        while(first != null)
        {
            if(first.fingerprint != second.fingerprint || first.carrierTimestamp != second.carrierTimestamp)
                return false;
            first = first.previous; second = second.previous;
        }
        return true;
    }

    @Override public int hashCode()
    {
        int hash = Boolean.hashCode(mComplete);
        for(Node node = mHead; node != null; node = node.previous)
            hash = 31 * (31 * hash + Long.hashCode(node.fingerprint)) + Long.hashCode(node.carrierTimestamp);
        return hash;
    }

    @Override public String toString()
    {
        return "RecordingFrameBatch[frames=" + mSize + ", complete=" + mComplete + "]";
    }

    private record Node(long fingerprint, long carrierTimestamp, Node previous) { }
}
