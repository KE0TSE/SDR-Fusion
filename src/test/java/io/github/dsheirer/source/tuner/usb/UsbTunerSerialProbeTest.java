package io.github.dsheirer.source.tuner.usb;

import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.airspy.AirspyDeviceInformation;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerController;
import io.github.dsheirer.source.tuner.airspy.hf.AirspyHfTunerController;
import io.github.dsheirer.source.tuner.rtl.RTL2832TunerController;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.usb4java.Device;
import org.usb4java.DeviceHandle;
import org.usb4java.LibUsb;

import static org.junit.jupiter.api.Assertions.*;

class UsbTunerSerialProbeTest
{
    @Test
    void airspyReadsTheVendorSerialWithoutReceiverCommandsAndClosesItsClaim()
    {
        FakeUsb usb = new FakeUsb();
        ByteBuffer.wrap(usb.airspy).order(ByteOrder.LITTLE_ENDIAN).putInt(16, 0x12345678).putInt(20, 0x9ABCDEF0);
        var result = probe(TunerClass.AIRSPY, usb);
        assertTrue(result.complete());
        assertEquals("12345678-9ABCDEF0", result.serial());
        assertEquals(List.of("open", "claim", "release", "close"), usb.lifecycle);
        assertEquals(1, usb.transfers.size());
        assertTransfer(usb.transfers.getFirst(), 0xC0, 11, 0, 0, 24);
    }

