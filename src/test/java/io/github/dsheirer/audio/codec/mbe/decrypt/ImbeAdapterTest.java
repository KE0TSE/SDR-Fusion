/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * ****************************************************************************
 */

package io.github.dsheirer.audio.codec.mbe.decrypt;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class ImbeAdapterTest
{
    @Test
    void decodesSdrtrunkTransmittedImbeToPackedParameters() throws Exception
    {
        byte[] transmitted = hex("751A1E8BFFF7BA782328B33789A23B9F833D");

        // JMBE 1.0.17 reference. This frame includes a parity error in c4 and a data error in c5.
        assertEquals("7FAC5FE5EBA4CFFE963858", hex(ImbeAdapter.decode18ToPacked11(transmitted)));
    }

    @Test
    void encodesPackedParametersToTransmittedImbe() throws Exception
    {
        byte[] packed = hex("040CFD7BFB7DF37B399E4C");
        byte[] transmitted = ImbeAdapter.encodePacked11To18(packed);

        assertEquals("6862E95DE2E82E83E3D981F9BE23B18EF004", hex(transmitted));
        assertArrayEquals(packed, ImbeAdapter.decode18ToPacked11(transmitted));
    }

    @Test
    void correctsProtectedSingleBitErrorsAndPreservesUnprotectedBits() throws Exception
    {
        byte[] clean = hex("6862E95DE2E82E83E3D981F9BE23B18EF004");
        byte[] packed = hex("040CFD7BFB7DF37B399E4C");
        // TIA-102.BAAA-B §4.3.1 Table 1, transmitted offsets of c7(6) through c7(0), MSB first.
        List<Integer> unprotected = List.of(106, 113, 118, 125, 130, 137, 142);

        for(int bit = 0; bit < 144; bit++)
        {
            byte[] received = clean.clone();
            received[bit / 8] ^= 0x80 >> (bit % 8);
            byte[] original = received.clone();
            byte[] expected = packed.clone();
            int tail = unprotected.indexOf(bit);
            if(tail >= 0)
            {
                expected[10] ^= 0x40 >> tail;
            }

            assertArrayEquals(expected, ImbeAdapter.decode18ToPacked11(received), "Transmitted bit " + bit);
            assertArrayEquals(original, received, "Input changed at trial " + bit);
        }
    }

    private static byte[] hex(String value)
    {
        byte[] bytes = new byte[value.length() / 2];

        for(int x = 0; x < bytes.length; x++)
        {
            bytes[x] = (byte)Integer.parseInt(value.substring(x * 2, (x * 2) + 2), 16);
        }

        return bytes;
    }

    private static String hex(byte[] bytes)
    {
        StringBuilder sb = new StringBuilder();

        for(byte value: bytes)
        {
            sb.append(String.format("%02X", value & 0xFF));
        }

        return sb.toString();
    }
}
