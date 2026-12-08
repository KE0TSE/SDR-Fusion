/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.usb;

import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerController;
import io.github.dsheirer.source.tuner.airspy.AirspyDeviceInformation;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerController;
import io.github.dsheirer.source.tuner.airspy.hf.AirspyHfTunerController;
import io.github.dsheirer.source.tuner.airspy.hf.Request;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.usb4java.Device;
import org.usb4java.DeviceHandle;
import org.usb4java.DeviceDescriptor;
import org.usb4java.LibUsb;

/**
 * Background discovery-only serial reads. Opens no receiver, changes no configuration, detaches no driver and
 * resets no radio. The caller owns the device-list reference until this method returns; no native object escapes.
 */
public final class UsbTunerSerialProbe
{
    private static final byte IN = LibUsb.ENDPOINT_IN | LibUsb.REQUEST_TYPE_VENDOR | LibUsb.RECIPIENT_DEVICE;
    private static final Result UNKNOWN = new Result(null, false);
    private static final Result NO_SERIAL = new Result(null, true);
    private static final long PROBE_NANOS = TimeUnit.SECONDS.toNanos(2);

    /** Complete reads may lack a usable serial; incomplete/busy reads must not imply a different radio identity. */
    public record Result(String serial, boolean complete) {}

    interface Access
    {
        int open(Device device, DeviceHandle handle);
        int serialIndex(Device device);
        int claim(DeviceHandle handle);
        int transfer(DeviceHandle handle, byte type, byte request, short value, short index,
                     ByteBuffer buffer, long timeoutMillis);
        int release(DeviceHandle handle);
        void close(DeviceHandle handle);
    }

    private static final Access USB = new Access()
    {
        @Override public int open(Device device, DeviceHandle handle) { return LibUsb.open(device, handle); }
        @Override public int serialIndex(Device device)
        {
            DeviceDescriptor descriptor = new DeviceDescriptor();
            int status = LibUsb.getDeviceDescriptor(device, descriptor);
            return status == LibUsb.SUCCESS ? Byte.toUnsignedInt(descriptor.iSerialNumber()) : status;
        }
        @Override public int claim(DeviceHandle handle) { return LibUsb.claimInterface(handle, 0); }
        @Override public int transfer(DeviceHandle handle, byte type, byte request, short value, short index,
                                      ByteBuffer buffer, long timeoutMillis)
        {
            return LibUsb.controlTransfer(handle, type, request, value, index, buffer, timeoutMillis);
        }
        @Override public int release(DeviceHandle handle) { return LibUsb.releaseInterface(handle, 0); }
        @Override public void close(DeviceHandle handle) { LibUsb.close(handle); }
    };

    private UsbTunerSerialProbe() {}

    /** Call only for a new/stopped attachment on the serialized lifecycle worker, while its list reference lives. */
    public static Result readSerial(TunerClass family, Device device)
    {
        if(device == null) return UNKNOWN;
        return readSerial(family, device, USB, System::nanoTime);
    }

    static Result readSerial(TunerClass family, Device device, Access usb, LongSupplier clock)
    {
        if(family == null) return UNKNOWN;
        if(family != TunerClass.AIRSPY && family != TunerClass.AIRSPY_HF && family != TunerClass.RTL2832)
            return NO_SERIAL;
        DeviceHandle handle = new DeviceHandle();
        boolean opened = false, claimed = false;
        Result result = UNKNOWN;
        long deadline = clock.getAsLong() + PROBE_NANOS;
        try
        {
            if(usb.open(device, handle) != LibUsb.SUCCESS) return UNKNOWN;
            opened = true;
            // Standard RTL USB string reads need no interface claim. Vendor reads remain exclusive, and a busy
            // or kernel-owned interface is unknown. Never detach its driver or reset its configuration.
            if(family != TunerClass.RTL2832)
            {
                if(usb.claim(handle) != LibUsb.SUCCESS) return UNKNOWN;
                claimed = true;
            }
            byte[] bytes;
            switch(family)
            {
                case AIRSPY ->
                {
                    bytes = read(usb, handle, AirspyTunerController.Command.BOARD_PART_ID_SERIAL_NUMBER_READ.getValue(),
                        (short)0, (short)0, 24, deadline, clock);
                    if(bytes != null)
                    {
                        AirspyDeviceInformation information = new AirspyDeviceInformation();
                        information.setPartAndSerialNumber(bytes);
                        result = new Result(information.getSerialNumber(), true);
                    }
                }
                case AIRSPY_HF ->
                {
                    bytes = read(usb, handle, Request.GET_SERIAL_NUMBER_BOARD_ID.getRequest(),
                        (short)0, (short)0, 20, deadline, clock);
                    if(bytes != null) result = new Result(AirspyHfTunerController.decodeSerialNumber(bytes), true);
                }
                case RTL2832 ->
                {
                    int index = usb.serialIndex(device);
                    if(index == 0) result = NO_SERIAL;
                    else if(index > 0 && index <= 255) result = readUsbSerial(usb, handle, index, deadline, clock);
                }
                default -> { }
            }
        }
        catch(RuntimeException | LinkageError ignored) { result = UNKNOWN; }
        finally
        {
            try
            {
                if(claimed && usb.release(handle) != LibUsb.SUCCESS) result = UNKNOWN;
            }
            catch(RuntimeException | LinkageError ignored) { result = UNKNOWN; }
            finally
            {
                if(opened)
                {
                    try { usb.close(handle); }
                    catch(RuntimeException | LinkageError ignored) { result = UNKNOWN; }
                }
            }
        }
        return result;
    }

