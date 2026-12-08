/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.source.tuner.ITunerErrorListener;
import io.github.dsheirer.source.tuner.Tuner;
import java.util.concurrent.atomic.AtomicReference;

/** Shared lifecycle handoff for physical radios, independent of their native discovery backend. */
public abstract class DiscoveredHardwareTuner extends DiscoveredTuner
{
    private volatile String mReceiverIdentity;
    private volatile String mHardwareSerial = "";
    private volatile boolean mIdentityBlocked;
    private volatile long mRuntimeGeneration;
    private volatile boolean mManagedRecovery;
    private final AtomicReference<RuntimeFailure> mRuntimeFailure = new AtomicReference<>();

    protected final String persistentIdentity(String legacyIdentity)
    {
        String identity = mReceiverIdentity;
        return identity != null ? identity : legacyIdentity;
    }

    void bindIdentity(String identity, String serial)
    {
        mReceiverIdentity = identity;
        mHardwareSerial = serial;
    }

    String hardwareSerial() { return mHardwareSerial; }
    void setIdentityBlocked(boolean blocked) { mIdentityBlocked = blocked; }
    protected final boolean isIdentityBlocked() { return mIdentityBlocked; }

    void enableManagedRecovery() { mManagedRecovery = true; }

    @Override
    public boolean isAvailable()
    {
        RuntimeFailure failure = mRuntimeFailure.get();
        return !mIdentityBlocked && (failure == null || failure.generation != mRuntimeGeneration) && super.isAvailable();
    }

    /** Called on the lifecycle worker, never on the native/decoder callback that reported the failure. */
    boolean publishRuntimeFailure()
    {
        RuntimeFailure failure = mRuntimeFailure.get();
        if(failure == null) return false;
        boolean[] accepted = {false};
        withLifecycleLock(() -> {
            if(failure.generation == mRuntimeGeneration && isEnabled())
            {
                markErrorMessage(failure.message);
                accepted[0] = true;
            }
            // Keep the allocation gate closed while waiting for a concurrent settings operation to release it.
            mRuntimeFailure.compareAndSet(failure, null);
        });
        return accepted[0];
    }

    void markRecoveryNeeded(String message)
    {
        withLifecycleLock(() -> { if(isEnabled()) markErrorMessage(message); });
    }

    private void reportRuntimeFailure(long generation, String message)
    {
        if(generation != mRuntimeGeneration) return;
        if(mManagedRecovery)
        {
            // One latest-value slot per physical radio: a burst of callbacks never waits for cleanup, channels, UI
            // observers or the USB worker, and it cannot create an unbounded recovery queue.
            RuntimeFailure pending = mRuntimeFailure.get();
            if(generation == mRuntimeGeneration && (pending == null || pending.generation <= generation))
                mRuntimeFailure.compareAndSet(pending, new RuntimeFailure(generation, message));
        }
        else
        {
            withLifecycleLock(() -> {
                if(generation == mRuntimeGeneration) DiscoveredHardwareTuner.this.setErrorMessage(message);
            });
        }
    }

    /** A fresh native runtime fences late callbacks from the preceding attachment. */
    protected final void beginRuntime() { mRuntimeGeneration++; }

    protected ITunerErrorListener createRuntimeListener()
    {
        long generation = mRuntimeGeneration;
        return new ITunerErrorListener()
        {
            @Override public void setErrorMessage(String message)
            {
                reportRuntimeFailure(generation, message);
            }
            @Override public void tunerRemoved()
            {
                if(mManagedRecovery) reportRuntimeFailure(generation, "USB radio disconnected");
                else withLifecycleLock(() -> {
                    if(generation == mRuntimeGeneration) DiscoveredHardwareTuner.this.tunerRemoved();
                });
            }
        };
    }

    @Override
    protected void runtimeStopped(Tuner tuner) { mRuntimeGeneration++; }

    boolean isSameAttachment(DiscoveredHardwareTuner other) { return getId().equals(other.getId()); }

    void recoverAttachment(DiscoveredHardwareTuner attached)
    {
        if(!isEnabled()) return;
        markRecoveryNeeded("USB device reconnected");
        restart();
    }

    /** USB backends can retain an incompletely released controller to block overlapping ownership. */
    boolean isStopComplete() { return true; }

    private record RuntimeFailure(long generation, String message) {}
}
