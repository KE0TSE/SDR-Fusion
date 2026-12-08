package io.github.dsheirer.source.tuner.sdrplay.api;

import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.api.device.IDeviceStruct;
import io.github.dsheirer.source.tuner.sdrplay.api.device.RspDuoMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.TunerSelect;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SDRplayDeviceInventoryTest
{
    @Test
    void repeatedInventoryCopiesValuesAndReleasesNativeDescriptors() throws Exception
    {
        for(int scan = 0; scan < 100; scan++)
        {
            AtomicReference<MemorySegment> descriptor = new AtomicReference<>();
            List<DeviceInfo> inventory = SDRplay.snapshotDeviceInfos(arena ->
            {
                MemorySegment serial = arena.allocateFrom("test-rsp1b");
                descriptor.set(serial);
                return List.of(new InventoryDevice(serial));
            });

            assertFalse(descriptor.get().scope().isAlive(), "Each scan releases its native inventory buffer");
            assertEquals(DeviceType.RSP1B, inventory.getFirst().getDeviceType());
            assertEquals("test-rsp1b", inventory.getFirst().getSerialNumber(),
                "The copied identity remains usable after the native inventory is released");
        }
    }

    @Test
    void failedInventoryAlsoReleasesItsNativeBuffers()
    {
        AtomicReference<MemorySegment> descriptor = new AtomicReference<>();
        SDRPlayException failure = new SDRPlayException("Enumeration failed");
        assertSame(failure, assertThrows(SDRPlayException.class, () -> SDRplay.snapshotDeviceInfos(arena ->
        {
            descriptor.set(arena.allocate(16));
            throw failure;
        })));
        assertFalse(descriptor.get().scope().isAlive());
    }

    private record InventoryDevice(MemorySegment serial) implements IDeviceStruct
    {
        @Override public MemorySegment getDeviceMemorySegment() { return serial; }
        @Override public String getSerialNumber() { return serial.getString(0); }
        @Override public DeviceType getDeviceType() { return DeviceType.RSP1B; }
        @Override public TunerSelect getTunerSelect() { return TunerSelect.TUNER_1; }
        @Override public RspDuoMode getRspDuoMode() { throw new UnsupportedOperationException(); }
        @Override public void setRspDuoMode(RspDuoMode mode) { throw new UnsupportedOperationException(); }
        @Override public boolean isValid() { return true; }
        @Override public double getRspDuoSampleFrequency() { throw new UnsupportedOperationException(); }
        @Override public void setRspDuoSampleFrequency(double frequency) { throw new UnsupportedOperationException(); }
        @Override public MemorySegment getDeviceHandle() { throw new UnsupportedOperationException(); }
    }
}
