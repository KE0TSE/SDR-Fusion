/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.configuration;

import io.github.dsheirer.database.settings.ApplicationSettingsStore;
import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerType;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerConfiguration;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TunerConfigurationManagerIdentityTest
{
    @Test void learnedBindingUpdatesPreserveAllExistingConfigurationAndDisabledKeys()
    {
        String id = "AIRSPY USB Bus:1 Port:2";
        TunerSettings original = new TunerSettings();
        AirspyTunerConfiguration configuration = new AirspyTunerConfiguration(id);
        configuration.setFrequency(851_012_500);
        original.setTunerConfigurations(List.of(configuration));
        original.setDisabledTuners(List.of(new DisabledTuner(TunerClass.AIRSPY, id)));
        MemoryStore store = new MemoryStore(original, false);
        TunerConfigurationManager manager = new TunerConfigurationManager(store, Runnable::run);
        TunerIdentityBinding binding = new TunerIdentityBinding(id, "AIRSPY", "synthetic-serial", "usb:1:4", true);
        manager.setIdentityBindings(List.of(binding));
        assertTrue(manager.isIdentityBindingsAvailable());
        assertEquals(List.of(binding), manager.getIdentityBindings());
        assertThrows(UnsupportedOperationException.class, () -> manager.getIdentityBindings().clear());
        TunerSettings written = store.writes.getLast();
        assertEquals(List.of(binding), written.getIdentityBindings());
        assertEquals(original.getDisabledTuners(), written.getDisabledTuners());
        assertSame(configuration, written.getTunerConfigurations().getFirst());
        assertEquals(id, configuration.getUniqueID());
        assertEquals(851_012_500, configuration.getFrequency());
        manager.setIdentityBindings(List.of(binding));
        assertEquals(1, store.writes.size(), "An unchanged attachment must not schedule recurring settings writes");
        assertEquals(1, store.durableWrites, "New receiver ownership must commit before discovery can start hardware");
        assertThrows(IllegalArgumentException.class, () -> manager.setIdentityBindings(List.of(binding, binding)));
        assertEquals(List.of(binding), manager.getIdentityBindings());
    }

    @Test void failedReadCannotOverwriteStoredSerialAmbiguityWithDefaults()
    {
        MemoryStore store = new MemoryStore(new TunerSettings(), true);
        TunerConfigurationManager manager = new TunerConfigurationManager(store, Runnable::run);
        assertFalse(manager.isIdentityBindingsAvailable());
        assertThrows(IllegalStateException.class, () -> manager.setIdentityBindings(List.of()));
        manager.saveConfigurations();
        manager.getTunerConfiguration(TunerType.AIRSPY_R820T, "AIRSPY USB Bus:1 Port:2");
        assertTrue(store.writes.isEmpty());
    }

    @Test void failedWriteRetainsCommittedBindingsAndBlocksFurtherIdentityOwnership()
    {
        TunerIdentityBinding prior = new TunerIdentityBinding("port-id", "RTL2832", "00000001", "usb:1:1", false);
        TunerSettings original = new TunerSettings();
        original.setIdentityBindings(List.of(prior));
        MemoryStore store = new MemoryStore(original, false);
        TunerConfigurationManager manager = new TunerConfigurationManager(store, Runnable::run);
        store.failWrite = true;
        TunerIdentityBinding collision = new TunerIdentityBinding("port-id", "RTL2832", "00000001", "usb:1:1", true);
        assertThrows(IllegalStateException.class, () -> manager.setIdentityBindings(List.of(collision)));
        assertEquals(List.of(prior), manager.getIdentityBindings(), "Uncommitted state must not replace the durable cache");
        assertFalse(manager.isIdentityBindingsAvailable(), "A disappeared duplicate cannot make a failed identity write safe");
        store.failWrite = false;
        assertThrows(IllegalStateException.class, () -> manager.setIdentityBindings(List.of(prior)));
        manager.saveConfigurations();
        assertTrue(store.writes.isEmpty(), "A later ordinary save cannot overwrite failed ownership evidence with defaults");
    }

    @Test void anOlderConfigurationSnapshotMustBeEnqueuedBeforeANewerIdentityCommit() throws Exception
    {
        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        MemoryStore store = new MemoryStore(new TunerSettings(), false)
        {
            @Override public void saveLater(String key, Object value)
            {
                captured.countDown();
                try { assertTrue(release.await(2, TimeUnit.SECONDS)); }
                catch(InterruptedException failure) { throw new AssertionError(failure); }
                super.saveLater(key, value);
            }
        };
        TunerConfigurationManager manager = new TunerConfigurationManager(store, Runnable::run);
        TunerIdentityBinding binding = new TunerIdentityBinding("port-id", "AIRSPY", "radio", "usb:1:1", false);
        try(var executor = Executors.newFixedThreadPool(2))
        {
            var earlier = executor.submit(manager::saveConfigurations);
            assertTrue(captured.await(1, TimeUnit.SECONDS));
            var identity = executor.submit(() -> manager.setIdentityBindings(List.of(binding)));
            try
            {
                assertThrows(TimeoutException.class, () -> identity.get(50, TimeUnit.MILLISECONDS),
                    "An in-flight old snapshot must not be allowed to enqueue after the durable identity update");
            }
            finally { release.countDown(); }
            earlier.get(2, TimeUnit.SECONDS);
            identity.get(2, TimeUnit.SECONDS);
        }
        assertTrue(store.writes.getFirst().getIdentityBindings().isEmpty());
        assertEquals(List.of(binding), store.writes.getLast().getIdentityBindings());
        assertEquals(1, store.durableWrites);
    }

    private static class MemoryStore extends ApplicationSettingsStore
    {
        final TunerSettings loaded;
        final boolean failRead;
        boolean failWrite;
        int durableWrites;
        final List<TunerSettings> writes = new ArrayList<>();
        MemoryStore(TunerSettings loaded, boolean failRead)
        {
            super(Path.of("identity-test-unused.sqlite"));
            this.loaded = loaded;
            this.failRead = failRead;
        }
        @Override public <T> Optional<T> load(String key, Class<T> type) throws IOException
        {
            if(failRead) throw new IOException("injected settings read failure");
            return Optional.of(type.cast(loaded));
        }
        @Override public void saveLater(String key, Object value) { writes.add((TunerSettings)value); }
        @Override public void save(String key, Object value) throws IOException
        {
            if(failWrite) throw new IOException("injected settings write failure");
            durableWrites++;
            writes.add((TunerSettings)value);
        }
    }
}
