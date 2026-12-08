package io.github.dsheirer.source.tuner.sdrplay.api;

import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceFactory;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.api.device.IDeviceStruct;
import io.github.dsheirer.source.tuner.sdrplay.api.device.RspDuoMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.TunerSelect;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SDRplayDeviceSelectionTest
{
    @Test
    void selectionRequiresOneCurrentPhysicalTypeAndSerialMatch() throws Exception
    {
        IDeviceStruct wanted = new Descriptor(DeviceType.RSP1B, "wanted");
        IDeviceStruct otherModel = new Descriptor(DeviceType.RSPdx, "wanted");
        IDeviceStruct otherSerial = new Descriptor(DeviceType.RSP1B, "other");
        DeviceInfo request = new DeviceInfo(DeviceType.RSP1B, "wanted");
        assertSame(wanted, DeviceFactory.requireUniqueDeviceStruct(request, List.of(otherModel, wanted, otherSerial)));
        assertThrows(SDRPlayException.class,
            () -> DeviceFactory.requireUniqueDeviceStruct(request, List.of(otherModel, otherSerial)));
    }

    @Test
    void duplicatePhysicalIdentitiesNeverChooseTheFirstDescriptor()
    {
        DeviceInfo request = new DeviceInfo(DeviceType.RSP1B, "duplicate");
        IDeviceStruct first = new Descriptor(DeviceType.RSP1B, "duplicate");
        IDeviceStruct second = new Descriptor(DeviceType.RSP1B, "duplicate");
        for(List<IDeviceStruct> devices: List.of(List.of(first, second), List.of(second, first)))
        {
            SDRPlayException failure = assertThrows(SDRPlayException.class,
                () -> DeviceFactory.requireUniqueDeviceStruct(request, devices));
            assertTrue(failure.getMessage().contains("same serial number"));
        }
    }

    @Test
    void missingSerialCannotMatchEvenOnePhysicalDescriptor()
    {
        for(String serial: List.of("", "   "))
        {
            DeviceInfo request = new DeviceInfo(DeviceType.RSP1B, serial);
            IDeviceStruct device = new Descriptor(DeviceType.RSP1B, serial);
            assertFalse(request.hasSerialNumber());
            assertFalse(request.matches(device));
            SDRPlayException failure = assertThrows(SDRPlayException.class,
                () -> DeviceFactory.requireUniqueDeviceStruct(request, List.of(device)));
            assertTrue(failure.getMessage().contains("serial number is missing"));
        }
    }

    @Test
    void duoLogicalModesResolveTheSameUniquePhysicalRadio() throws Exception
    {
        DeviceInfo master = new DeviceInfo(DeviceType.RSPduo, "duo");
        master.setDeviceSelectionMode(DeviceSelectionMode.MASTER_TUNER_1);
        DeviceInfo slave = master.copy();
        slave.setDeviceSelectionMode(DeviceSelectionMode.SLAVE_TUNER_2);
        IDeviceStruct physical = new Descriptor(DeviceType.RSPduo, "duo");
        assertSame(physical, DeviceFactory.requireUniqueDeviceStruct(master, List.of(physical)));
        assertSame(physical, DeviceFactory.requireUniqueDeviceStruct(slave, List.of(physical)));
        assertEquals(DeviceSelectionMode.MASTER_TUNER_1, master.getDeviceSelectionMode());
        assertEquals(DeviceSelectionMode.SLAVE_TUNER_2, slave.getDeviceSelectionMode());
        assertThrows(SDRPlayException.class, () -> DeviceFactory.requireUniqueDeviceStruct(slave,
            List.of(physical, new Descriptor(DeviceType.RSPduo, "duo"))));
    }

    @Test
    void copiedInventoryRetainsEveryDuplicateAndMissingSerialForIdentityValidation()
    {
        List<DeviceInfo> inventory = DeviceFactory.parseDeviceInfos(List.of(
            new Descriptor(DeviceType.RSP1B, "duplicate"),
            new Descriptor(DeviceType.RSP1B, "duplicate"),
            new Descriptor(DeviceType.RSP1B, "")));
        assertEquals(3, inventory.size());
        assertNotSame(inventory.get(0), inventory.get(1));
        assertEquals(inventory.get(0), inventory.get(1));
        assertFalse(inventory.get(2).hasSerialNumber());
    }

    @Test
    void apiRechecksTheFreshSelectionInventoryAfterEarlierUniqueDiscovery() throws Exception
    {
        try(Arena arena = Arena.ofShared())
        {
            InventoryApi api = new InventoryApi(arena);
            api.devices = List.of(new Descriptor(DeviceType.RSP1B, "radio"));
            DeviceInfo earlierDiscovery = api.getDeviceInfos().getFirst();
            assertEquals("radio", api.getDevice(earlierDiscovery).getSerialNumber());
            api.devices = List.of(new Descriptor(DeviceType.RSP1B, "radio"),
                new Descriptor(DeviceType.RSP1B, "radio"));
            assertThrows(SDRPlayException.class, () -> api.getDevice(earlierDiscovery));
            assertThrows(SDRPlayException.class, () -> api.getDevice("radio"));
            assertThrows(SDRPlayException.class, () -> api.getDevice(""));
        }
    }

    private static final class InventoryApi extends SDRplay
    {
        private List<IDeviceStruct> devices = List.of();
        private InventoryApi(Arena arena) { super(arena); }
        @Override public boolean isAvailable() { return true; }
        @Override public List<IDeviceStruct> getDeviceStructures() { return devices; }
        @Override public List<DeviceInfo> getDeviceInfos() { return DeviceFactory.parseDeviceInfos(devices); }
    }

    /** No native handle or enumeration position is used to guess which duplicate physical radio was intended. */
    private record Descriptor(DeviceType type, String serial) implements IDeviceStruct
    {
        @Override public DeviceType getDeviceType() { return type; }
        @Override public String getSerialNumber() { return serial; }
        @Override public MemorySegment getDeviceMemorySegment() { throw new UnsupportedOperationException(); }
        @Override public MemorySegment getDeviceHandle() { throw new UnsupportedOperationException(); }
        @Override public TunerSelect getTunerSelect() { throw new UnsupportedOperationException(); }
        @Override public RspDuoMode getRspDuoMode() { throw new UnsupportedOperationException(); }
        @Override public void setRspDuoMode(RspDuoMode mode) { throw new UnsupportedOperationException(); }
        @Override public boolean isValid() { throw new UnsupportedOperationException(); }
        @Override public double getRspDuoSampleFrequency() { throw new UnsupportedOperationException(); }
        @Override public void setRspDuoSampleFrequency(double frequency) { throw new UnsupportedOperationException(); }
    }
}
