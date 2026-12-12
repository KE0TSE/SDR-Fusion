package io.github.dsheirer.module.decode.nxdn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.dsheirer.dsp.symbol.Dibit;
import io.github.dsheirer.message.IMessage;
import io.github.dsheirer.module.decode.nxdn.layer1.sync.NXDNSyncDetector;
import io.github.dsheirer.module.decode.nxdn.layer3.type.TransmissionMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NXDNMessageFramerTimingTest
{
    @Test
    void usesTheConfiguredSymbolRateAndReanchorsAtEachBuffer()
    {
        for(TransmissionMode mode: TransmissionMode.values())
        {
            List<IMessage> messages = new ArrayList<>();
            var framer = new NXDNMessageFramer(messages::add, mode);
            int frameMillis = mode == TransmissionMode.M9600 ? 40 : 80;
            framer.setTimestamp(1000);
            feedFrame(framer);
            assertEquals(1000 + frameMillis, messages.getLast().getTimestamp(), mode.toString());
            feedFrame(framer);
            assertEquals(1000 + 2 * frameMillis, messages.getLast().getTimestamp(), mode.toString());
            framer.setTimestamp(5000);
            feedFrame(framer);
            assertEquals(5000 + frameMillis, messages.getLast().getTimestamp(), mode.toString());
        }
    }

    private static void feedFrame(NXDNMessageFramer framer)
    {
        for(Dibit dibit: NXDNSyncDetector.DIBITS) framer.process(dibit);
        framer.syncDetected();
        for(int i = NXDNSyncDetector.DIBITS.length; i < NXDNMessageFramer.FRAME_LENGTH; i++)
        {
            framer.process(Dibit.D00_PLUS_1);
        }
    }
}
