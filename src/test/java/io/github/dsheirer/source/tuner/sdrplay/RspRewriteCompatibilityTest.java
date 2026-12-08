/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.sdrplay;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dsheirer.source.tuner.TunerFactory;
import io.github.dsheirer.source.tuner.configuration.TunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.sdrplay.RspModel;
import io.github.dsheirer.sdrplay.DeviceEvent;
import io.github.dsheirer.sdrplay.Tuner;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RspRewriteCompatibilityTest
{
    @Test
    void serialSelectionRejectsMissingDuplicateWrongModelAndInvalidEntries() throws Exception
    {
        DeviceInfo wanted = new DeviceInfo(DeviceType.RSP1B, "radio");
        var radio = nativeInfo("radio", RspModel.RSP1B, true);
        assertEquals(DeviceType.RSP1B, wanted.current(List.of(radio)).getDeviceType());
        assertThrows(RspException.class, () -> wanted.current(List.of()));
        assertThrows(RspException.class, () -> wanted.current(List.of(radio, radio)));
        assertThrows(RspException.class, () -> wanted.current(List.of(radio, nativeInfo("radio", RspModel.RSP2, true))));
        assertThrows(RspException.class, () -> wanted.current(List.of(nativeInfo("radio", RspModel.RSP1A, true))));
        assertThrows(RspException.class, () -> wanted.current(List.of(nativeInfo("radio", RspModel.RSP1B, false))));
        for(String serial: List.of("", " ", "UNKNOWN", "000000", "00000000-00000000", "a\u0001b"))
            assertThrows(RspException.class, () -> new DeviceInfo(DeviceType.RSP1B, serial)
                .current(List.of(nativeInfo(serial, RspModel.RSP1B, true))));
    }

    @Test
    void allModelsRetainSavedIdsAndConfigurationJson() throws Exception
    {
        ObjectMapper mapper = new ObjectMapper();
        for(DeviceType model: DeviceType.values())
        {
            if(model == DeviceType.UNKNOWN) continue;
            for(var tuner: TunerFactory.getRspTuners(new DeviceInfo(model, "radio"),
                io.github.dsheirer.preference.source.RspDuoSelectionMode.DUAL))
            {
                String expected = model == DeviceType.RSPduo ?
                    "RSPduo Tuner " + (tuner.getDeviceInfo().getDeviceSelectionMode().isMasterMode() ? 1 : 2) + " SER#radio" :
                    model.name() + " SER#radio";
                assertEquals(expected, tuner.getId());
                var runtime = (RspTuner)TunerFactory.getRspTuner(tuner.getDeviceInfo(), null);
                try
                {
                    var config = TunerFactory.getTunerConfiguration(runtime.getTunerController().getTunerType(), expected);
                    // Use every persisted model's actual polymorphic deserializer and compare the complete settings.
                    var json = mapper.valueToTree(config);
                    var restored = mapper.treeToValue(json, TunerConfiguration.class);
                    assertEquals(json, mapper.valueToTree(restored));
                    assertEquals(expected, restored.getUniqueID());
                }
                finally { runtime.getChannelSourceManager().dispose(); }
            }
        }
    }

    @Test
    void oldAgcNamesRemainReadable() throws Exception
    {
        ObjectMapper mapper = new ObjectMapper();
        for(String name: List.of("AGC_100_HZ", "AGC_50_HZ", "AGC_5_HZ", "ENABLE"))
            assertEquals(RspAgcMode.ENABLE, mapper.readValue('"' + name + '"', RspAgcMode.class));
        assertEquals(RspAgcMode.DISABLE, mapper.readValue("\"DISABLE\"", RspAgcMode.class));
    }

    @Test
    void callbackInvalidationNeverWaitsForStreamingLockOrRunsCleanup() throws Exception
    {
        class Control extends io.github.dsheirer.source.tuner.sdrplay.rsp1.ControlRsp1
        {
            Control() { super(new DeviceInfo(DeviceType.RSP1, "radio")); }
            ReentrantLock lock() { return mStreamingLock; }
            void streaming() { mStreaming = true; }
            boolean isStreaming() { return mStreaming; }
            @Override public void stop() { fail("Native callback must not clean up hardware"); }
        }
        Control control = new Control();
        var controller = new io.github.dsheirer.source.tuner.sdrplay.rsp1.Rsp1TunerController(control, null);
        var callbacks = Executors.newSingleThreadExecutor();
        control.lock().lock();
        try
        {
            for(DeviceEvent event: List.of(new DeviceEvent.DeviceFailure(Tuner.A), new DeviceEvent.DeviceRemoved(Tuner.A)))
            {
                control.streaming();
                callbacks.submit(() -> controller.onEvent(event)).get(1, TimeUnit.SECONDS);
                assertFalse(control.hasDevice());
                assertFalse(control.isStreaming());
            }
        }
        finally
        {
            control.lock().unlock();
            callbacks.shutdownNow();
            assertTrue(callbacks.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    private static io.github.dsheirer.sdrplay.DeviceInfo nativeInfo(String serial, RspModel model, boolean valid)
    {
        return new io.github.dsheirer.sdrplay.DeviceInfo(serial, model, model.code(), Set.of(Tuner.A), Set.of(), 0, valid);
    }
}
