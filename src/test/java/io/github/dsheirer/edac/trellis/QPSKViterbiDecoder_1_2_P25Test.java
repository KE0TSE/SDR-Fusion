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

package io.github.dsheirer.edac.trellis;

import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.dsp.symbol.Dibit;
import io.github.dsheirer.module.decode.p25.phase1.P25P1DataUnitID;
import io.github.dsheirer.module.decode.p25.phase1.P25P1MessageAssembler;
import io.github.dsheirer.module.decode.p25.phase1.message.SymbolMessage;
import io.github.dsheirer.module.decode.p25.phase1.message.pdu.PDUMessageFactory;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit tests for the P25 1/2 rate trellis soft decision Viterbi decoder.
 */
public class QPSKViterbiDecoder_1_2_P25Test
{
    private static final int INPUT_DIBITS = 48;
    //Test encoder independent of the production decoder. TIA-102.BAAA-B §6.1 Tables 12–13, packed dibit pairs.
    private static final int[][] OUTPUT = {{2, 12, 1, 15}, {14, 0, 13, 3}, {9, 7, 10, 4}, {5, 11, 6, 8}};
    //Faded symbol spacing for the reliability weighting test (ie one third of the symbols are faded)
    private static final int SPACING = 3;
    private static final Dibit[] DIBITS = {Dibit.D00_PLUS_1, Dibit.D01_PLUS_3, Dibit.D10_MINUS_1, Dibit.D11_MINUS_3};

    /**
     * Encodes the input dibit values (plus a flushing zero) into 98 ideal soft symbols.
     */
    private static float[] encode(int[] inputs)
    {
        float[] symbols = new float[(inputs.length + 1) * 2];
        int state = 0;

        for(int step = 0; step <= inputs.length; step++)
        {
            int input = step < inputs.length ? inputs[step] : 0;
            int output = OUTPUT[state][input];
            symbols[2 * step] = DIBITS[output >> 2].getIdealPhase();
            symbols[2 * step + 1] = DIBITS[output & 3].getIdealPhase();
            state = input;
        }

        return symbols;
    }

    /**
     * Counts the decoded message bits that differ from the input dibit values.
     */
    private static int countBitErrors(int[] inputs, BinaryMessage decoded)
    {
        int errors = 0;

        for(int step = 0; step < inputs.length; step++)
        {
            if(decoded.get(2 * step) != ((inputs[step] & 2) == 2))
            {
                errors++;
            }

            if(decoded.get(2 * step + 1) != ((inputs[step] & 1) == 1))
            {
                errors++;
            }
        }

        return errors;
    }

    private static int[] randomInputs(Random random)
    {
        int[] inputs = new int[INPUT_DIBITS];

        for(int x = 0; x < inputs.length; x++)
        {
            inputs[x] = random.nextInt(4);
        }

        return inputs;
    }

    private static SymbolMessage weighted(float[] symbols, float[] reliabilities)
    {
        SymbolMessage message = new SymbolMessage(symbols.length);

        for(int x = 0; x < symbols.length; x++)
        {
            message.add(symbols[x], reliabilities[x]);
        }

        return message;
    }

    private static SymbolMessage uniformlyWeighted(float[] symbols)
    {
        float[] reliabilities = new float[symbols.length];
        Arrays.fill(reliabilities, 1.0f);
        return weighted(symbols, reliabilities);
    }

    /**
     * Test: ideal soft symbols decode without error with or without reliability weighting.
     */
    @Test
    void testIdealSymbols()
    {
        QPSKViterbiDecoder_1_2_P25 decoder = new QPSKViterbiDecoder_1_2_P25();
        Random random = new Random(1);

        for(int trial = 0; trial < 50; trial++)
        {
            int[] inputs = randomInputs(random);
            float[] symbols = encode(inputs);
            assertEquals(0, countBitErrors(inputs, decoder.decode(new SymbolMessage(symbols))), "Unweighted");
            assertEquals(0, countBitErrors(inputs, decoder.decode(uniformlyWeighted(symbols))), "Weighted");
        }
    }

    /**
     * Test: phase wrapped decoding measures the soft symbol error around the circle, so outer symbols that noise
     * pushed across the +/- PI phase wrap are decoded correctly.
     */
    @Test
    void testOuterSymbolsAcrossPhaseWrap()
    {
        QPSKViterbiDecoder_1_2_P25 decoder = new QPSKViterbiDecoder_1_2_P25();
        Random random = new Random(2);
        int wrappedErrors = 0;

        for(int trial = 0; trial < 200; trial++)
        {
            int[] inputs = randomInputs(random);
            float[] symbols = encode(inputs);
            int outerCount = 0;

            for(int x = 0; x < symbols.length; x++)
            {
                //Push every third outer (+/- 3PI/4) symbol 0.85 radians toward and across the phase wrap
                if(Math.abs(symbols[x]) > Math.PI / 2 && (outerCount++ % 3) == 0)
                {
                    double pushed = symbols[x] + Math.signum(symbols[x]) * 0.85;
                    symbols[x] = (float)(pushed - 2.0 * Math.PI * Math.round(pushed / (2.0 * Math.PI)));
                }
            }

            wrappedErrors += countBitErrors(inputs, decoder.decode(uniformlyWeighted(symbols)));
        }

        assertEquals(0, wrappedErrors, "Phase wrapped bit errors");
    }

