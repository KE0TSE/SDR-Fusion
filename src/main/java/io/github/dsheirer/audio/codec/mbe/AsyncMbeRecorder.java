/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.codec.mbe;

import com.google.common.eventbus.AllowConcurrentEvents;
import com.google.common.eventbus.Subscribe;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.audio.call.AudioActivityCallEvent;
import io.github.dsheirer.audio.call.SourceCallReference;
import io.github.dsheirer.identifier.IdentifierUpdateListener;
import io.github.dsheirer.identifier.IdentifierUpdateNotification;
import io.github.dsheirer.identifier.MutableIdentifierCollection;
import io.github.dsheirer.message.IMessage;
import io.github.dsheirer.message.IMessageListener;
import io.github.dsheirer.module.Module;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.util.concurrent.BoundedMpscReferenceQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Messages, assembly, alias selection, JSON and disk I/O are isolated behind one bounded non-waiting handoff. */
public final class AsyncMbeRecorder extends Module implements IMessageListener, IdentifierUpdateListener
{
    private static final Logger LOG = LoggerFactory.getLogger(AsyncMbeRecorder.class);
    private final MBECallSequenceRecorder mRecorder;
    private final AliasList mAliases;
    private final boolean mRecordAll;
    private final int mCapacity;
    private volatile Session mSession;
    private volatile CompletableFuture<Void> mCompletion = CompletableFuture.completedFuture(null);
    private final MutableIdentifierCollection[] mIdentifiers = {
        new MutableIdentifierCollection(0), new MutableIdentifierCollection(1), new MutableIdentifierCollection(2)};
    private final AtomicReferenceArray<AudioActivityCallEvent> mCallBindings = new AtomicReferenceArray<>(3);
    private final String[] mWorkerCallReferences = new String[3];
    private static final BooleanSupplier COMPLETE = () -> true;
    private final BooleanSupplier[] mWorkerCaptureComplete = {COMPLETE, COMPLETE, COMPLETE};
    private boolean mDiscard;

    @Subscribe @AllowConcurrentEvents
    public void activityCallBound(AudioActivityCallEvent event)
    {
        if(event.timeslot() >= 0 && event.timeslot() < mCallBindings.length())
            mCallBindings.set(event.timeslot(), event);
    }

    public AsyncMbeRecorder(MBECallSequenceRecorder recorder, AliasList aliases, boolean recordAll)
    {
        this(recorder, aliases, recordAll, 256);
    }

    AsyncMbeRecorder(MBECallSequenceRecorder recorder, AliasList aliases, boolean recordAll, int capacity)
    {
        mRecorder = recorder;
        mAliases = aliases;
        mRecordAll = recordAll;
        mCapacity = capacity;
        recorder.setIdentifierContext(slot -> mIdentifiers[slot >= 0 && slot < mIdentifiers.length ? slot : 0].copyOf());
        recorder.setCallReferenceContext(slot -> mWorkerCallReferences[slot]);
        recorder.setCallCompletionContext(slot -> mWorkerCaptureComplete[slot]);
        recorder.setRecordingPolicy((sequence, timeslot) -> !mDiscard && (mRecordAll ||
            MbeAliasRecordingPolicy.matches(mAliases, sequence,
                mIdentifiers[timeslot >= 0 && timeslot < mIdentifiers.length ? timeslot : 0])));
    }

    @Override public void reset()
    {
        for(int slot = 0; slot < mCallBindings.length(); slot++) mCallBindings.set(slot, null);
        Session session = mSession;
        if(session != null)
        {
            session.boundary.incrementAndGet();
            LockSupport.unpark(session.worker);
        }
    }

    @Override public synchronized void start()
    {
        if(mSession != null && mSession.accepting) return;
        Session oldSession = mSession;
        CompletableFuture<Void> previous = mCompletion;
        AutoCloseable producer = mRecorder.registerMbeRecordingProducer();
        if(producer == null) return; // A closing service cannot own another file-writing worker.
        try
        {
            if(mRecordAll || mAliases != null && mAliases.isMbeRecordingEnabled())
                mRecorder.activateMbeRecordingPairing();
            Session session = new Session(mCapacity, producer);
            mCompletion = session.completion;
            mSession = session;
            Thread worker = new Thread(() -> work(session, previous), "mbe-recording");
            session.worker = worker;
            worker.setDaemon(true);
            worker.setPriority(Thread.MIN_PRIORITY);
            worker.start();
        }
        catch(RuntimeException | Error failure)
        {
            mSession = oldSession;
            mCompletion = previous;
            closeProducer(producer);
            throw failure;
        }
    }

    @Override public void stop()
    {
        Session session = mSession;
        if(session != null)
        {
            session.accepting = false;
            for(int slot = 0; slot < mCallBindings.length(); slot++) mCallBindings.set(slot, null);
            LockSupport.unpark(session.worker);
        }
    }

    CompletableFuture<Void> completion() { return mCompletion; }

    @Override public Listener<IMessage> getMessageListener() { return this::offer; }
    @Override public Listener<IdentifierUpdateNotification> getIdentifierUpdateListener() { return this::offer; }

