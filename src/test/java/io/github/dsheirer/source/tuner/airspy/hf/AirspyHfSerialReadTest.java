package io.github.dsheirer.source.tuner.airspy.hf;

import io.github.dsheirer.source.tuner.usb.UsbTunerSerialProbe;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirspyHfSerialReadTest
{
    @Test
    void shortNativeResponseNeverPublishesPaddedPartialSerial()
    {
        for(int transferred: new int[]{0, 4, 19})
        {
            TestController controller = new TestController(20, 1, 0x12);
            try
            {
                controller.loadBoardIdAndSerialNumber();
                assertNotNull(UsbTunerSerialProbe.cachedSerial(controller));
                controller.transferred = transferred;
                controller.loadBoardIdAndSerialNumber();
                assertEquals("UNKNOWN", controller.getSerialNumber());
                assertNull(UsbTunerSerialProbe.cachedSerial(controller), "A failed refresh must not publish stale identity");
            }
            finally { controller.stop(); }
        }
    }

    @Test
    void legacyRuntimeIdsStayUnchangedWhileDiscoveryDistinguishesSerialWordBoundaries()
    {
        TestController first = new TestController(20, 0x1A, 0xBC);
        TestController second = new TestController(20, 0x1AB, 0xC);
        AirspyHfTuner firstTuner = new AirspyHfTuner(first, null);
        AirspyHfTuner secondTuner = new AirspyHfTuner(second, null);
        try
        {
            first.loadBoardIdAndSerialNumber();
            second.loadBoardIdAndSerialNumber();
            assertEquals("1ABC34", firstTuner.getUniqueID(), "Saved runtime IDs retain unpadded uppercase words");
            assertEquals(firstTuner.getUniqueID(), secondTuner.getUniqueID(), "Historical spelling can collide");
            assertEquals("0000001A000000BC0000000300000004", UsbTunerSerialProbe.cachedSerial(first));
            assertEquals("000001AB0000000C0000000300000004", UsbTunerSerialProbe.cachedSerial(second));
            assertNotEquals(UsbTunerSerialProbe.cachedSerial(first), UsbTunerSerialProbe.cachedSerial(second));
        }
        finally
        {
            firstTuner.getChannelSourceManager().dispose();
            secondTuner.getChannelSourceManager().dispose();
            first.stop();
            second.stop();
        }
    }

    private static final class TestController extends AirspyHfTunerController
    {
        private int transferred;
        private final int firstWord, secondWord;
        private TestController(int transferred, int firstWord, int secondWord)
        {
            super(0, "serial-read-test", null);
            this.transferred = transferred;
            this.firstWord = firstWord;
            this.secondWord = secondWord;
        }
        @Override int readControl(Request request, int count, ByteBuffer buffer)
        {
            assertEquals(Request.GET_SERIAL_NUMBER_BOARD_ID, request);
            buffer.order(ByteOrder.LITTLE_ENDIAN).putInt(4, firstWord).putInt(8, secondWord).putInt(12, 3).putInt(16, 4);
            return transferred;
        }
    }
}
