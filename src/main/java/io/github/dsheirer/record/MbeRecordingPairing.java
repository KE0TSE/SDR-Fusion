/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.record;

import io.github.dsheirer.audio.call.CallLegSummary;
import io.github.dsheirer.audio.call.CompletedAudioCall;
import io.github.dsheirer.audio.call.SourceCallReference;
import io.github.dsheirer.audio.call.TimestampedVoiceFingerprint;
import io.github.dsheirer.audio.call.VoiceFrameFingerprint;
import io.github.dsheirer.audio.codec.mbe.MBECallSequence;
import io.github.dsheirer.audio.codec.mbe.MbeRecordingFiles;
import io.github.dsheirer.audio.codec.mbe.VoiceFrame;
import io.github.dsheirer.util.concurrent.BoundedMpscReferenceQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Worker-owned exact-frame join between independently completed codec and playable recordings. */
public final class MbeRecordingPairing implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(MbeRecordingPairing.class);
    private static final long UNOBSERVED = Long.MIN_VALUE;
    private static final int[] AMBIGUOUS_RANGE = new int[0];
    private final BoundedMpscReferenceQueue<Command> mQueue;
    private final AtomicInteger mFrameUnits = new AtomicInteger();
    private final AtomicInteger mProducers = new AtomicInteger();
    /** Sign bit closes registration; the remaining bits count codec workers that still own possible file work. */
    private final AtomicInteger mRegistrations = new AtomicInteger();
    private final Set<Path> mReserved = ConcurrentHashMap.newKeySet();
    private final Map<Key,Group> mPending = new LinkedHashMap<>();
    private final CountDownLatch mStopped = new CountDownLatch(1);
    private final Writer mWriter;
    private final LongSupplier mClock;
    private final int mMaximumFrameUnits;
    private final long mGraceNanos;
    private volatile boolean mActive;
    private volatile boolean mAccepting;
    private volatile boolean mClosed;
    private volatile boolean mTerminated;
    private volatile Thread mWorker;

    public MbeRecordingPairing()
    {
        this(MbeRecordingFiles::write, System::nanoTime, 256, 100_000, TimeUnit.SECONDS.toNanos(5));
    }

    MbeRecordingPairing(Writer writer, LongSupplier clock, int queueCapacity, int maximumFrameUnits, long graceNanos)
    {
        mWriter = Objects.requireNonNull(writer);
        mClock = Objects.requireNonNull(clock);
        if(maximumFrameUnits < 1 || graceNanos < 0) throw new IllegalArgumentException("Invalid pairing bounds");
        mQueue = new BoundedMpscReferenceQueue<>(queueCapacity);
        mMaximumFrameUnits = maximumFrameUnits;
        mGraceNanos = graceNanos;
    }

    public synchronized void start()
    {
        if(mWorker != null || mClosed) return;
        mAccepting = true;
        Thread worker = new Thread(this::work, "mbe-recording-pairing");
        mWorker = worker;
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    /** May be called by a decoder-side setting observer; never starts a worker or performs file work. */
    public void activate() { mActive = true; }

    /** A codec worker holds this lease until its final capture or direct fallback write has finished. */
    public AutoCloseable registerProducer()
    {
        while(true)
        {
            int current = mRegistrations.get();
            if(current < 0 || current == Integer.MAX_VALUE) return null;
            if(mRegistrations.compareAndSet(current, current + 1))
            {
                AtomicBoolean released = new AtomicBoolean();
                return () -> {
                    if(released.compareAndSet(false, true))
                    {
                        mRegistrations.decrementAndGet();
                        LockSupport.unpark(mWorker);
                    }
                };
            }
        }
    }

    private boolean capturesAccepted()
    {
        return !mTerminated && (mAccepting || mClosed && (mRegistrations.get() & Integer.MAX_VALUE) != 0);
    }

    /** Ownership transfers only on true. A rejected capture remains the caller's ordinary recording. */
    public boolean capture(MBECallSequence sequence, Path fallback, int timeslot, BooleanSupplier captureComplete)
    {
        if(!mActive || !capturesAccepted() || sequence == null || fallback == null || timeslot < 0 || timeslot > 2 ||
            sequence.getRecordingCallReference() == null || !supported(sequence.getProtocol())) return false;
        int units = sequence.getVoiceFrames().size();
        if(units == 0) return false;
        mProducers.incrementAndGet();
        try
        {
            if(!capturesAccepted() || !reserveUnits(units)) return false;
            RawInput input = new RawInput(sequence, fallback, timeslot,
                captureComplete != null ? captureComplete : () -> true, units);
            if(mQueue.offer(input))
            {
                LockSupport.unpark(mWorker);
                return true;
            }
            mFrameUnits.addAndGet(-units);
            return false;
        }
        finally { mProducers.decrementAndGet(); }
    }

    /** Called after the audio writer closes its final file. It never waits for the pairing worker. */
    public void audioRecorded(CompletedAudioCall call, Path audio)
    {
        if(!mActive || !mAccepting || call == null || audio == null) return;
        var nativeSnapshot = call.nativeAudioSnapshot();
        CallLegSummary winner = call.callLegSummaries().stream().filter(leg -> leg.winner() &&
            leg.callLegId().equals(nativeSnapshot.callLegId())).findFirst().orElse(null);
        if(winner == null || winner.ingressLoss() || winner.audioTruncated() ||
            nativeSnapshot.activityCallToken() == null || !winner.recordingVoiceFrames().complete() ||
            winner.recordingVoiceFrames().fingerprints().isEmpty()) return;
        long samples = 0;
        for(float[] frame: call.audioBuffers()) if(frame != null) samples += frame.length;
        int units = winner.recordingVoiceFrames().fingerprints().size();
        if(samples == 0L || winner.retainedAudioSampleCount() != samples) return;
        Path companion = normalized(MbeRecordingFiles.companionPath(audio));
        mProducers.incrementAndGet();
        try
        {
            if(!mAccepting || !mReserved.add(companion)) return;
            if(!reserveUnits(units))
            {
                mReserved.remove(companion);
                return;
            }
            AudioInput input = new AudioInput(nativeSnapshot.activityCallToken(), nativeSnapshot.timeslot(),
                winner.recordingVoiceFrames().fingerprints(), normalized(audio), companion, units);
            if(mQueue.offer(input)) LockSupport.unpark(mWorker);
            else
            {
                mFrameUnits.addAndGet(-units);
                mReserved.remove(companion);
            }
        }
        finally { mProducers.decrementAndGet(); }
    }

    /** Reserves only the sidecar name; callers continue to own audio collision checks. */
    public boolean isReserved(Path audio)
    {
        return audio != null && mReserved.contains(normalized(MbeRecordingFiles.companionPath(audio)));
    }

    private boolean reserveUnits(int units)
    {
        if(units < 1 || units > mMaximumFrameUnits) return false;
        int current = mFrameUnits.get();
        for(int attempt = 0; attempt < 4; attempt++)
        {
            if(current > mMaximumFrameUnits - units) return false;
            if(mFrameUnits.compareAndSet(current, current + units)) return true;
            current = mFrameUnits.get();
        }
        return false;
    }

    private void work()
    {
        try
        {
            while(true)
            {
                expire();
                Command command = mQueue.poll();
                if(command == null)
                {
                    if(!mAccepting && mProducers.get() == 0 && (mRegistrations.get() & Integer.MAX_VALUE) == 0)
                    {
                        command = mQueue.poll();
                        if(command == null) break;
                    }
                    else
                    {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
                        continue;
                    }
                }
                accept(command);
            }
        }
        finally
        {
            mAccepting = false;
            mTerminated = true;
            for(Group group: mPending.values())
            {
                for(Raw raw: group.raw) fallback(raw);
                for(Audio audio: group.audio) release(audio);
            }
            mPending.clear();
            mReserved.clear();
            mStopped.countDown();
        }
    }

    private void accept(Command command)
    {
        if(command instanceof RawInput input)
        {
            String source;
            long[] fingerprints;
            try
            {
                source = SourceCallReference.canonical(input.sequence.getRecordingCallReference());
                fingerprints = new long[input.units];
                for(int index = 0; index < fingerprints.length; index++)
                {
                    VoiceFrame frame = input.sequence.getVoiceFrames().get(index);
                    fingerprints[index] = VoiceFrameFingerprint.compute(frame.getFrameBytes());
                    if(fingerprints[index] == 0) throw new IllegalArgumentException("Missing codec frame");
                }
            }
            catch(RuntimeException exception)
            {
                writeFallback(input.sequence, input.fallback);
                mFrameUnits.addAndGet(-input.units);
                return;
            }
            Group group = mPending.computeIfAbsent(new Key(source, input.timeslot), key -> new Group());
            group.raw.add(new Raw(input, fingerprints));
            match(group);
        }
        else if(command instanceof AudioInput input)
        {
            String source;
            long[] fingerprints;
            long created;
            try
            {
                source = SourceCallReference.fromToken(input.token);
                if(source == null) { release(input); return; }
                fingerprints = input.fingerprints.stream().mapToLong(TimestampedVoiceFingerprint::fingerprint).toArray();
                created = mClock.getAsLong();
            }
            catch(RuntimeException exception)
            {
                LOG.warn("Could not project audio recording's codec evidence", exception);
                release(input);
                return;
            }
            Group group = mPending.computeIfAbsent(new Key(source, input.timeslot), key -> new Group());
            group.audio.add(new Audio(input, fingerprints, created));
            match(group);
        }
    }

    private void match(Group group)
    {
        if(group.ambiguous) return;
        for(var audioIterator = group.audio.iterator(); audioIterator.hasNext(); )
        {
            Audio audio = audioIterator.next();
            int[] range = range(group.raw, audio.fingerprints);
            if(range == AMBIGUOUS_RANGE || range != null && claimedByOtherAudio(group, audio, range))
            {
                group.ambiguous = true;
                return;
            }
            if(range == null) continue;
            List<Raw> matched = new ArrayList<>(group.raw.subList(range[0], range[1]));
            List<VoiceFrame> frames = new ArrayList<>(audio.fingerprints.length);
            for(Raw raw: matched) frames.addAll(raw.input.sequence.getVoiceFrames());
            try
            {
                if(!Files.isRegularFile(audio.input.audio, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Playable recording is no longer available");
                if(Files.exists(audio.input.companion, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Codec companion already exists");
                MBECallSequence combined = matched.getLast().input.sequence.copyWithVoiceFrames(frames);
                mWriter.write(combined, audio.input.companion);
                for(Raw raw: matched) mFrameUnits.addAndGet(-raw.input.units);
            }
            catch(IOException | RuntimeException exception)
            {
                LOG.warn("Could not save paired codec recording; preserving ordinary codec files", exception);
                for(Raw raw: matched) fallback(raw);
            }
            group.raw.subList(range[0], range[1]).clear();
            audioIterator.remove();
            release(audio);
        }
    }

    /** A match starts and ends at chunk boundaries; unrelated pieces cannot be cropped into an apparent match. */
    private static int[] range(List<Raw> raw, long[] expected)
    {
        int[] match = null;
        for(int start = 0; start < raw.size(); start++)
        {
            int end = matchingEnd(raw, expected, start);
            if(end >= 0)
            {
                // Reused source tokens can contain repeated voice content. Equal bytes alone cannot select
                // between two complete pieces, so leave both with their ordinary standalone names.
                if(match != null) return AMBIGUOUS_RANGE;
                match = new int[]{start, end};
            }
        }
        return match;
    }

    /** Another receipt may have several possible matches; any overlap prevents claiming this codec range. */
    private static boolean claimedByOtherAudio(Group group, Audio selected, int[] range)
    {
        for(Audio other: group.audio)
        {
            if(other == selected) continue;
            for(int start = 0; start < range[1]; start++)
                if(matchingEnd(group.raw, other.fingerprints, start) > range[0]) return true;
        }
        return false;
    }

    private static int matchingEnd(List<Raw> raw, long[] expected, int start)
    {
        int offset = 0;
        MBECallSequence format = raw.get(start).input.sequence;
        for(int end = start; end < raw.size(); end++)
        {
            Raw candidate = raw.get(end);
            if(!sameFormat(format, candidate.input.sequence) || offset + candidate.fingerprints.length > expected.length)
                break;
            for(long fingerprint: candidate.fingerprints)
                if(expected[offset++] != fingerprint) return -1;
            if(offset == expected.length) return end + 1;
        }
        return -1;
    }

    private void expire()
    {
        long now = mClock.getAsLong();
        for(var groups = mPending.values().iterator(); groups.hasNext(); )
        {
            Group group = groups.next();
            for(var receipts = group.audio.iterator(); receipts.hasNext(); )
            {
                Audio audio = receipts.next();
                if(now - audio.created >= mGraceNanos)
                {
                    receipts.remove();
                    release(audio);
                }
            }
            for(var captures = group.raw.iterator(); captures.hasNext(); )
            {
                Raw raw = captures.next();
                if(raw.completeAt == UNOBSERVED)
                {
                    try { if(raw.input.complete.getAsBoolean()) raw.completeAt = now; }
                    catch(RuntimeException exception) { LOG.warn("Could not read codec-call completion", exception); }
                }
                if(raw.completeAt != UNOBSERVED && now - raw.completeAt >= mGraceNanos)
                {
                    captures.remove();
                    fallback(raw);
                }
            }
            if(group.raw.isEmpty() && group.audio.isEmpty()) groups.remove();
        }
    }

    private void fallback(Raw raw)
    {
        writeFallback(raw.input.sequence, raw.input.fallback);
        mFrameUnits.addAndGet(-raw.input.units);
    }

    private void writeFallback(MBECallSequence sequence, Path path)
    {
        try { mWriter.write(sequence, path); }
        catch(IOException | RuntimeException exception) { LOG.warn("Could not save ordinary codec recording", exception); }
    }

    private void release(Audio audio) { release(audio.input); }
    private void release(AudioInput input)
    {
        mReserved.remove(input.companion);
        mFrameUnits.addAndGet(-input.units);
    }

    public boolean stopAndAwait(long timeout, TimeUnit unit) throws InterruptedException
    {
        Thread worker;
        synchronized(this)
        {
            mRegistrations.getAndUpdate(current -> current | Integer.MIN_VALUE);
            mClosed = true;
            mAccepting = false;
            worker = mWorker;
        }
        if(worker == null) return (mRegistrations.get() & Integer.MAX_VALUE) == 0;
        LockSupport.unpark(worker);
        return worker != Thread.currentThread() && mStopped.await(timeout, unit) &&
            (mRegistrations.get() & Integer.MAX_VALUE) == 0 && mProducers.get() == 0;
    }

    @Override public void close()
    {
        try
        {
            if(!stopAndAwait(10, TimeUnit.SECONDS)) LOG.warn("Codec-recording pairing is still draining");
        }
        catch(InterruptedException exception) { Thread.currentThread().interrupt(); }
    }

    private static Path normalized(Path path) { return path.toAbsolutePath().normalize(); }
    private static boolean supported(String protocol)
    {
        return "APCO25-PHASE1".equals(protocol) || "APCO25-PHASE2".equals(protocol) ||
            "DMR".equals(protocol) || "NXDN".equals(protocol);
    }
    private static boolean sameFormat(MBECallSequence first, MBECallSequence second)
    {
        return Objects.equals(first.getProtocol(), second.getProtocol()) && Objects.equals(first.getCodec(), second.getCodec()) &&
            first.isEncrypted() == second.isEncrypted();
    }

    @FunctionalInterface interface Writer { void write(MBECallSequence sequence, Path path) throws IOException; }
    private interface Command { }
    private record RawInput(MBECallSequence sequence, Path fallback, int timeslot, BooleanSupplier complete,
                            int units) implements Command { }
    private record AudioInput(String token, int timeslot, List<TimestampedVoiceFingerprint> fingerprints,
                              Path audio, Path companion, int units) implements Command { }
    private record Key(String source, int timeslot) { }
    private static final class Raw
    {
        private final RawInput input;
        private final long[] fingerprints;
        private long completeAt = UNOBSERVED;
        private Raw(RawInput input, long[] fingerprints) { this.input = input; this.fingerprints = fingerprints; }
    }
    private record Audio(AudioInput input, long[] fingerprints, long created) { }
    private static final class Group
    {
        private final List<Raw> raw = new ArrayList<>();
        private final List<Audio> audio = new ArrayList<>();
        private boolean ambiguous;
    }
}