    private void offer(Object message)
    {
        Session session = mSession;
        if(session == null || !session.accepting) return;
        boolean enabled = mRecordAll || mAliases != null && mAliases.isMbeRecordingEnabled();
        if(enabled) mRecorder.activateMbeRecordingPairing();
        if(session.capturing != enabled)
        {
            session.capturing = enabled;
            session.boundary.incrementAndGet();
            LockSupport.unpark(session.worker);
        }
        if(!enabled) return;
        session.producers.incrementAndGet();
        try
        {
            if(!session.accepting) return;
            long boundary = session.boundary.get();
            int slot = message instanceof IMessage decoded ? decoded.getTimeslot() :
                ((IdentifierUpdateNotification)message).getTimeslot();
            AudioActivityCallEvent binding = slot >= 0 && slot < mCallBindings.length() ? mCallBindings.get(slot) : null;
            // Snapshot provenance on ingress: a completed prior call must not label later unbound frames.
            String token = binding != null && (binding.attribution() == null || !binding.attribution().isComplete()) ?
                binding.token() : null;
            if(!session.queue.offer(new Captured(message, boundary, token, binding))) session.boundary.incrementAndGet();
            LockSupport.unpark(session.worker);
        }
        finally { session.producers.decrementAndGet(); }
    }

    private void work(Session session, CompletableFuture<Void> previous)
    {
        try
        {
            // Session replacement may wait here; the producer never waits for shutdown or storage.
            previous.join();
            mRecorder.reset();
            for(var identifiers: mIdentifiers) identifiers.clear();
            java.util.Arrays.fill(mWorkerCallReferences, null);
            java.util.Arrays.fill(mWorkerCaptureComplete, COMPLETE);
            mRecorder.start();
            long boundary = session.boundary.get();
            while(true)
            {
                Captured captured = session.queue.poll();
                if(captured == null)
                {
                    if(boundary != session.boundary.get())
                    {
                        discardPartial();
                        boundary = session.boundary.get();
                    }
                    if(!session.accepting && session.producers.get() == 0)
                    {
                        // Producers may have published after the first empty poll, including during discard.
                        captured = session.queue.poll();
                        if(captured == null) break;
                    }
                    else
                    {
                        LockSupport.parkNanos(100_000_000);
                        continue;
                    }
                }
                if(boundary != captured.boundary())
                {
                    discardPartial();
                    boundary = captured.boundary();
                }
                try
                {
                    if(captured.value() instanceof IMessage message)
                    {
                        int slot = message.getTimeslot();
                        if(slot >= 0 && slot < mWorkerCallReferences.length)
                        {
                            mWorkerCallReferences[slot] = SourceCallReference.fromToken(captured.callToken());
                            AudioActivityCallEvent binding = captured.binding();
                            long capturedBoundary = captured.boundary();
                            mWorkerCaptureComplete[slot] = () -> !session.accepting ||
                                session.boundary.get() != capturedBoundary || binding == null ||
                                binding.attribution() == null || binding.attribution().isComplete();
                        }
                        mRecorder.receive(message);
                    }
                    else if(captured.value() instanceof IdentifierUpdateNotification update)
                    {
                        int slot = update.getTimeslot();
                        if(slot >= 0 && slot < mIdentifiers.length) mIdentifiers[slot].receive(update);
                    }
                }
                catch(RuntimeException exception)
                {
                    discardPartial();
                    LOG.warn("MBE capture discarded an incomplete sequence", exception);
                }
            }
            if(boundary != session.boundary.get()) discardPartial();
            mRecorder.stop();
        }
        catch(Throwable exception)
        {
            // Do not let a failed observer poison subsequent channel starts.
            LOG.warn("MBE recording worker stopped", exception);
            session.accepting = false;
            session.queue.clear();
        }
        finally
        {
            try { closeProducer(session.producer); }
            finally { session.completion.complete(null); }
        }
    }

    private static void closeProducer(AutoCloseable producer)
    {
        if(producer == null) return;
        try { producer.close(); }
        catch(Exception exception) { LOG.warn("Couldn't release MBE recording producer", exception); }
    }

    private void discardPartial()
    {
        mDiscard = true;
        try { mRecorder.stop(); mRecorder.reset(); }
        finally { mDiscard = false; }
        for(var identifiers: mIdentifiers) identifiers.clear();
        java.util.Arrays.fill(mWorkerCallReferences, null);
        java.util.Arrays.fill(mWorkerCaptureComplete, COMPLETE);
    }

    private record Captured(Object value, long boundary, String callToken, AudioActivityCallEvent binding) {}
    private static final class Session
    {
        private final BoundedMpscReferenceQueue<Captured> queue;
        private final AutoCloseable producer;
        private final AtomicLong boundary = new AtomicLong();
        private final AtomicInteger producers = new AtomicInteger();
        private volatile boolean capturing;
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private volatile boolean accepting = true;
        private volatile Thread worker;
        private Session(int capacity, AutoCloseable producer)
        {
            queue = new BoundedMpscReferenceQueue<>(capacity);
            this.producer = producer;
        }
    }
}