    /**
     * Test: reliability weighting decodes corrupted symbols that have low reliability that unweighted soft decision
     * decoding fails to decode.  The corrupted symbols are spaced across the block, the way the deinterleaver spreads
     * the symbols of a transmitted envelope fade.
     */
    @Test
    void testReliabilityWeightedFade()
    {
        QPSKViterbiDecoder_1_2_P25 decoder = new QPSKViterbiDecoder_1_2_P25();
        Random random = new Random(4);
        int unweightedErrors = 0;
        int weightedErrors = 0;

        for(int trial = 0; trial < 50; trial++)
        {
            int[] inputs = randomInputs(random);
            float[] symbols = encode(inputs);
            float[] reliabilities = new float[symbols.length];
            Arrays.fill(reliabilities, 1.0f);
            //Replace every SPACING symbol with a random phase (ie a deep fade) and mark it with low reliability
            for(int x = random.nextInt(SPACING); x < symbols.length; x += SPACING)
            {
                symbols[x] = (float)((random.nextDouble() * 2.0 - 1.0) * Math.PI);
                reliabilities[x] = 0.01f;
            }

            unweightedErrors += countBitErrors(inputs, decoder.decode(new SymbolMessage(symbols)));
            weightedErrors += countBitErrors(inputs, decoder.decode(weighted(symbols, reliabilities)));
            assertEquals(0, countBitErrors(inputs, decodeUnconfirmedBlock(symbols, reliabilities)),
                "Reliability association through PDU reconfiguration, slicing and deinterleaving");
        }

        assertEquals(0, weightedErrors, "Reliability weighted bit errors");
        assertTrue(unweightedErrors > 0, "Unweighted decoding fails to decode the faded symbols");
    }

    /**
     * Test: unavailable or unusable reliabilities (null, NaN or all zero) decode the same as unweighted decoding.
     */
    @Test
    void testUnusableReliabilities()
    {
        QPSKViterbiDecoder_1_2_P25 decoder = new QPSKViterbiDecoder_1_2_P25();
        Random random = new Random(5);

        for(int trial = 0; trial < 20; trial++)
        {
            int[] inputs = randomInputs(random);
            float[] symbols = encode(inputs);

            for(int x = 0; x < symbols.length; x++)
            {
                symbols[x] += (float)(random.nextGaussian() * 0.5);
            }

            BinaryMessage unweighted = decoder.decode(new SymbolMessage(symbols));
            for(float unusable: new float[]{Float.NaN, -1.0f, Float.POSITIVE_INFINITY})
            {
                SymbolMessage message = uniformlyWeighted(symbols);
                message.set(7, symbols[7], unusable);
                assertEquals(unweighted, decoder.decode(message), "Unusable reliability " + unusable);
            }
            assertEquals(unweighted, decoder.decode(weighted(symbols, new float[symbols.length])), "Zero reliabilities");
        }
    }

    /**
     * Submit the faded block after a header in over-the-air dibit order (TIA-102.BAAA-B §6.2 Table 14).
     * The assembler reserves storage after the header is decoded. This exercises a nonzero block offset.
     */
    private static BinaryMessage decodeUnconfirmedBlock(float[] symbols, float[] reliabilities)
    {
        P25P1MessageAssembler assembler = new P25P1MessageAssembler(0x293, P25P1DataUnitID.PACKET_DATA_UNIT);
        for(int x = 0; x < 98; x++)
        {
            assembler.receive(Dibit.D01_PLUS_3, Dibit.D01_PLUS_3.getIdealPhase(), 1.0f);
        }
        assembler.reservePduSymbolCapacity(127);
        assembler.reconfigure(P25P1DataUnitID.PACKET_DATA_UNIT_BLOCK_1);

        for(int lane = 0; lane < 8; lane += 2)
        {
            for(int x = lane; x < symbols.length; x += 8)
            {
                assembler.receive(Dibit.fromSample(symbols[x]), symbols[x], reliabilities[x]);
                assembler.receive(Dibit.fromSample(symbols[x + 1]), symbols[x + 1], reliabilities[x + 1]);
            }
        }

        SymbolMessage block = assembler.getSymbolMessage().getSubMessage(196, 392);
        return PDUMessageFactory.createUnconfirmedDataBlock(block).getMessage();
    }

    @Test
    void confirmedBlocksRetainTheirThreeQuarterRateMetric()
    {
        QPSKViterbiDecoder_3_4_P25 decoder = new QPSKViterbiDecoder_3_4_P25();
        Random random = new Random(6);
        float[] symbols = new float[98];
        float[] reliabilities = new float[98];

        for(int x = 0; x < symbols.length; x++)
        {
            symbols[x] = (float)((random.nextDouble() * 2 - 1) * Math.PI);
            reliabilities[x] = random.nextFloat();
        }

        assertEquals(decoder.decode(new SymbolMessage(symbols)), decoder.decode(weighted(symbols, reliabilities)));
    }
}
