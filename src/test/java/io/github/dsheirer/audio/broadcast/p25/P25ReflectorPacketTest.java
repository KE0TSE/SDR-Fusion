/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.broadcast.p25;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class P25ReflectorPacketTest
{
    @Test void matchesClearGroupRecordsAndTerminator()
    {
        // Open25 p25reflector/record_test.go literal fixtures with standard MFID 0 in record 64.
        String[] records = {
            "6202020c0b1264000080123456789abcb4715990d500",
            "63123456789abcb4715990d50002",
            "6400000000123456789abcb4715990d502",
            "650003e900123456789abcb4715990d502",
            "6600271100123456789abcb4715990d502",
            "67f09d6a00123456789abcb4715990d502",
            "6819d42600123456789abcb4715990d502",
            "69e0eb7b00123456789abcb4715990d502",
            "6a000002123456789abcb4715990d500",
            "6b02020c0b1264000080123456789abcb4715990d500",
            "6c123456789abcb4715990d50002",
            "6d00000000123456789abcb4715990d502",
            "6e00000000123456789abcb4715990d502",
            "6f00000000123456789abcb4715990d502",
            "7080000000123456789abcb4715990d502",
            "71acb8a400123456789abcb4715990d502",
            "729bdc7500123456789abcb4715990d502",
            "73000002123456789abcb4715990d500"
        };
        var hex = HexFormat.of();
        byte[] word = hex.parseHex("123456789abcb4715990d5");
        for(int i = 0; i < records.length; i++)
            assertEquals(records[i], hex.formatHex(P25ReflectorPacket.voice(10001, 1001, i, word)), "index " + i);
        assertEquals("8000000000000000000000000000000000", hex.formatHex(P25ReflectorPacket.end()));
    }

    @Test void acceptsOnlyPollAndUnlinkWithTenPrintableNonblankCallsignBytes()
    {
        byte[] buffer = new byte[64];
        System.arraycopy("N0CALL    ".getBytes(StandardCharsets.US_ASCII), 0, buffer, 1, 10);
        buffer[0] = (byte)0xF0;
        assertTrue(P25ReflectorPacket.isControl(buffer, 11));
        buffer[0] = (byte)0xF1;
        assertTrue(P25ReflectorPacket.isControl(buffer, 11));
        assertFalse(P25ReflectorPacket.isControl(buffer, 10));
        assertFalse(P25ReflectorPacket.isControl(buffer, 12));
        buffer[0] = 0x62;
        assertFalse(P25ReflectorPacket.isControl(buffer, 11));
        buffer[0] = (byte)0xF0;
        buffer[9] = 0;
        assertFalse(P25ReflectorPacket.isControl(buffer, 11));
        buffer[9] = 0x7F;
        assertFalse(P25ReflectorPacket.isControl(buffer, 11));
        java.util.Arrays.fill(buffer, 1, 11, (byte)' ');
        assertFalse(P25ReflectorPacket.isControl(buffer, 11));
    }

    @Test void rejectsMissingIdentitiesAndInvalidFrames()
    {
        byte[] word = new byte[11];
        assertThrows(IllegalArgumentException.class, () -> P25ReflectorPacket.voice(0, 1, 0, word));
        assertThrows(IllegalArgumentException.class, () -> P25ReflectorPacket.voice(0xFFFFFC, 1, 0, word));
        assertThrows(IllegalArgumentException.class, () -> P25ReflectorPacket.voice(1, 65535, 0, word));
        assertThrows(IllegalArgumentException.class, () -> P25ReflectorPacket.voice(1, 1, 18, word));
        assertThrows(IllegalArgumentException.class, () -> P25ReflectorPacket.voice(1, 1, 0, new byte[18]));
    }
}
