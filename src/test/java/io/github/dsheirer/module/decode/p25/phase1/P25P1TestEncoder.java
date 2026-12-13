/*
 * *****************************************************************************
 * Copyright (C) 2014-2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 * ****************************************************************************
 */

package io.github.dsheirer.module.decode.p25.phase1;

import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.bits.CorrectedBinaryMessage;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Test-only transmitter shared by the PDU framing and CQPSK receiver tests. The encoder is independent of
 * the receiver's trellis metrics and deinterleaver. See TIA-102.BAAA-B sections 6.1 and 6.2, tables 12–14.
 */
final class P25P1TestEncoder
{
    private static final int BLOCK_BITS = 196;
    private static final long BCH_GENERATOR = 0xCD930BDD3B2BL;
    private static final long BCH_REMAINDER_MASK = (1L << 47) - 1;
    private static final int[][] HALF_RATE_TRANSITIONS = {
        {2, 12, 1, 15}, {14, 0, 13, 3}, {9, 7, 10, 4}, {5, 11, 6, 8}
    };

    private P25P1TestEncoder()
    {
    }

    /**
     * 1/2 rate trellis encodes 96 data bits (48 dibits plus a flushing dibit) into 49 four-bit symbols (196 bits).
     */
    static BinaryMessage encodeHalfRate(BinaryMessage data)
    {
        assertEquals(96, data.size());
        BinaryMessage encoded = new BinaryMessage(BLOCK_BITS);
        int state = 0;

        for(int x = 0; x < 48; x++)
        {
            int input = data.getInt(x * 2, x * 2 + 1);
            encoded.load(x * 4, 4, HALF_RATE_TRANSITIONS[state][input]);
            state = input;
        }

        encoded.load(48 * 4, 4, HALF_RATE_TRANSITIONS[state][0]);
        return encoded;
    }

    /**
     * Interleaves a 196-bit encoded block, the inverse of P25P1Interleave.deinterleaveChunk().
     */
    static BinaryMessage interleave(BinaryMessage encoded)
    {
        BinaryMessage interleaved = new BinaryMessage(BLOCK_BITS);

        int output = 0;
        for(int column = 0; column < 4; column++)
        {
            for(int row = 0; row < 13; row++)
            {
                int nibble = row * 4 + column;
                if(nibble < 49)
                {
                    interleaved.load(output, encoded.getSubMessage(nibble * 4, nibble * 4 + 4));
                    output += 4;
                }
            }
        }

        return interleaved;
    }

    static int crc(BinaryMessage data, int width, int polynomial, int inversion)
    {
        int remainder = 0;
        for(int bit = 0; bit < data.size(); bit++)
        {
            boolean feedback = ((remainder >>> (width - 1)) & 1) != (data.get(bit) ? 1 : 0);
            remainder = (remainder << 1) & ((1 << width) - 1);
            if(feedback)
            {
                remainder ^= polynomial;
            }
        }
        return remainder ^ inversion;
    }

    static CorrectedBinaryMessage nid(int nac, int duidValue)
    {
        long information = ((long)((nac << 4) | duidValue)) << 47;
        long remainder = information;

        for(int bit = 62; bit >= 47; bit--)
        {
            if((remainder & (1L << bit)) != 0)
            {
                remainder ^= BCH_GENERATOR << (bit - 47);
            }
        }

        long codeword63 = information | (remainder & BCH_REMAINDER_MASK);
        long parity = ((duidValue & 0x2) != 0) ^ ((duidValue & 0x1) != 0) ? 1 : 0;
        long codeword64 = (codeword63 << 1) | parity;
        CorrectedBinaryMessage message = new CorrectedBinaryMessage(64);

        for(int bit = 0; bit < 64; bit++)
        {
            if(((codeword64 >>> (63 - bit)) & 1) == 1)
            {
                message.set(bit);
            }
        }

        return message;
    }
}