    @Test
    void hfSerialWordsKeepLeadingZerosSoDifferentHardwareIdentitiesCannotCollapse()
    {
        FakeUsb usb = new FakeUsb();
        ByteBuffer.wrap(usb.hf).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4, 1).putInt(8, 0x12).putInt(12, 3).putInt(16, 4);
        var result = probe(TunerClass.AIRSPY_HF, usb);
        assertTrue(result.complete());
        assertEquals("00000001000000120000000300000004", result.serial());
        assertTransfer(usb.transfers.getFirst(), 0xC0, 7, 0, 0, 20);
        ByteBuffer.wrap(usb.hf).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 0x11).putInt(8, 2);
        assertNotEquals(result.serial(), probe(TunerClass.AIRSPY_HF, usb).serial());
        assertNull(AirspyHfTunerController.decodeSerialNumber(new byte[19]));
    }

    @Test
    void rtlUsesActualUsbSerialStringAndNeverRequiresEepromOrClaimsReceiverInterface()
    {
        FakeUsb usb = new FakeUsb();
        usb.serialIndex = 9;
        usb.serial = "radio-0042";
        var result = probe(TunerClass.RTL2832, usb);
        assertTrue(result.complete());
        assertEquals("radio-0042", result.serial(), "The descriptor index is only an address for reading the string");
        assertEquals(List.of("open", "descriptor", "close"), usb.lifecycle);
        assertEquals(2, usb.transfers.size());
        assertTransfer(usb.transfers.getFirst(), 0x80, 6, 0x300, 0, 255);
        assertTransfer(usb.transfers.getLast(), 0x80, 6, 0x309, 0x409, 255);
    }

    @Test
    void rtlPreservesTheCompleteMaximumLengthUnicodeSerial()
    {
        FakeUsb usb = new FakeUsb();
        usb.serial = "x".repeat(124) + "ΔZ";
        var result = probe(TunerClass.RTL2832, usb);
        assertTrue(result.complete());
        assertEquals(126, result.serial().length());
        assertEquals(usb.serial, result.serial());
    }

    @Test
    void rtlWithoutSerialAndDefaultSerialRemainCompleteObservations()
    {
        FakeUsb missing = new FakeUsb();
        missing.serialIndex = 0;
        assertEquals(new UsbTunerSerialProbe.Result(null, true), probe(TunerClass.RTL2832, missing));
        assertTrue(missing.transfers.isEmpty());
        FakeUsb defaults = new FakeUsb();
        defaults.serial = "0";
        assertEquals(new UsbTunerSerialProbe.Result("0", true), probe(TunerClass.RTL2832, defaults),
            "Default/missing serial policy belongs to the common identity resolver");
    }

    @Test
    void rtlDescriptorAndStringFailuresAreIncompleteInsteadOfInventingMissingSerial()
    {
        FakeUsb descriptor = new FakeUsb();
        descriptor.serialIndex = LibUsb.ERROR_IO;
        assertFalse(probe(TunerClass.RTL2832, descriptor).complete());
        assertTrue(descriptor.transfers.isEmpty());
        for(int failedRead: new int[]{0, 1})
        {
            FakeUsb usb = new FakeUsb();
            usb.failTransfer = failedRead;
            assertFalse(probe(TunerClass.RTL2832, usb).complete());
            assertEquals(List.of("open", "descriptor", "close"), usb.lifecycle);
        }
    }

    @Test
    void truncatedOrMalformedUsbStringCannotBecomeAnIdentity()
    {
        FakeUsb truncated = new FakeUsb();
        truncated.shortString = true;
        assertFalse(probe(TunerClass.RTL2832, truncated).complete());
        FakeUsb malformed = new FakeUsb();
        malformed.rawSerial = new byte[]{4, 3, 0, (byte)0xD8};
        assertFalse(probe(TunerClass.RTL2832, malformed).complete());
    }

    @Test
    void busyOrUnopenableVendorRadiosAreUnknownAndNeverReceiveCommands()
    {
        FakeUsb busy = new FakeUsb();
        busy.claimStatus = LibUsb.ERROR_BUSY;
        assertFalse(probe(TunerClass.AIRSPY, busy).complete());
        assertEquals(List.of("open", "claim", "close"), busy.lifecycle);
        assertTrue(busy.transfers.isEmpty());
        FakeUsb denied = new FakeUsb();
        denied.openStatus = LibUsb.ERROR_ACCESS;
        assertFalse(probe(TunerClass.RTL2832, denied).complete());
        assertEquals(List.of("open"), denied.lifecycle);
        assertTrue(denied.transfers.isEmpty());
    }

    @Test
    void shortOrExceptionalVendorReadsStillReleaseAndCloseTheTemporaryHandle()
    {
        for(boolean exceptional: new boolean[]{false, true})
        {
            FakeUsb usb = new FakeUsb();
            usb.shortRead = !exceptional;
            usb.throwTransfer = exceptional;
            assertFalse(probe(TunerClass.AIRSPY_HF, usb).complete());
            assertEquals(List.of("open", "claim", "release", "close"), usb.lifecycle);
        }
    }

    @Test
    void releaseFailureStillClosesAndDoesNotAdvertiseCompleteIdentity()
    {
        FakeUsb usb = new FakeUsb();
        usb.releaseStatus = LibUsb.ERROR_IO;
        assertFalse(probe(TunerClass.AIRSPY, usb).complete());
        assertEquals(List.of("open", "claim", "release", "close"), usb.lifecycle);
        usb = new FakeUsb();
        usb.throwRelease = true;
        assertFalse(probe(TunerClass.AIRSPY, usb).complete());
        assertEquals(List.of("open", "claim", "release", "close"), usb.lifecycle);
    }

    @Test
    void overallReadBudgetStopsBeforeTheNextStringRequest()
    {
        FakeUsb usb = new FakeUsb();
        AtomicLong time = new AtomicLong();
        var result = UsbTunerSerialProbe.readSerial(TunerClass.RTL2832, null, usb,
            () -> time.getAndAdd(TimeUnit.MILLISECONDS.toNanos(1100)));
        assertFalse(result.complete());
        assertEquals(1, usb.transfers.size());
        assertEquals(List.of("open", "descriptor", "close"), usb.lifecycle);
        assertTrue(usb.transfers.stream().allMatch(transfer -> transfer.timeout() > 0 && transfer.timeout() <= 500));
    }

    @Test
    void cachedMetadataNeverInvokesLazyReadersOrSwitchesRtlToEepromIdentity()
    {
        AirspyTunerController airspy = new AirspyTunerController(0, "cached-serial", null)
        {
            @Override public AirspyDeviceInformation getDeviceInfo()
            {
                throw new AssertionError("Cached identity must not perform lazy USB reads");
            }
        };
        RTL2832TunerController rtl = new RTL2832TunerController(0, "cached-serial", null)
        {
            @Override public Descriptor getDescriptor()
            {
                throw new AssertionError("RTL identity must not switch to an EEPROM value");
            }
        };
        try
        {
            assertNull(UsbTunerSerialProbe.cachedSerial(airspy));
            assertNull(UsbTunerSerialProbe.cachedSerial(rtl));
        }
        finally { airspy.stop(); rtl.stop(); }
    }

    private static UsbTunerSerialProbe.Result probe(TunerClass family, FakeUsb usb)
    {
        return UsbTunerSerialProbe.readSerial(family, null, usb, System::nanoTime);
    }

    private static void assertTransfer(ControlTransfer transfer, int type, int request, int value, int index, int length)
    {
        assertEquals(List.of(type, request, value, index, length),
            List.of(transfer.type(), transfer.request(), transfer.value(), transfer.index(), transfer.length()));
    }

    private static byte[] stringDescriptor(String value)
    {
        byte[] text = value.getBytes(StandardCharsets.UTF_16LE);
        byte[] descriptor = new byte[text.length + 2];
        descriptor[0] = (byte)descriptor.length;
        descriptor[1] = 3;
        System.arraycopy(text, 0, descriptor, 2, text.length);
        return descriptor;
    }

    private record ControlTransfer(int type, int request, int value, int index, int length, long timeout) {}

    private static final class FakeUsb implements UsbTunerSerialProbe.Access
    {
        private final List<String> lifecycle = new ArrayList<>();
        private final List<ControlTransfer> transfers = new ArrayList<>();
        private final byte[] airspy = new byte[24], hf = new byte[20];
        private String serial = "radio-0042";
        private byte[] rawSerial;
        private int serialIndex = 9;
        private int openStatus = LibUsb.SUCCESS, claimStatus = LibUsb.SUCCESS, releaseStatus = LibUsb.SUCCESS;
        private int failTransfer = -1;
        private boolean shortRead, shortString, throwTransfer, throwRelease;

        @Override public int open(Device device, DeviceHandle handle) { lifecycle.add("open"); return openStatus; }
        @Override public int serialIndex(Device device) { lifecycle.add("descriptor"); return serialIndex; }
        @Override public int claim(DeviceHandle handle) { lifecycle.add("claim"); return claimStatus; }
        @Override public int release(DeviceHandle handle)
        {
            lifecycle.add("release");
            if(throwRelease) throw new IllegalStateException("Release failed");
            return releaseStatus;
        }
        @Override public void close(DeviceHandle handle) { lifecycle.add("close"); }
        @Override public int transfer(DeviceHandle handle, byte type, byte request, short value, short index,
                                      ByteBuffer buffer, long timeout)
        {
            int call = transfers.size();
            transfers.add(new ControlTransfer(Byte.toUnsignedInt(type), Byte.toUnsignedInt(request),
                Short.toUnsignedInt(value), Short.toUnsignedInt(index), buffer.capacity(), timeout));
            if(throwTransfer) throw new IllegalStateException("Read failed");
            if(call == failTransfer) return LibUsb.ERROR_IO;
            byte[] response;
            if(type == (byte)0xC0 && request == 11) response = airspy;
            else if(type == (byte)0xC0 && request == 7) response = hf;
            else
            {
                assertEquals(0x80, Byte.toUnsignedInt(type), "RTL identification performs only standard IN reads");
                assertEquals(6, request);
                response = value == 0x300 ? new byte[]{4, 3, 9, 4} :
                    rawSerial != null ? rawSerial : stringDescriptor(serial);
            }
            buffer.put(0, response);
            if(shortString && value != 0x300) return response.length - 2;
            return shortRead ? response.length - 1 : response.length;
        }
    }
}
