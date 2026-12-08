package io.github.dsheirer.source.tuner;

import io.github.dsheirer.preference.source.RspDuoSelectionMode;
import io.github.dsheirer.source.tuner.sdrplay.DiscoveredRspTuner;
import io.github.dsheirer.source.tuner.sdrplay.api.DeviceSelectionMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceStruct_v3_07;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceStruct_v3_08;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.api.device.IDeviceStruct;
import io.github.dsheirer.source.tuner.sdrplay.api.device.RspDuoMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.TunerSelect;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TunerFactoryRspAvailabilityTest
{
    @Test
    void bothNativeLayoutsPreserveCombinedAvailabilityAfterTheirInventoryArenaCloses()
    {
        int modes = RspDuoMode.SINGLE_TUNER.getValue() | RspDuoMode.DUAL_TUNER.getValue() |
            RspDuoMode.MASTER.getValue();
        for(boolean legacy: new boolean[]{true, false})
        {
            DeviceInfo info = snapshot(legacy, modes, TunerSelect.TUNER_2);
            info.setDeviceSelectionMode(DeviceSelectionMode.MASTER_TUNER_1);
            DeviceInfo copy = info.copy();

            assertEquals(modes, info.getAvailableRspDuoModeMask());
            assertEquals(TunerSelect.TUNER_2, info.getAvailableTuners());
            assertEquals(modes, copy.getAvailableRspDuoModeMask());
            assertEquals(TunerSelect.TUNER_2, copy.getAvailableTuners());
            assertEquals(DeviceSelectionMode.MASTER_TUNER_1, copy.getDeviceSelectionMode());
        }
    }

    @Test
    void masterAvailabilityProjectsBothRolesBeforeSlaveBecomesAvailable()
    {
        DeviceInfo info = snapshot(false, RspDuoMode.MASTER.getValue(), TunerSelect.TUNER_1);
        List<DiscoveredRspTuner> tuners = TunerFactory.getRspTuners(info, RspDuoSelectionMode.DUAL);

        assertEquals(List.of(DeviceSelectionMode.MASTER_TUNER_1, DeviceSelectionMode.SLAVE_TUNER_2), modes(tuners));
        assertNotSame(tuners.get(0).getDeviceInfo(), tuners.get(1).getDeviceInfo());
        assertEquals(RspDuoMode.MASTER.getValue(), tuners.get(1).getDeviceInfo().getAvailableRspDuoModeMask());
    }

    @Test
    void slaveOnlyAvailabilityDoesNotInventAnotherMaster()
    {
        DeviceInfo info = snapshot(false, RspDuoMode.SLAVE.getValue(), TunerSelect.TUNER_2);
        assertEquals(List.of(DeviceSelectionMode.SLAVE_TUNER_2),
            modes(TunerFactory.getRspTuners(info, RspDuoSelectionMode.DUAL)));
        assertTrue(TunerFactory.getRspTuners(info, RspDuoSelectionMode.SINGLE_1).isEmpty());
        assertTrue(TunerFactory.getRspTuners(info, RspDuoSelectionMode.SINGLE_2).isEmpty());
    }

    @Test
    void singleSelectionRequiresTheRequestedTunerAndSingleMode()
    {
        for(TunerSelect available: TunerSelect.values())
        {
            DeviceInfo info = snapshot(false, RspDuoMode.SINGLE_TUNER.getValue(), available);
            assertEquals((available.getValue() & TunerSelect.TUNER_1.getValue()) != 0,
                !TunerFactory.getRspTuners(info, RspDuoSelectionMode.SINGLE_1).isEmpty());
            assertEquals((available.getValue() & TunerSelect.TUNER_2.getValue()) != 0,
                !TunerFactory.getRspTuners(info, RspDuoSelectionMode.SINGLE_2).isEmpty());
        }
        DeviceInfo noSingle = snapshot(false, RspDuoMode.MASTER.getValue(), TunerSelect.TUNER_BOTH);
        assertTrue(TunerFactory.getRspTuners(noSingle, RspDuoSelectionMode.SINGLE_1).isEmpty());
        assertTrue(TunerFactory.getRspTuners(noSingle, RspDuoSelectionMode.SINGLE_2).isEmpty());
    }

    @Test
    void dualSelectionRequiresMasterOrSlaveAvailability()
    {
        for(int mask: new int[]{0, RspDuoMode.SINGLE_TUNER.getValue(), RspDuoMode.DUAL_TUNER.getValue()})
        {
            assertTrue(TunerFactory.getRspTuners(snapshot(false, mask, TunerSelect.TUNER_BOTH),
                RspDuoSelectionMode.DUAL).isEmpty());
        }
    }

    @Test
    void explicitlyConstructedDeviceInfoRetainsExistingUnrestrictedSelectionBehavior()
    {
        for(RspDuoSelectionMode mode: RspDuoSelectionMode.values())
        {
            List<DiscoveredRspTuner> tuners = TunerFactory.getRspTuners(new DeviceInfo(DeviceType.RSPduo, "duo"), mode);
            assertEquals(mode == RspDuoSelectionMode.DUAL ? 2 : 1, tuners.size());
        }
        assertEquals(1, TunerFactory.getRspTuners(new DeviceInfo(DeviceType.RSP1B, "rsp1b"),
            RspDuoSelectionMode.DUAL).size());
    }

    private static List<DeviceSelectionMode> modes(List<DiscoveredRspTuner> tuners)
    {
        return tuners.stream().map(tuner -> tuner.getDeviceInfo().getDeviceSelectionMode()).toList();
    }

    /** Only native memory layout is exercised; no SDK library, device selection, or hardware is needed. */
    private static DeviceInfo snapshot(boolean legacy, int availableModes, TunerSelect tuners)
    {
        try(Arena arena = Arena.ofConfined())
        {
            MemorySegment memory;
            IDeviceStruct descriptor;
            if(legacy)
            {
                memory = io.github.dsheirer.source.tuner.sdrplay.api.v3_07.sdrplay_api_DeviceT.allocate(arena);
                io.github.dsheirer.source.tuner.sdrplay.api.v3_07.sdrplay_api_DeviceT.SerNo(memory).setString(0, "duo");
                io.github.dsheirer.source.tuner.sdrplay.api.v3_07.sdrplay_api_DeviceT.hwVer(memory,
                    (byte)DeviceType.RSPduo.getValue());
                io.github.dsheirer.source.tuner.sdrplay.api.v3_07.sdrplay_api_DeviceT.rspDuoMode(memory, availableModes);
                io.github.dsheirer.source.tuner.sdrplay.api.v3_07.sdrplay_api_DeviceT.tuner(memory, tuners.getValue());
                descriptor = new DeviceStruct_v3_07(memory);
            }
            else
            {
                memory = io.github.dsheirer.source.tuner.sdrplay.api.v3_08.sdrplay_api_DeviceT.allocate(arena);
                io.github.dsheirer.source.tuner.sdrplay.api.v3_08.sdrplay_api_DeviceT.SerNo(memory).setString(0, "duo");
                io.github.dsheirer.source.tuner.sdrplay.api.v3_08.sdrplay_api_DeviceT.hwVer(memory,
                    (byte)DeviceType.RSPduo.getValue());
                io.github.dsheirer.source.tuner.sdrplay.api.v3_08.sdrplay_api_DeviceT.rspDuoMode(memory, availableModes);
                io.github.dsheirer.source.tuner.sdrplay.api.v3_08.sdrplay_api_DeviceT.tuner(memory, tuners.getValue());
                descriptor = new DeviceStruct_v3_08(memory);
            }
            assertEquals(availableModes, descriptor.getRspDuoModeMask());
            return new DeviceInfo(descriptor);
        }
    }
}
