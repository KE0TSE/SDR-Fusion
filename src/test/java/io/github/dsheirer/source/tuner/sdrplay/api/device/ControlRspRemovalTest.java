package io.github.dsheirer.source.tuner.sdrplay.api.device;

import io.github.dsheirer.source.tuner.sdrplay.ControlRsp;
import io.github.dsheirer.source.tuner.sdrplay.api.callback.IDeviceEventListener;
import io.github.dsheirer.source.tuner.sdrplay.api.callback.IStreamListener;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.ControlRsp1;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.ControlRspDuoTuner1Single;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ControlRspRemovalTest
{
    @Test
    void nativeRemovalDoesNotWaitForTheStreamingCommandLock() throws Exception
    {
        for(Harness harness: controls())
        {
            ReentrantLock commandLock = harness.lock();
            var callback = Executors.newSingleThreadExecutor();
            commandLock.lock();
            try
            {
                callback.submit(harness.control()::deviceRemoved).get(1, TimeUnit.SECONDS);
                assertFalse(harness.control().hasDevice());
                assertFalse(harness.streaming().getAsBoolean());
            }
            finally
            {
                commandLock.unlock();
                callback.shutdownNow();
                assertTrue(callback.awaitTermination(1, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void nativeRemovalDuringInitFinishesBeforeInitAndCannotRepublishStreaming() throws Exception
    {
        for(Harness harness: controls())
        {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            harness.nativeCalls().init = () ->
            {
                entered.countDown();
                await(release);
            };
            var callbacks = Executors.newFixedThreadPool(2);
            try
            {
                var starting = callbacks.submit(harness.control()::startStream);
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                callbacks.submit(harness.control()::deviceRemoved).get(1, TimeUnit.SECONDS);
                assertFalse(starting.isDone(), "Removal finishes while the native Init remains in progress");
                release.countDown();
                starting.get(1, TimeUnit.SECONDS);
                assertFalse(harness.control().hasDevice());
                assertFalse(harness.streaming().getAsBoolean(), "Returning Init cannot revive a removed stream");
                harness.control().stop();
                assertEquals(1, harness.nativeCalls().uninitializations);
                assertEquals(1, harness.nativeCalls().releases);
            }
            finally
            {
                release.countDown();
                callbacks.shutdownNow();
                assertTrue(callbacks.awaitTermination(1, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void removalDuringUninitStillReleasesTheOwnedDevice() throws Exception
    {
        for(Harness harness: controls())
        {
            harness.control().startStream();
            harness.nativeCalls().uninit = harness.control()::deviceRemoved;
            assertDoesNotThrow(harness.control()::stop);
            assertFalse(harness.control().hasDevice());
            assertFalse(harness.streaming().getAsBoolean());
            assertEquals(1, harness.nativeCalls().uninitializations);
            assertEquals(1, harness.nativeCalls().releases);
        }
    }

    @Test
    void normalStopStillUninitializesAndReleasesTheDeviceOnce() throws Exception
    {
        for(Harness harness: controls())
        {
            harness.control().startStream();
            harness.control().stop();
            harness.control().stop();
            assertFalse(harness.control().hasDevice());
            assertFalse(harness.streaming().getAsBoolean());
            assertEquals(1, harness.nativeCalls().uninitializations);
            assertEquals(1, harness.nativeCalls().releases);
        }
    }

    @Test
    void failureInvalidatesCommandsImmediatelyButCleanupReleasesOwnershipOffCallback() throws Exception
    {
        for(Harness harness: controls())
        {
            harness.control().startStream();
            harness.control().deviceRemoved();
            assertNull(harness.control().getDevice());
            assertEquals(0, harness.nativeCalls().uninitializations);
            assertEquals(0, harness.nativeCalls().releases);
            harness.control().stop();
            harness.control().stop();
            assertEquals(1, harness.nativeCalls().uninitializations);
            assertEquals(1, harness.nativeCalls().releases);
        }
    }

    @Test
    void anUninitFailureCannotSkipNativeRelease() throws Exception
    {
        for(Harness harness: controls())
        {
            harness.control().startStream();
            harness.nativeCalls().uninit = () -> { throw new IllegalStateException("native uninit failed"); };
            assertThrows(IllegalStateException.class, harness.control()::stop);
            assertEquals(1, harness.nativeCalls().releases);
            assertNull(harness.control().getDevice());
            assertDoesNotThrow(harness.control()::stop);
            assertEquals(1, harness.nativeCalls().releases);
        }
    }

    private static List<Harness> controls()
    {
        NativeCalls singleCalls = new NativeCalls(), duoCalls = new NativeCalls();
        SingleControl single = new SingleControl(new SingleDevice(singleCalls));
        DuoControl duo = new DuoControl(new DuoDevice(duoCalls));
        return List.of(new Harness(single, single::streaming, single.commandLock(), singleCalls),
            new Harness(duo, duo::streaming, duo.commandLock(), duoCalls));
    }

    private record Harness(ControlRsp<?> control, BooleanSupplier streaming, ReentrantLock lock,
                           NativeCalls nativeCalls) {}

    private static final class NativeCalls
    {
        private Runnable init = () -> {};
        private Runnable uninit = () -> {};
        private int uninitializations;
        private int releases;

        private void uninitialize() { uninitializations++; uninit.run(); }
    }

    private static final class SingleDevice extends Rsp1Device
    {
        private final NativeCalls calls;
        private SingleDevice(NativeCalls calls) { super(null, null); this.calls = calls; }
        @Override public void initStreamA(IDeviceEventListener events, IStreamListener stream) { calls.init.run(); }
        @Override public void uninitialize() { calls.uninitialize(); }
        @Override public void release() { calls.releases++; }
    }

    private static final class DuoDevice extends RspDuoDevice
    {
        private final NativeCalls calls;
        private DuoDevice(NativeCalls calls) { super(null, null); this.calls = calls; }
        @Override public void initStreamA(IDeviceEventListener events, IStreamListener stream) { calls.init.run(); }
        @Override public void uninitialize() { calls.uninitialize(); }
        @Override public void release() { calls.releases++; }
    }

    private static final class SingleControl extends ControlRsp1
    {
        private SingleControl(Rsp1Device device) { super(device); }
        private boolean streaming() { return mStreaming; }
        private ReentrantLock commandLock() { return mStreamingLock; }
    }

    private static final class DuoControl extends ControlRspDuoTuner1Single
    {
        private DuoControl(RspDuoDevice device) { super(device); }
        private boolean streaming() { return mStreaming; }
        private ReentrantLock commandLock() { return mStreamingLock; }
    }

    private static void await(CountDownLatch latch)
    {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch(InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
