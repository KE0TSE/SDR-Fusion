package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.database.SdrTrunkDatabaseSchema;
import io.github.dsheirer.database.settings.ReceiverNicknameSchema;
import io.github.dsheirer.database.settings.ReceiverNicknameStore;
import io.github.dsheirer.source.tuner.ITunerErrorListener;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerType;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerConfiguration;
import io.github.dsheirer.source.tuner.configuration.TunerConfiguration;
import io.github.dsheirer.source.tuner.configuration.TunerConfigurationManager;
import io.github.dsheirer.source.tuner.configuration.TunerIdentityBinding;
import io.github.dsheirer.source.tuner.sdrplay.DiscoveredRspTuner;
import io.github.dsheirer.source.tuner.sdrplay.IControlRsp;
import io.github.dsheirer.source.tuner.sdrplay.DeviceSelectionMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.test.TestTunerController;
import io.github.dsheirer.web.tuner.TunerAdministrationService;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TunerSerialReconciliationTest
{
    @TempDir Path temporary;

    @Test
    void airspyAndRtlPortSwapsKeepWrappersSettingsNicknamesAndRecoveryOwners() throws Exception
    {
        for(TunerClass family: List.of(TunerClass.AIRSPY, TunerClass.RTL2832))
        {
            try(Fixture manager = new Fixture())
            {
                UsbRadio first = new UsbRadio(family, 1, 1, "serial-a", true);
                UsbRadio second = new UsbRadio(family, 2, 2, "serial-b", true);
                TunerConfiguration firstConfig = manager.settings.configuration(first.getId());
                firstConfig.setFrequency(851_012_500);
                firstConfig.setFrequencyCorrection(1.25);
                TunerConfiguration secondConfig = manager.settings.configuration(second.getId());
                secondConfig.setFrequency(852_012_500);
                secondConfig.setFrequencyCorrection(-2.5);
                assertEquals(2, manager.reconcileIdentifiedUsbTuners(List.of(first, second), true, true));
                String firstId = first.getId(), secondId = second.getId();
                String firstWebId = TunerAdministrationService.opaqueId(first);
                ReceiverNicknameStore nicknames = nicknames(family.name());
                nicknames.set(firstWebId, "Roof antenna");

                Set<DiscoveredHardwareTuner> pending = new HashSet<>();
                List<DiscoveredHardwareTuner> resumed = new ArrayList<>();
                manager.setUsbRecoveryListener(new UsbTunerRecoveryListener()
                {
                    @Override public void tunerUnavailable(DiscoveredHardwareTuner radio) { pending.add(radio); }
                    @Override public void tunerAvailable(DiscoveredHardwareTuner radio)
                    {
                        if(pending.remove(radio)) resumed.add(radio);
                    }
                });
                second.setEnabled(false);
                manager.reconcileIdentifiedUsbTuners(List.of(), true, false);
                assertTrue(pending.contains(first));
                manager.reconcileIdentifiedUsbTuners(List.of(
                    new UsbRadio(family, 2, 3, "serial-a", true),
                    new UsbRadio(family, 1, 4, "serial-b", true)), true, true);

                assertSame(first, manager.getDiscoveredTunerRegistry().find(firstId));
                assertSame(second, manager.getDiscoveredTunerRegistry().find(secondId));
                assertTrue(first.isAt(1, "2"));
                assertTrue(second.isAt(1, "1"));
                assertEquals(2, first.created.get());
                assertEquals(1, second.created.get(), "A port move cannot restart an explicitly disabled radio");
                assertFalse(second.isEnabled());
                assertSame(firstConfig, first.getTunerConfiguration());
                assertSame(secondConfig, second.getTunerConfiguration());
                assertEquals(851_012_500, first.getTuner().getTunerController().getFrequency());
                assertEquals(1.25, first.getTuner().getTunerController().getFrequencyCorrection());
                assertEquals(firstWebId, TunerAdministrationService.opaqueId(first));
                assertEquals("Roof antenna", nicknames.get(TunerAdministrationService.opaqueId(first)));
                assertEquals(List.of(first), resumed, "Remembered channel recovery must retain its original wrapper owner");

                assertTrue(first.enterSetup());
                manager.reconcileIdentifiedUsbTuners(List.of(), true, false);
                manager.reconcileIdentifiedUsbTuners(List.of(new UsbRadio(family, 3, 5, "serial-a", true)), true, true);
                assertEquals(DiscoveredTuner.OperatorState.SETUP, first.getOperatorState());
                assertFalse(first.isAvailableForAllocation());
                assertSame(firstConfig, first.getTunerConfiguration());
                assertTrue(first.isAt(1, "3"));
            }
        }
    }

    @Test
    void aDifferentSerialAtTheSamePortCannotInheritTheFormerRadiosSettingsOrNickname() throws Exception
    {
        try(Fixture manager = new Fixture())
        {
            UsbRadio original = new UsbRadio(TunerClass.AIRSPY, 1, 1, "original", true);
            TunerConfiguration saved = manager.settings.configuration(original.getId());
            saved.setFrequency(851_012_500);
            manager.reconcileIdentifiedUsbTuners(List.of(original), true, true);
            String formerId = original.getId();
            ReceiverNicknameStore nicknames = nicknames("replacement");
            nicknames.set(TunerAdministrationService.opaqueId(original), "Original antenna");
            UsbRadio replacement = new UsbRadio(TunerClass.AIRSPY, 1, 2, "replacement", true);
            manager.reconcileIdentifiedUsbTuners(List.of(replacement), true, true);
            assertNotEquals(formerId, replacement.getId());
            assertSame(original, manager.getDiscoveredTunerRegistry().find(formerId));
            assertFalse(original.isAvailable());
            assertTrue(replacement.isAvailable());
            assertNotSame(saved, replacement.getTunerConfiguration());
            assertEquals(DEFAULT_FREQUENCY, replacement.getTunerConfiguration().getFrequency());
            assertEquals("", nicknames.get(TunerAdministrationService.opaqueId(replacement)));
            assertEquals("Original antenna", nicknames.get(TunerAdministrationService.opaqueId(original)));
        }
    }

    @Test
    void missingUsbSerialUsesOnlyItsPort()
    {
        try(Fixture manager = new Fixture())
        {
            UsbRadio original = new UsbRadio(TunerClass.RTL2832, 1, 1, "", true);
            TunerConfiguration saved = manager.settings.configuration(original.getId());
            saved.setFrequency(851_012_500);
            manager.reconcileIdentifiedUsbTuners(List.of(original), true, true);
            assertTrue(original.isAvailable());
            UsbRadio otherPort = new UsbRadio(TunerClass.RTL2832, 2, 2, "", true);
            manager.reconcileIdentifiedUsbTuners(List.of(otherPort), true, true);
            assertNotEquals(original.getId(), otherPort.getId());
            assertEquals(DEFAULT_FREQUENCY, otherPort.getTunerConfiguration().getFrequency());
            manager.reconcileIdentifiedUsbTuners(List.of(new UsbRadio(TunerClass.RTL2832, 1, 3, "", true)), true, true);
            assertTrue(original.isAvailable());
            assertSame(saved, original.getTunerConfiguration());
        }
    }

    @Test
    void anIncompleteIdentityReadBlocksUnknownStartupWithoutRestartingItsHealthyPeer()
    {
        try(Fixture manager = new Fixture())
        {
            UsbRadio healthy = new UsbRadio(TunerClass.AIRSPY, 1, 1, "healthy", true);
            manager.reconcileIdentifiedUsbTuners(List.of(healthy), true, true);
            UsbRadio unknown = new UsbRadio(TunerClass.RTL2832, 2, 2, "unconfirmed", false);
            assertEquals(TunerManager.USB_RESCAN_FAILED, manager.reconcileIdentifiedUsbTuners(List.of(
                new UsbRadio(TunerClass.AIRSPY, 1, 1, "healthy", true), unknown), true, true));
            assertEquals(0, unknown.created.get());
            assertEquals(1, manager.getDiscoveredTunerRegistry().snapshot().size());
            assertEquals(1, healthy.created.get());
            assertEquals(0, healthy.closed.get());
            assertTrue(healthy.isAvailable());
        }
    }

    @Test
    void incompleteIdentityHoldsOnlyItsFamilyWithoutRemovingOrRebindingItsHealthyOwner()
    {
        for(TunerClass family: List.of(TunerClass.RTL2832, TunerClass.AIRSPY, TunerClass.AIRSPY_HF))
        {
            for(boolean unreadableFirst: List.of(false, true))
            {
                try(Fixture manager = new Fixture())
                {
                    UsbRadio healthy = new UsbRadio(family, 1, 1, "healthy", true);
                    assertEquals(1, manager.reconcileIdentifiedUsbTuners(List.of(healthy), true, false));
                    Tuner runtime = healthy.getTuner();
                    String identity = healthy.getId();
                    List<TunerIdentityBinding> bindings = List.copyOf(manager.settings.bindings);
                    UsbRadio unreadable = new UsbRadio(family, 2, 2, "", false);
                    UsbRadio sameFamily = new UsbRadio(family, 3, 3, "new-same-family", true);
                    UsbRadio hackrf = new UsbRadio(TunerClass.HACKRF, 4, 4, "", true);
                    TunerClass otherFamily = family == TunerClass.RTL2832 ? TunerClass.AIRSPY : TunerClass.RTL2832;
                    UsbRadio other = new UsbRadio(otherFamily, 5, 5, "other-family", true);
                    List<DiscoveredUSBTuner> inventory = new ArrayList<>(List.of(
                        new UsbRadio(family, 1, 1, "healthy", true), sameFamily, hackrf, other));
                    inventory.add(unreadableFirst ? 0 : inventory.size(), unreadable);

                    assertEquals(TunerManager.USB_RESCAN_FAILED,
                        manager.reconcileIdentifiedUsbTuners(inventory, true, true));
                    assertEquals(0, unreadable.created.get());
                    assertEquals(0, sameFamily.created.get(), "The unreadable unit could share this serial");
                    assertSame(runtime, healthy.getTuner());
                    assertSame(healthy, manager.getDiscoveredTunerRegistry().find(identity));
                    assertTrue(healthy.isAvailable());
                    assertEquals(1, healthy.created.get());
                    assertEquals(0, healthy.closed.get());
                    assertEquals(bindings, manager.settings.bindings.stream()
                        .filter(binding -> binding.family().equals(family.name())).toList());
                    assertEquals(1, hackrf.created.get());
                    assertEquals(1, other.created.get());
                    assertTrue(hackrf.isAvailable());
                    assertTrue(other.isAvailable());
                    assertEquals(3, manager.getDiscoveredTunerRegistry().snapshot().size());
                }
            }
        }
    }

    @Test
    void incompleteIdentityDoesNotBlockAnotherFamilysExistingRuntimeRecovery()
    {
        for(TunerClass family: List.of(TunerClass.RTL2832, TunerClass.AIRSPY, TunerClass.AIRSPY_HF))
        {
            try(Fixture manager = new Fixture())
            {
                UsbRadio hackrf = new UsbRadio(TunerClass.HACKRF, 1, 1, "", true);
                assertEquals(1, manager.reconcileIdentifiedUsbTuners(List.of(hackrf), true, false));
                Tuner previous = hackrf.getTuner();
                hackrf.setErrorMessage("synthetic runtime failure");
                assertEquals(1, hackrf.closed.get());

                assertEquals(TunerManager.USB_RESCAN_FAILED, manager.reconcileIdentifiedUsbTuners(List.of(
                    new UsbRadio(family, 2, 2, "", false),
                    new UsbRadio(TunerClass.HACKRF, 1, 1, "", true)), true, true));

                assertSame(hackrf, manager.getDiscoveredTunerRegistry().find(hackrf.getId()));
                assertTrue(hackrf.isAvailable());
                assertNotSame(previous, hackrf.getTuner());
                assertEquals(2, hackrf.created.get());
                assertEquals(1, hackrf.closed.get());
            }
        }
    }

    @Test
    void anIncompleteKnownAttachmentBlocksAnotherPortFromBorrowingItsSavedSerialIdentity()
    {
        try(Fixture manager = new Fixture())
        {
            UsbRadio original = new UsbRadio(TunerClass.RTL2832, 1, 1, "shared", true);
            manager.reconcileIdentifiedUsbTuners(List.of(original), true, true);
            String originalId = original.getId();
            List<TunerIdentityBinding> committed = List.copyOf(manager.settings.bindings);
            original.runtimeListener.tunerRemoved();
            manager.processUsbRuntimeFailures();
            assertFalse(original.hasTuner());

            UsbRadio unreadable = new UsbRadio(TunerClass.RTL2832, 1, 2, "", false);
            UsbRadio otherPort = new UsbRadio(TunerClass.RTL2832, 2, 3, "shared", true);
            assertEquals(TunerManager.USB_RESCAN_FAILED,
                manager.reconcileIdentifiedUsbTuners(List.of(unreadable, otherPort), true, true));
            assertEquals(committed, manager.settings.bindings);
            assertSame(original, manager.getDiscoveredTunerRegistry().find(originalId));
            assertEquals(1, manager.getDiscoveredTunerRegistry().snapshot().size());
            assertEquals(1, original.created.get(), "The unconfirmed original must not start on the other unit's port");
            assertEquals(0, unreadable.created.get());
            assertEquals(0, otherPort.created.get());
            assertFalse(original.hasTuner());
            assertTrue(original.isAt(1, "1"));
            assertNotEquals(originalId, otherPort.getId());
        }
    }

    @Test
    void duplicateUsbSerialsStayAtTheirPortsAndPersistAmbiguityAfterARestart()
    {
        MemorySettings persisted = new MemorySettings();
        String firstId, secondId;
        try(Fixture manager = new Fixture(persisted))
        {
            UsbRadio first = new UsbRadio(TunerClass.RTL2832, 1, 1, "00000001", true);
            UsbRadio second = new UsbRadio(TunerClass.RTL2832, 2, 2, "00000001", true);
            persisted.configuration(first.getId()).setFrequency(851_012_500);
            persisted.configuration(second.getId()).setFrequency(852_012_500);
            manager.reconcileIdentifiedUsbTuners(List.of(first, second), true, true);
            firstId = first.getId();secondId = second.getId();
            assertNotEquals(firstId, secondId);
            assertTrue(persisted.bindings.stream().allMatch(TunerIdentityBinding::ambiguousSerial));
            manager.reconcileIdentifiedUsbTuners(List.of(new UsbRadio(TunerClass.RTL2832, 2, 2, "00000001", true)), true, true);
            assertTrue(second.isAvailable());
            assertEquals(1, second.created.get());
            assertTrue(persisted.bindings.stream().allMatch(TunerIdentityBinding::ambiguousSerial));
        }
        MemorySettings reloaded = new MemorySettings();
        reloaded.bindings = List.copyOf(persisted.bindings);
        reloaded.configurations.putAll(persisted.configurations);
        try(Fixture manager = new Fixture(reloaded))
        {
            UsbRadio returning = new UsbRadio(TunerClass.RTL2832, 9, 9, "00000001", true);
            manager.reconcileIdentifiedUsbTuners(List.of(returning), true, true);
            assertNotEquals(firstId, returning.getId());
            assertNotEquals(secondId, returning.getId());
            assertEquals(DEFAULT_FREQUENCY, returning.getTunerConfiguration().getFrequency());
            assertTrue(reloaded.bindings.stream().allMatch(TunerIdentityBinding::ambiguousSerial));
        }
    }

    @Test
    void missingAndDuplicateRspSerialsNeverStartTheFirstCandidate()
    {
        try(Fixture manager = new Fixture())
        {
            RspRadio missing = new RspRadio("");
            RspRadio first = new RspRadio("duplicate"), second = new RspRadio("duplicate");
            assertEquals(TunerManager.USB_RESCAN_FAILED,
                manager.reconcileIdentifiedRspTuners(List.of(missing, first, second), true, true));
            assertEquals(0, missing.created.get());
            assertEquals(0, first.created.get());
            assertEquals(0, second.created.get());
            assertTrue(manager.getDiscoveredTunerRegistry().snapshot().isEmpty());
        }
    }

    @Test
    void selectedRspTunersRemainOwnedWhenTheSdkAvailableInventoryIsEmpty()
    {
        try(Fixture manager = new Fixture())
        {
            RspRadio first = new RspRadio("first"), second = new RspRadio("second");
            assertEquals(2, manager.reconcileIdentifiedRspTuners(List.of(first, second), true, true));
            Tuner firstRuntime = first.getTuner(), secondRuntime = second.getTuner();
            String firstId = first.getId(), secondId = second.getId();
            // GetDevices omits radios selected by this process; absence is not a physical unplug.
            assertEquals(0, manager.reconcileIdentifiedRspTuners(List.of(), true, true));
            assertEquals(0, manager.reconcileIdentifiedRspTuners(List.of(), true, false));
            assertSame(firstRuntime, first.getTuner());
            assertSame(secondRuntime, second.getTuner());
            assertSame(first, manager.getDiscoveredTunerRegistry().find(firstId));
            assertSame(second, manager.getDiscoveredTunerRegistry().find(secondId));
            assertTrue(first.isAvailable());
            assertTrue(second.isAvailable());
            assertEquals(1, first.created.get());
            assertEquals(1, second.created.get());
            assertEquals(0, first.closed.get());
            assertEquals(0, second.closed.get());
            assertTrue(manager.settings.bindings.stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
        }
    }

    @Test
    void anAvailableCloneCollidesWithAnOmittedOwnedRspAndCannotTakeOverAfterItsRemoval()
    {
        try(Fixture manager = new Fixture())
        {
            RspRadio running = new RspRadio("duplicate"), healthy = new RspRadio("healthy");
            manager.reconcileIdentifiedRspTuners(List.of(running, healthy), true, true);
            Tuner runtime = running.getTuner();
            RspRadio additional = new RspRadio("duplicate");
            // The only available descriptor is the second physical radio. Both owned radios are omitted.
            assertEquals(TunerManager.USB_RESCAN_FAILED,
                manager.reconcileIdentifiedRspTuners(List.of(additional), true, true));
            assertSame(runtime, running.getTuner());
            assertTrue(running.isAvailable());
            assertEquals(0, running.closed.get());
            assertEquals(0, additional.created.get());
            assertTrue(healthy.isAvailable());
            assertEquals(1, healthy.created.get());
            assertEquals(0, healthy.closed.get());
            List<TunerIdentityBinding> collided = manager.settings.bindings.stream()
                .filter(binding -> binding.serial().equals("duplicate")).toList();
            assertEquals(1, collided.size(), "One sticky marker records the collision without creating a selectable clone");
            assertTrue(collided.stream().allMatch(TunerIdentityBinding::ambiguousSerial));
            assertTrue(collided.stream().anyMatch(binding -> binding.id().equals(running.getId())));

            running.runtimeListener.tunerRemoved();
            manager.processUsbRuntimeFailures();
            RspRadio remainingClone = new RspRadio("duplicate");
            assertEquals(TunerManager.USB_RESCAN_FAILED,
                manager.reconcileIdentifiedRspTuners(List.of(remainingClone), true, true));
            assertFalse(running.hasTuner());
            assertEquals(1, running.created.get(), "A formerly duplicated serial cannot follow whichever radio remains");
            assertEquals(0, remainingClone.created.get());
            assertTrue(healthy.isAvailable());
            assertEquals(1, healthy.created.get());
            assertEquals(0, healthy.closed.get());
            assertTrue(manager.settings.bindings.stream().filter(binding -> binding.serial().equals("duplicate"))
                .allMatch(TunerIdentityBinding::ambiguousSerial));
        }
    }

    @Test
    void theTwoLogicalDuoTunersDoNotCountAsDuplicatePhysicalRadios()
    {
        try(Fixture manager = new Fixture())
        {
            RspRadio master = new RspRadio("duo", 1), slave = new RspRadio("duo", 2);
            assertEquals(2, manager.reconcileIdentifiedRspTuners(List.of(master, slave), true, true));
            assertEquals(1, master.created.get());
            assertEquals(1, slave.created.get());
            assertNotEquals(master.getId(), slave.getId());
            assertTrue(manager.settings.bindings.stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
        }
    }

    @Test
    void anAvailableDuoSlaveJoinsItsOmittedOwnedMasterWithoutACollision()
    {
        try(Fixture manager = new Fixture())
        {
            RspRadio master = new RspRadio("duo", 1);
            assertEquals(1, manager.reconcileIdentifiedRspTuners(List.of(master), true, true));
            Tuner masterRuntime = master.getTuner();
            RspRadio availableSlave = new RspRadio("duo", 2);
            assertEquals(1, manager.reconcileIdentifiedRspTuners(List.of(availableSlave), true, true));
            assertSame(masterRuntime, master.getTuner());
            assertTrue(master.isAvailable());
            assertTrue(availableSlave.isAvailable());
            assertEquals(1, master.created.get());
            assertEquals(1, availableSlave.created.get());
            assertEquals(0, master.closed.get());
            assertNotEquals(master.getId(), availableSlave.getId());
            assertEquals(2, manager.settings.bindings.size());
            assertTrue(manager.settings.bindings.stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
            // Once both logical tuners are selected, neither needs an available descriptor to stay owned.
            assertEquals(0, manager.reconcileIdentifiedRspTuners(List.of(), true, true));
            assertEquals(1, master.created.get());
            assertEquals(1, availableSlave.created.get());
            assertEquals(0, master.closed.get());
            assertEquals(0, availableSlave.closed.get());
        }
    }

    @Test
    void failedIdentityPersistenceBlocksNewUsbAndRspOwnershipWithoutStoppingHealthyRadios()
    {
        try(Fixture manager = new Fixture())
        {
            UsbRadio usb = new UsbRadio(TunerClass.AIRSPY, 1, 1, "healthy-usb", true);
            RspRadio rsp = new RspRadio("healthy-rsp");
            manager.reconcileIdentifiedUsbTuners(List.of(usb), true, true);
            manager.reconcileIdentifiedRspTuners(List.of(rsp), true, true);
            List<TunerIdentityBinding> committed = manager.settings.bindings;
            manager.settings.failWrites = true;
            UsbRadio newUsb = new UsbRadio(TunerClass.RTL2832, 2, 2, "new-usb", true);
            RspRadio newRsp = new RspRadio("new-rsp");
            assertEquals(TunerManager.USB_RESCAN_FAILED, manager.reconcileIdentifiedUsbTuners(List.of(
                new UsbRadio(TunerClass.AIRSPY, 1, 1, "healthy-usb", true), newUsb), true, true));
            assertEquals(TunerManager.USB_RESCAN_FAILED,
                manager.reconcileIdentifiedRspTuners(List.of(newRsp), true, true));
            assertEquals(committed, manager.settings.bindings);
            assertEquals(0, newUsb.created.get());
            assertEquals(0, newRsp.created.get());
            assertTrue(usb.isAvailable());
            assertTrue(rsp.isAvailable());
            assertEquals(0, usb.closed.get());
            assertEquals(0, rsp.closed.get());
        }
    }

    private ReceiverNicknameStore nicknames(String name) throws Exception
    {
        Path database = temporary.resolve(name + ".sqlite");
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database))
        {
            SdrTrunkDatabaseSchema.create(connection);
            ReceiverNicknameSchema.initializeMissing(connection);
        }
        return new ReceiverNicknameStore(database);
    }

    private static final long DEFAULT_FREQUENCY = 460_662_500;

    private static final class MemorySettings extends TunerConfigurationManager
    {
        List<TunerIdentityBinding> bindings = List.of();
        boolean failWrites;
        final Map<String,TunerConfiguration> configurations = new HashMap<>();
        @Override public boolean isIdentityBindingsAvailable() { return true; }
        @Override public List<TunerIdentityBinding> getIdentityBindings() { return bindings; }
        @Override public void setIdentityBindings(List<TunerIdentityBinding> next)
        {
            if(failWrites) throw new IllegalStateException("injected identity write failure");
            bindings = List.copyOf(next);
        }
        @Override public void saveConfigurations() { }
        @Override public void tunerStatusUpdated(DiscoveredTuner tuner, TunerStatus before, TunerStatus after) { }
        @Override public boolean isDisabled(DiscoveredTuner tuner) { return false; }
        @Override public void prepareTunerConfiguration(DiscoveredTuner tuner)
        {
            tuner.setTunerConfiguration(configuration(tuner.getId()));
        }
        @Override public TunerConfiguration getTunerConfiguration(TunerType type, String id) { return configuration(id); }
        TunerConfiguration configuration(String id)
        {
            return configurations.computeIfAbsent(id, key -> {
                AirspyTunerConfiguration configuration = new AirspyTunerConfiguration(key);
                configuration.setFrequency(DEFAULT_FREQUENCY);
                return configuration;
            });
        }
    }

    private static final class Fixture extends TunerManager implements AutoCloseable
    {
        final MemorySettings settings;
        Fixture() { this(new MemorySettings()); }
        Fixture(MemorySettings settings) { super(null, settings);this.settings = settings; }
        @Override boolean startAndConfigureTuner(DiscoveredTuner tuner)
        {
            ((DiscoveredHardwareTuner)tuner).enableManagedRecovery();
            return super.startAndConfigureTuner(tuner);
        }
        @Override public void close() { stop(); }
    }

    private static final class UsbRadio extends DiscoveredUSBTuner
    {
        final AtomicInteger created = new AtomicInteger(), closed = new AtomicInteger();
        ITunerErrorListener runtimeListener;
        UsbRadio(TunerClass family, int port, int address, String serial, boolean complete)
        {
            super(family, 1, Integer.toString(port));
            setDeviceAddress(address);
            observeIdentity(serial, complete);
        }
        @Override protected Tuner createTuner()
        {
            created.incrementAndGet();
            runtimeListener = createRuntimeListener();
            return runtime(this, hardwareSerial(), runtimeListener, closed);
        }
    }

    private static final class RspRadio extends DiscoveredRspTuner<IControlRsp>
    {
        final AtomicInteger created = new AtomicInteger(), closed = new AtomicInteger();
        final int logical;
        ITunerErrorListener runtimeListener;
        RspRadio(String serial) { this(serial, 0); }
        RspRadio(String serial, int logical)
        {
            super(new DeviceInfo(logical == 0 ? DeviceType.RSP1B : DeviceType.RSPduo, serial));
            this.logical = logical;
            if(logical != 0) getDeviceInfo().setDeviceSelectionMode(logical == 1 ?
                DeviceSelectionMode.MASTER_TUNER_1 : DeviceSelectionMode.SLAVE_TUNER_2);
        }
        @Override public String getId()
        {
            return logical == 0 ? super.getId() : persistentIdentity("RSPduo Tuner " + logical + " SER#" +
                getDeviceInfo().getSerialNumber());
        }
        @Override protected Tuner createTuner()
        {
            created.incrementAndGet();
            runtimeListener = createRuntimeListener();
            return runtime(this, getDeviceInfo().getSerialNumber(), runtimeListener, closed);
        }
    }

    private static Tuner runtime(DiscoveredHardwareTuner owner, String serial, ITunerErrorListener listener,
                                  AtomicInteger closed)
    {
        TestTunerController controller = new TestTunerController()
        {
            @Override public void stop() { closed.incrementAndGet(); }
            @Override public void apply(TunerConfiguration configuration) throws io.github.dsheirer.source.SourceException
            {
                setFrequency(configuration.getFrequency());
                setFrequencyCorrection(configuration.getFrequencyCorrection());
            }
        };
        return new Tuner(controller, listener)
        {
            @Override public int getMaximumUSBBitsPerSecond() { return 0; }
            @Override public String getUniqueID() { return serial; }
            @Override public TunerClass getTunerClass() { return owner.getTunerClass(); }
            @Override public String getPreferredName() { return "Test radio"; }
            @Override public double getSampleSize() { return 16; }
        };
    }
}
