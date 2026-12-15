/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * *****************************************************************************
 */

package io.github.dsheirer.source.tuner.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.dsheirer.sdrplay.SDRplayError;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class TunerManagerUsbRescanTest
{
    @Test
    void missingSdrplayApiWarnsOncePerStartupAndServiceFailuresAlwaysWarn()
    {
        Logger logger = (Logger)LoggerFactory.getLogger(TunerManager.class);
        var messages = new ListAppender<ILoggingEvent>();
        TunerManager manager = new TunerManager(null);
        TunerManager nextStartup = new TunerManager(null);
        var failure = new IllegalStateException("Simulated discovery failure");
        messages.start();
        logger.addAppender(messages);
        try
        {
            manager.logSdrplayDiscoveryFailure(SDRplayError.API_NOT_FOUND, failure);
            manager.logSdrplayDiscoveryFailure(SDRplayError.API_NOT_FOUND, failure);
            manager.logSdrplayDiscoveryFailure(SDRplayError.SERVICE_NOT_RESPONDING, failure);
            manager.logSdrplayDiscoveryFailure(SDRplayError.SERVICE_NOT_RESPONDING, failure);
            manager.logSdrplayDiscoveryFailure(SDRplayError.API_NOT_FOUND, failure);
            nextStartup.logSdrplayDiscoveryFailure(SDRplayError.API_NOT_FOUND, failure);

            var warnings = messages.list.stream().filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList();
            assertEquals(4, warnings.size());
            assertTrue(warnings.getFirst().contains("restart VCE"));
            assertEquals(warnings.getFirst(), warnings.getLast());
            assertTrue(warnings.get(1).contains("retaining existing tuners"));
            assertEquals(warnings.get(1), warnings.get(2));
        }
        finally
        {
            logger.detachAppender(messages);
            messages.stop();
            manager.stop();
            nextStartup.stop();
        }
    }

    @Test
    void manualRequestDuringAutomaticScanCompletesOnlyAfterExplicitPass() throws Exception
    {
        CountDownLatch automaticStarted = new CountDownLatch(1), release = new CountDownLatch(1);
        List<Boolean> modes = new ArrayList<>();
        AtomicReference<Thread> scanThread = new AtomicReference<>();
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverHardwareTuners(boolean explicit)
            {
                modes.add(explicit);
                if(!explicit)
                {
                    scanThread.set(Thread.currentThread());
                    automaticStarted.countDown();
                    await(release);
                }
                else assertSame(scanThread.get(), Thread.currentThread());
                return 1;
            }
        };
        try
        {
            manager.startUsbRecoveryMonitoring();
            assertTrue(automaticStarted.await(5, TimeUnit.SECONDS));
            CompletableFuture<Integer> first = manager.requestUsbTunerRescan();
            CompletableFuture<Integer> second = manager.requestUsbTunerRescan();
            assertSame(first, second);
            assertFalse(first.isDone());
            assertNotSame(Thread.currentThread(), scanThread.get());
            release.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS));
            assertEquals(List.of(false, true), modes);
        }
        finally { release.countDown(); manager.stop(); }
    }

    @Test
    void completionCallbackCanRequestAFreshExplicitScanWithoutLosingAdmission() throws Exception
    {
        CountDownLatch firstStarted = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        AtomicInteger scans = new AtomicInteger();
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverHardwareTuners(boolean explicit)
            {
                assertTrue(explicit);
                int scan = scans.incrementAndGet();
                if(scan == 1)
                {
                    firstStarted.countDown();
                    await(releaseFirst);
                }
                return scan;
            }
        };
        try
        {
            CompletableFuture<Integer> first = manager.requestUsbTunerRescan();
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            AtomicReference<CompletableFuture<Integer>> next = new AtomicReference<>();
            CompletableFuture<Integer> completion = first.thenCompose(result -> {
                CompletableFuture<Integer> requested = manager.requestUsbTunerRescan();
                next.set(requested);
                return requested;
            });
            releaseFirst.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS));
            assertEquals(2, completion.get(5, TimeUnit.SECONDS));
            assertNotSame(first, next.get());
            assertEquals(2, scans.get());
        }
        finally { releaseFirst.countDown(); manager.stop(); }
    }

    @Test
    void explicitRescanIncludesBothBackendsOnOneLifecycleWorker() throws Exception
    {
        AtomicInteger usbScans = new AtomicInteger(), rspScans = new AtomicInteger();
        AtomicReference<Thread> usbThread = new AtomicReference<>(), rspThread = new AtomicReference<>();
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverUSBTuners(boolean explicit)
            {
                assertTrue(explicit);
                usbScans.incrementAndGet();
                usbThread.set(Thread.currentThread());
                return 2;
            }
            @Override int discoverSdrPlayTuners(boolean explicit)
            {
                assertTrue(explicit);
                rspScans.incrementAndGet();
                rspThread.set(Thread.currentThread());
                return 1;
            }
        };
        try
        {
            assertEquals(3, manager.requestUsbTunerRescan().get(5, TimeUnit.SECONDS));
            assertEquals(1, usbScans.get());
            assertEquals(1, rspScans.get());
            assertSame(usbThread.get(), rspThread.get());
            assertNotSame(Thread.currentThread(), usbThread.get());
        }
        finally { manager.stop(); }
    }

    @Test
    void unavailableUsbBackendDoesNotPreventSdrplayDiscovery() throws Exception
    {
        AtomicInteger rspScans = new AtomicInteger();
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverUSBTuners(boolean explicit) { return USB_RESCAN_UNAVAILABLE; }
            @Override int discoverSdrPlayTuners(boolean explicit) { rspScans.incrementAndGet(); return 1; }
        };
        try
        {
            assertEquals(1, manager.requestUsbTunerRescan().get(5, TimeUnit.SECONDS));
            assertEquals(1, rspScans.get());
        }
        finally { manager.stop(); }
    }

    @Test
    void failedUsbBackendStillScansSdrplayAndReportsIncompleteResult() throws Exception
    {
        AtomicInteger rspScans = new AtomicInteger();
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverUSBTuners(boolean explicit) { return USB_RESCAN_FAILED; }
            @Override int discoverSdrPlayTuners(boolean explicit) { rspScans.incrementAndGet(); return 1; }
        };
        try
        {
            assertEquals(TunerManager.USB_RESCAN_FAILED, manager.requestUsbTunerRescan().get(5, TimeUnit.SECONDS));
            assertEquals(1, rspScans.get());
        }
        finally { manager.stop(); }
    }

    @Test
    void automaticMonitoringIncludesSdrplayWithoutNativeHotplugNotifications() throws Exception
    {
        AtomicInteger usbScans = new AtomicInteger(), rspScans = new AtomicInteger();
        CountDownLatch scanned = new CountDownLatch(1);
        TunerManager manager = new TunerManager(null)
        {
            @Override int discoverUSBTuners(boolean explicit)
            {
                assertFalse(explicit);
                usbScans.incrementAndGet();
                return 0;
            }
            @Override int discoverSdrPlayTuners(boolean explicit)
            {
                assertFalse(explicit);
                rspScans.incrementAndGet();
                scanned.countDown();
                return 1;
            }
        };
        try
        {
            manager.startUsbRecoveryMonitoring();
            assertTrue(scanned.await(5, TimeUnit.SECONDS));
            assertEquals(1, usbScans.get());
            assertEquals(1, rspScans.get());
        }
        finally { manager.stop(); }
    }

    @Test
    void hotplugCallbackOnlyRecordsChangeAndExplicitScanRemainsBoundedOnFailure() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger scans = new AtomicInteger();
        TestTunerManager manager = new TestTunerManager(() -> {
            scans.incrementAndGet();
            started.countDown();
            await(release);
            throw new IllegalStateException("test enumeration failure");
        });
        try
        {
            manager.new HotplugEventSupport(() -> {}, null).processEvent(null, null,
                org.usb4java.LibUsb.HOTPLUG_EVENT_DEVICE_LEFT, null);
            assertEquals(0, scans.get(), "The native callback only records the changed inventory revision");
            var active = manager.requestUsbTunerRescan();
            assertTrue(started.await(1, TimeUnit.SECONDS));
            release.countDown();
            org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.ExecutionException.class,
                () -> active.get(1, TimeUnit.SECONDS));
            assertTrue(manager.stopUsbRescanWorker(1, TimeUnit.SECONDS));
            assertEquals(1, scans.get());
        }
        finally { release.countDown(); manager.stopUsbRescanWorker(1, TimeUnit.SECONDS); }
    }

    @Test
    void recoveryMonitoringRetriesFailedScanWithoutAnotherHotplugEvent() throws Exception
    {
        AtomicInteger scans = new AtomicInteger();
        CountDownLatch recovered = new CountDownLatch(1);
        TestTunerManager manager = new TestTunerManager(() -> {
            if(scans.incrementAndGet() == 1) throw new IllegalStateException("temporary enumeration failure");
            recovered.countDown();
            return 0;
        });
        try
        {
            manager.startUsbRecoveryMonitoring();
            assertTrue(recovered.await(7, TimeUnit.SECONDS), "Periodic recovery must survive its first failed scan");
            assertTrue(scans.get() >= 2);
        }
        finally { manager.stop(); }
    }

    @Test
    void hotplugDuringScanIsCoalescedWithoutNativeWorkOnCallbackThread() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger scans = new AtomicInteger();
        TestTunerManager manager = new TestTunerManager(() -> {
            if(scans.incrementAndGet() == 1) { started.countDown(); await(release); }
            return 0;
        });
        try
        {
            var result = manager.requestUsbTunerRescan();
            assertTrue(started.await(1, TimeUnit.SECONDS));
            // Null native arguments prove the callback does not retain, dereference, or open the device.
            var callback = manager.new HotplugEventSupport(() -> {}, null);
            for(int event = 0; event < 100; event++)
                callback.processEvent(null, null, org.usb4java.LibUsb.HOTPLUG_EVENT_DEVICE_ARRIVED, null);
            release.countDown();
            assertEquals(0, result.get(2, TimeUnit.SECONDS));
            assertEquals(2, scans.get());
        }
        finally { release.countDown(); manager.stopUsbRescanWorker(1, TimeUnit.SECONDS); }
    }

    @Test
    void concurrentRequestsShareOneBackgroundScan() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger scanCount = new AtomicInteger();
        AtomicReference<Thread> scanThread = new AtomicReference<>();
        TestTunerManager manager = new TestTunerManager(() ->
        {
            scanCount.incrementAndGet();
            scanThread.set(Thread.currentThread());
            started.countDown();
            await(release);
            return 1;
        });

        try
        {
            Thread requestingThread = Thread.currentThread();
            CompletableFuture<Integer> first = manager.requestUsbTunerRescan();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            CompletableFuture<Integer> second = manager.requestUsbTunerRescan();

            assertSame(first, second);
            assertNotSame(requestingThread, scanThread.get());
            release.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS));
            assertEquals(1, scanCount.get());
        }
        finally
        {
            release.countDown();
            manager.stopUsbRescanWorker(1, TimeUnit.SECONDS);
        }
    }

    @Test
    void completedScanAllowsOneNewRequest() throws Exception
    {
        AtomicInteger scanCount = new AtomicInteger();
        TestTunerManager manager = new TestTunerManager(() ->
        {
            scanCount.incrementAndGet();
            return 0;
        });

        try
        {
            CompletableFuture<Integer> first = manager.requestUsbTunerRescan();
            assertEquals(0, first.get(5, TimeUnit.SECONDS));
            CompletableFuture<Integer> second = manager.requestUsbTunerRescan();
            assertNotSame(first, second);
            assertEquals(0, second.get(5, TimeUnit.SECONDS));
            assertEquals(2, scanCount.get());
        }
        finally
        {
            manager.stopUsbRescanWorker(1, TimeUnit.SECONDS);
        }
    }

    @Test
    void closeCompletesActiveRequestAndRejectsNewWork() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        TestTunerManager manager = new TestTunerManager(() ->
        {
            started.countDown();

            try
            {
                new CountDownLatch(1).await();
            }
            catch(InterruptedException ie)
            {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }

            return 0;
        });
        CompletableFuture<Integer> active = manager.requestUsbTunerRescan();
        assertTrue(started.await(5, TimeUnit.SECONDS));

        assertTrue(manager.stopUsbRescanWorker(1, TimeUnit.SECONDS));
        assertEquals(TunerManager.USB_RESCAN_UNAVAILABLE, active.get(5, TimeUnit.SECONDS));
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertEquals(TunerManager.USB_RESCAN_UNAVAILABLE,
                manager.requestUsbTunerRescan().get(5, TimeUnit.SECONDS));
    }

    @Test
    void closeTimeoutIsBoundedWhenScanIgnoresInterrupts() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestTunerManager manager = new TestTunerManager(() ->
        {
            started.countDown();
            await(release);
            return 0;
        });

        try
        {
            CompletableFuture<Integer> active = manager.requestUsbTunerRescan();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            long startNanos = System.nanoTime();
            assertFalse(manager.stopUsbRescanWorker(50, TimeUnit.MILLISECONDS));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos) < 1000);
            assertEquals(TunerManager.USB_RESCAN_UNAVAILABLE, active.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    void hotplugStopRetainsLiveThreadAndReportsTimeout() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger interruptCount = new AtomicInteger();
        Thread eventThread = new Thread(() ->
        {
            started.countDown();
            await(release);
        });
        eventThread.setDaemon(true);
        eventThread.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));

        TunerManager tunerManager = new TunerManager(null);
        TunerManager.HotplugEventSupport support = tunerManager.new HotplugEventSupport(
                interruptCount::incrementAndGet, eventThread);

        try
        {
            assertFalse(support.stop(50));
            assertEquals(1, interruptCount.get());
        }
        finally
        {
            release.countDown();
            eventThread.join(5000);
        }

        assertTrue(support.stop(50));
        assertEquals(2, interruptCount.get());
    }

    private static void await(CountDownLatch latch)
    {
        boolean released = false;

        while(!released)
        {
            try
            {
                released = latch.await(5, TimeUnit.SECONDS);
            }
            catch(InterruptedException ie)
            {
                //Simulate native work that does not necessarily respond to Java interruption.
            }
        }
    }

    private static class TestTunerManager extends TunerManager
    {
        private final IntSupplier mScan;

        private TestTunerManager(IntSupplier scan)
        {
            super(null);
            mScan = scan;
        }

        @Override
        int discoverHardwareTuners(boolean explicit)
        {
            return mScan.getAsInt();
        }
    }
}
