package io.github.dsheirer.source.tuner;

import io.github.dsheirer.source.tuner.sdrplay.ControlRsp;
import io.github.dsheirer.source.tuner.sdrplay.api.SDRPlayException;
import io.github.dsheirer.source.tuner.sdrplay.api.SDRplay;
import io.github.dsheirer.source.tuner.sdrplay.api.Status;
import io.github.dsheirer.source.tuner.sdrplay.api.device.Device;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.api.parameter.composite.CompositeParameters;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TunerFactoryRspOwnershipTest
{
    @Test
    void repeatedFactoryFailuresReleaseTheirLocalArenasWithoutClosingTheSharedApi()
    {
        try(Arena peerArena = Arena.ofShared())
        {
            FakeApi peer = new FakeApi(peerArena);
            peer.claimed();
            for(int retry = 0; retry < 100; retry++)
            {
                for(boolean duo: new boolean[]{false, true})
                {
                    FakeApi api = new FakeApi(Arena.ofShared());
                    DeviceInfo info = new DeviceInfo(duo ? DeviceType.RSPduo : DeviceType.RSP1B, "missing-test-radio");
                    assertThrows(SDRPlayException.class, () ->
                    {
                        if(duo) TunerFactory.getRspDuoTuner(info, null, null, api);
                        else TunerFactory.getRspTuner(info, null, api);
                    });
                    assertFalse(api.buffer.scope().isAlive(), "Each failed factory attempt releases its arena");
                    assertEquals(0, api.globalCloseCalls);
                    assertTrue(peer.buffer.scope().isAlive(), "A healthy peer/root keeps its resources");
                }
            }
            assertEquals(0, peer.globalCloseCalls);
        }
    }

    @Test
    void repeatedBusySelectionFailuresReleaseTheUnusedArenaOnStop() throws Exception
    {
        try(Arena peerArena = Arena.ofShared())
        {
            FakeApi peer = new FakeApi(peerArena);
            peer.claimed();
            for(int retry = 0; retry < 100; retry++)
            {
                FakeApi api = new FakeApi(Arena.ofShared());
                TestControl control = new TestControl(new UnselectedDevice(api));
                assertThrows(SDRPlayException.class, control::start);
                assertDoesNotThrow(control::stop);
                assertFalse(control.hasDevice());
                assertFalse(api.buffer.scope().isAlive());
                assertEquals(0, api.deviceReleaseCalls, "Failed selection never acquired a native handle to release");
                assertEquals(0, api.globalCloseCalls);
                assertTrue(peer.buffer.scope().isAlive());
            }
            assertEquals(0, peer.globalCloseCalls);
        }
    }

    @Test
    void successfulSelectionPermanentlyRefusesUnusedScopeCleanupEvenAfterRelease() throws Exception
    {
        try(Arena arena = Arena.ofShared())
        {
            FakeApi api = new FakeApi(arena);
            api.claimed();
            assertFalse(api.releaseUnusedResources());
            api.release(api.buffer);
            assertFalse(api.releaseUnusedResources(), "Released callbacks/handles need separate quiescence proof");
            assertTrue(api.buffer.scope().isAlive());
            assertEquals(0, api.globalCloseCalls);
        }
    }

    private static final class FakeApi extends SDRplay
    {
        private final MemorySegment buffer;
        private int globalCloseCalls;
        private int deviceReleaseCalls;

        private FakeApi(Arena arena)
        {
            super(arena);
            buffer = arena.allocate(64);
        }

        private void claimed() { nativeDeviceSelected(); }
        @Override public boolean isAvailable() { return true; }
        @Override public Device getDevice(DeviceInfo info) throws SDRPlayException
        {
            throw new SDRPlayException("Device disappeared during enumeration");
        }
        @Override public void select(MemorySegment descriptor) throws SDRPlayException
        {
            throw new SDRPlayException("Device is in use", Status.FAIL);
        }
        @Override public void release(MemorySegment descriptor) { deviceReleaseCalls++; }
        @Override public Status close()
        {
            globalCloseCalls++;
            throw new AssertionError("Unused local resources must not close the process-wide SDRplay API");
        }
    }

    private static final class UnselectedDevice extends Device<CompositeParameters<?,?>,
        io.github.dsheirer.source.tuner.sdrplay.api.device.RspTuner<?,?>>
    {
        private final MemorySegment descriptor;
        private UnselectedDevice(FakeApi api) { super(api, null); descriptor = api.buffer; }
        @Override protected MemorySegment getDeviceMemorySegment() { return descriptor; }
        @Override protected CompositeParameters<?,?> castCompositeParameters(CompositeParameters<?,?> value)
        {
            return value;
        }
        @Override public io.github.dsheirer.source.tuner.sdrplay.api.device.RspTuner<?,?> getTuner()
        {
            throw new AssertionError("A failed selection must not reach native tuner parameters");
        }
    }

    private static final class TestControl extends ControlRsp<UnselectedDevice>
    {
        private TestControl(UnselectedDevice device) { super(device); }
        @Override public int getMaximumLNASetting() { return 3; }
    }
}
