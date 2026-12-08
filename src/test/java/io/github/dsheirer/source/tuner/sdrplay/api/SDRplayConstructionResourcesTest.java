package io.github.dsheirer.source.tuner.sdrplay.api;

import java.lang.foreign.Arena;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SDRplayConstructionResourcesTest
{
    @Test
    void failedChildOpenReleasesOnlyItsLocalArenaAndLeavesTheRootOpen()
    {
        try(Arena root = Arena.ofShared())
        {
            var rootBuffer = root.allocate(64);
            AtomicInteger nativeCloses = new AtomicInteger();
            for(int retry = 0; retry < 100; retry++)
            {
                Arena child = Arena.ofShared();
                var childBuffer = child.allocate(64);
                SDRplay.cleanupFailedOpen(child, true, false, nativeCloses::incrementAndGet,
                    new IllegalStateException("Version query failed"));
                assertFalse(childBuffer.scope().isAlive());
                assertTrue(rootBuffer.scope().isAlive());
            }
            assertEquals(0, nativeCloses.get(), "A failed device session never closes the root's native API");
        }
    }

    @Test
    void failedStandaloneOpenClosesItsNativeApiBeforeReleasingItsArena()
    {
        Arena arena = Arena.ofShared();
        var buffer = arena.allocate(64);
        AtomicInteger nativeCloses = new AtomicInteger();
        SDRplay.cleanupFailedOpen(arena, true, true, () ->
        {
            assertTrue(buffer.scope().isAlive());
            nativeCloses.incrementAndGet();
        }, new IllegalStateException("Version query failed"));
        assertEquals(1, nativeCloses.get());
        assertFalse(buffer.scope().isAlive());
    }

    @Test
    void failedNativeOpenHasNoAcquiredNativeApiToClose()
    {
        Arena arena = Arena.ofShared();
        AtomicInteger nativeCloses = new AtomicInteger();
        SDRplay.cleanupFailedOpen(arena, false, true, nativeCloses::incrementAndGet,
            new IllegalStateException("Open failed"));
        assertEquals(0, nativeCloses.get());
        assertFalse(arena.scope().isAlive());
    }

    @Test
    void failedNativeCloseDoesNotLeakArenaOrReplaceTheConstructionFailure()
    {
        Arena arena = Arena.ofShared();
        var failure = new IllegalStateException("Version query failed");
        var closeFailure = new IllegalStateException("Close failed");
        SDRplay.cleanupFailedOpen(arena, true, true, () -> { throw closeFailure; }, failure);
        assertArrayEquals(new Throwable[]{closeFailure}, failure.getSuppressed());
        assertFalse(arena.scope().isAlive());
    }
}