    /** Nonblocking cached metadata only. In particular, Airspy.getDeviceInfo() performs lazy USB reads. */
    public static String cachedSerial(TunerController controller)
    {
        if(controller instanceof AirspyTunerController airspy) return airspy.getCachedSerialNumber();
        if(controller instanceof AirspyHfTunerController airspy) return airspy.getCachedCanonicalSerialNumber();
        // RTL identity is the USB serial string observed during discovery, never an alternate EEPROM value.
        return null;
    }

    private static byte[] read(Access usb, DeviceHandle handle, byte request, short value, short index, int length,
                               long deadline, LongSupplier clock)
    {
        ByteBuffer buffer = ByteBuffer.allocateDirect(length);
        if(transfer(usb, handle, IN, request, value, index, buffer, deadline, clock) != length) return null;
        byte[] bytes = new byte[length];
        buffer.get(0, bytes);
        return bytes;
    }

    private static Result readUsbSerial(Access usb, DeviceHandle handle, int index, long deadline, LongSupplier clock)
    {
        byte[] languages = readUsbStringDescriptor(usb, handle, 0, (short)0, deadline, clock);
        if(languages == null || languages.length < 4) return UNKNOWN;
        short language = (short)(Byte.toUnsignedInt(languages[2]) | Byte.toUnsignedInt(languages[3]) << 8);
        byte[] descriptor = readUsbStringDescriptor(usb, handle, index, language, deadline, clock);
        if(descriptor == null) return UNKNOWN;
        try
        {
            String serial = StandardCharsets.UTF_16LE.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(descriptor, 2, descriptor.length - 2)).toString();
            return new Result(serial, true);
        }
        catch(java.nio.charset.CharacterCodingException malformed) { return UNKNOWN; }
    }

    private static byte[] readUsbStringDescriptor(Access usb, DeviceHandle handle, int index, short language,
                                                 long deadline, LongSupplier clock)
    {
        // A USB string descriptor's one-byte bLength includes its header and complete UTF-16 payload. Avoid the
        // ASCII convenience helper so non-ASCII identities and the maximum descriptor length remain intact.
        ByteBuffer buffer = ByteBuffer.allocateDirect(255);
        int count = transfer(usb, handle, LibUsb.ENDPOINT_IN, LibUsb.REQUEST_GET_DESCRIPTOR,
            (short)((LibUsb.DT_STRING << 8) | index), language, buffer, deadline, clock);
        if(count < 2 || count > buffer.capacity() || (count & 1) != 0 ||
            Byte.toUnsignedInt(buffer.get(0)) != count || buffer.get(1) != LibUsb.DT_STRING) return null;
        byte[] bytes = new byte[count];
        buffer.get(0, bytes);
        return bytes;
    }

    private static int transfer(Access usb, DeviceHandle handle, byte type, byte request, short value, short index,
                                ByteBuffer buffer, long deadline, LongSupplier clock)
    {
        long remaining = deadline - clock.getAsLong();
        if(remaining <= 0) return LibUsb.ERROR_TIMEOUT;
        long timeout = Math.max(1, Math.min(500, TimeUnit.NANOSECONDS.toMillis(remaining)));
        return usb.transfer(handle, type, request, value, index, buffer, timeout);
    }
}
