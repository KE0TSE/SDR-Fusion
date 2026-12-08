package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.source.SourceException;
import io.github.dsheirer.source.tuner.ITunerErrorListener;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.configuration.TunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.DiscoveredRspTuner;
import io.github.dsheirer.source.tuner.sdrplay.IControlRsp;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.Rsp1bTunerConfiguration;
import io.github.dsheirer.source.tuner.test.TestTunerController;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RspTunerReconciliationTest
{
    @Test
    void newlyAttachedRspIsDiscoveredAndHealthyRescansKeepOneRuntime()
    {
        try(Fixture manager = new Fixture())
        {
            assertEquals(0, manager.reconcileRspTuners(List.of(), true, true));
            Radio radio = new Radio("new-radio");
            assertEquals(1, manager.reconcileRspTuners(List.of(radio), true, true));
            for(int scan = 0; scan < 100; scan++)
                assertEquals(0, manager.reconcileRspTuners(List.of(new Radio("new-radio")), true, true));
            assertSame(radio, manager.getDiscoveredTunerRegistry().find(radio.getId()));
            assertEquals(1, manager.getDiscoveredTunerRegistry().snapshot().size());
            assertEquals(1, radio.created);
            assertEquals(0, radio.closed.get());
        }
    }

    @Test
    void availableDeviceInventoryOmittingSelectedRspDoesNotRetireHealthyRuntime()
    {
        try(Fixture manager = new Fixture())
        {
            Radio radio = new Radio("selected-radio");
            manager.reconcileRspTuners(List.of(radio), true, true);
            assertEquals(0, manager.reconcileRspTuners(List.of(), true, false));
            assertTrue(radio.isAvailable());
            assertTrue(radio.hasTuner());
            assertEquals(1, radio.created);
            assertEquals(0, radio.closed.get());
        }
    }

    @Test
    void reconnectReusesIdentityAndSavedConfigurationWithoutRestartingOtherRadio()
    {
        try(Fixture manager = new Fixture())
        {
            Radio radio = new Radio("returning-radio"), healthy = new Radio("healthy-radio");
            manager.reconcileRspTuners(List.of(radio, healthy), true, true);
            ITunerErrorListener retired = radio.runtimeListener;
            retired.tunerRemoved();
            manager.processUsbRuntimeFailures();
            manager.reconcileRspTuners(List.of(), true, false);
            assertFalse(radio.isAvailable());
            assertFalse(radio.hasTuner());
            assertTrue(manager.getDiscoveredTunerRegistry().contains(radio));
            assertEquals(1, radio.closed.get());

            assertEquals(1, manager.reconcileRspTuners(List.of(new Radio("returning-radio")), true, true));
            assertSame(radio, manager.getDiscoveredTunerRegistry().find(radio.getId()));
            assertTrue(radio.isAvailable());
            assertEquals(2, radio.created);
            assertEquals(855_000_000, radio.getTuner().getTunerController().getFrequency());
            assertEquals(1, healthy.created);
            assertEquals(0, healthy.closed.get());
            Tuner replacement = radio.getTuner();
            retired.setErrorMessage("late retired callback");
            retired.tunerRemoved();
            manager.processUsbRuntimeFailures();
            assertSame(replacement, radio.getTuner());
            assertTrue(radio.isAvailable());
        }
    }

    @Test
    void oneDuoRemovalRetiresBothLogicalRuntimesBeforeReconnection()
    {
        try(Fixture manager = new Fixture())
        {
            Radio master = new Radio("duo-radio", 1), slave = new Radio("duo-radio", 2);
            manager.reconcileRspTuners(List.of(master, slave), true, true);
            master.runtimeListener.tunerRemoved();
            manager.processUsbRuntimeFailures();
            assertFalse(master.isAvailable());
            assertFalse(slave.isAvailable());
            assertFalse(master.hasTuner());
            assertFalse(slave.hasTuner());
            assertEquals(1, master.closed.get());
            assertEquals(1, slave.closed.get());

            assertEquals(2, manager.reconcileRspTuners(List.of(new Radio("duo-radio", 1),
                new Radio("duo-radio", 2)), true, true));
            assertTrue(master.isAvailable());
            assertTrue(slave.isAvailable());
            assertEquals(2, master.created);
            assertEquals(2, slave.created);
            assertEquals(2, manager.getDiscoveredTunerRegistry().snapshot().size());
        }
    }

    @Test
    void incompleteRspInventoryNeverRemovesOrRestartsKnownRadio()
    {
        try(Fixture manager = new Fixture())
        {
            Radio radio = new Radio("inventory-radio");
            manager.reconcileRspTuners(List.of(radio), true, true);
            assertEquals(TunerManager.USB_RESCAN_FAILED, manager.reconcileRspTuners(List.of(), false, true));
            assertSame(radio, manager.getDiscoveredTunerRegistry().find(radio.getId()));
            assertTrue(radio.isAvailable());
            assertEquals(1, radio.created);
            assertEquals(0, radio.closed.get());
        }
    }

    @Test
    void disabledAndSetupOperatorIntentSurvivesReconnection()
    {
        try(Fixture manager = new Fixture())
        {
            Radio disabled = new Radio("disabled-radio"), setup = new Radio("setup-radio");
            disabled.setEnabled(false);
            manager.reconcileRspTuners(List.of(disabled, setup), true, true);
            assertTrue(setup.enterSetup());
            setup.runtimeListener.tunerRemoved();
            manager.processUsbRuntimeFailures();
            manager.reconcileRspTuners(List.of(), true, false);
            assertEquals(1, manager.reconcileRspTuners(List.of(new Radio("disabled-radio"), new Radio("setup-radio")), true, true));
            assertFalse(disabled.isEnabled());
            assertEquals(0, disabled.created);
            assertEquals(DiscoveredTuner.OperatorState.SETUP, setup.getOperatorState());
            assertTrue(setup.isAvailable());
            assertFalse(setup.isAvailableForAllocation());
        }
    }

    @Test
    void failedStartupRemainsEnabledAndCanRecoverOnExplicitRescan()
    {
        try(Fixture manager = new Fixture())
        {
            Radio radio = new Radio("busy-radio");
            radio.failStart = true;
            assertEquals(TunerManager.USB_RESCAN_FAILED, manager.reconcileRspTuners(List.of(radio), true, true));
            assertTrue(radio.isEnabled(), "A failed hardware start must preserve the operator's Live intent");
            assertEquals(TunerStatus.ERROR, radio.getTunerStatus());
            assertEquals(1, radio.closed.get());
            radio.failStart = false;
            assertEquals(1, manager.reconcileRspTuners(List.of(new Radio("busy-radio")), true, true));
            assertTrue(radio.isAvailable());
            assertEquals(2, radio.created);
        }
    }

    @Test
    void nativeRemovalCallbackDoesNotWaitForLifecycleLockOrStopHardware() throws Exception
    {
        try(Fixture manager = new Fixture(); var holder = Executors.newSingleThreadExecutor();
            var callbacks = Executors.newSingleThreadExecutor())
        {
            Radio radio = new Radio("callback-radio");
            manager.reconcileRspTuners(List.of(radio), true, true);
            DiscoveredTuner lifecycle = radio;
            CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
            var reservation = holder.submit(() -> {
                assertTrue(lifecycle.tryAcquireForAllocation());
                held.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch(InterruptedException exception) { throw new AssertionError(exception); }
                finally { lifecycle.releaseAfterAllocation(); }
            });
            try
            {
                assertTrue(held.await(1, TimeUnit.SECONDS));
                callbacks.submit(() -> radio.runtimeListener.tunerRemoved()).get(1, TimeUnit.SECONDS);
                assertFalse(radio.isAvailable());
                assertTrue(radio.hasTuner());
                assertEquals(0, radio.closed.get());
            }
            finally { release.countDown(); }
            reservation.get(1, TimeUnit.SECONDS);
            manager.processUsbRuntimeFailures();
            assertFalse(radio.hasTuner());
            assertEquals(1, radio.closed.get());
        }
    }

    private static final class Fixture extends TunerManager implements AutoCloseable
    {
        Fixture() { super(null); }
        @Override boolean startAndConfigureTuner(DiscoveredTuner radio)
        {
            ((DiscoveredHardwareTuner)radio).enableManagedRecovery();
            radio.configureOnStart(tuner -> new Rsp1bTunerConfiguration(radio.getId()));
            radio.startConfigured();
            getDiscoveredTunerRegistry().add(radio);
            return true;
        }
        @Override public void close() { stop(); }
    }

    private static final class Radio extends DiscoveredRspTuner<IControlRsp>
    {
        int created;
        final AtomicInteger closed = new AtomicInteger();
        ITunerErrorListener runtimeListener;
        boolean failStart;
        final int logicalTuner;

        Radio(String serial) { this(serial, 0); }
        Radio(String serial, int logicalTuner)
        {
            super(new DeviceInfo(logicalTuner == 0 ? DeviceType.RSP1B : DeviceType.RSPduo, serial));
            this.logicalTuner = logicalTuner;
        }

        @Override public String getId()
        {
            return logicalTuner == 0 ? super.getId() :
                "RSPduo Tuner " + logicalTuner + " SER#" + getDeviceInfo().getSerialNumber();
        }

        @Override protected Tuner createTuner()
        {
            created++;
            TestTunerController controller = new TestTunerController()
            {
                @Override public void start() throws SourceException
                {
                    if(failStart) throw new SourceException("test startup failure");
                }
                @Override public void stop() { closed.incrementAndGet(); }
                @Override public void apply(TunerConfiguration config) throws SourceException
                { setFrequency(855_000_000); }
            };
            runtimeListener = createRuntimeListener();
            return new Tuner(controller, runtimeListener)
            {
                @Override public int getMaximumUSBBitsPerSecond() { return 0; }
                @Override public String getUniqueID() { return getDeviceInfo().getSerialNumber(); }
                @Override public TunerClass getTunerClass() { return TunerClass.RSP; }
                @Override public String getPreferredName() { return "Test RSP1B"; }
                @Override public double getSampleSize() { return 16; }
            };
        }
    }
}
