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

import io.github.dsheirer.dsp.c4fm.C4FMEqualizer;
import io.github.dsheirer.module.decode.p25.phase1.sync.P25P1SyncDetector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit tests for the P25 Phase 1 LSM symbol processor.
 */
public class P25P1SymbolProcessorLSMTest
{
    private static final float SAMPLES_PER_SYMBOL = 5.0f;
    private static final double TOLERANCE = 1e-5;

    @Test
    void laggingSyncSearchCanReachBeforeTheFirstSample()
    {
        int length = P25P1SyncDetector.syncPatternToDibits().length;
        assertEquals(0.0f, getProcessor().score((length - 1) * SAMPLES_PER_SYMBOL - 0.25, SAMPLES_PER_SYMBOL));
    }

    @Test
    void zeroDelayEqualizerTrainsOnSyncBeforeFirstPayloadSymbol()
    {
        float[] sync = P25P1SyncDetector.syncPatternToSymbols();
        C4FMEqualizer equalizer = new C4FMEqualizer(sync, 1, 0, 5);
        for(float symbol: sync)
        {
            equalizer.process(symbol, symbol * 0.8f);
        }
        equalizer.syncDetected(sync);
        equalizer.enable();
        assertEquals(sync[0], equalizer.process(sync[0], sync[0] * 0.8f), 0.1);
    }

    @Test
    void validationAlignsTheLastReferenceSampleToTheFinalSyncSymbol()
    {
        class ReferenceProcessor extends P25P1SymbolProcessorLSM
        {
            ReferenceProcessor()
            {
                super(null, new P25P1MessageFramer());
                setSamplesPerSymbol(SAMPLES_PER_SYMBOL);
            }

            @Override
            public double getSyncWaveformValidationThreshold()
            {
                return 0.99;
            }

            boolean validatesReference()
            {
                float[] reference = mSyncDetector.getReferenceWaveform(SAMPLES_PER_SYMBOL).samples();
                //The interpolated reference peaks above pi. Keep the pre-gain samples inside the
                //discriminator wrap interval and supply the corresponding gain in the candidate.
                float gainAdjustment = 0.1f * SAMPLES_PER_SYMBOL;
                for(int x = 0; x < reference.length; x++)
                {
                    mBuffer[x] = reference[x] / (SAMPLES_PER_SYMBOL + gainAdjustment);
                }
                Correction candidate = new Correction(0, 0, 0, gainAdjustment, 128, 128, 0);
                return validateSyncWaveform(candidate, reference.length - 1, 0) == candidate;
            }
        }

        assertTrue(new ReferenceProcessor().validatesReference());
    }

    private static P25P1SymbolProcessorLSM getProcessor()
    {
        P25P1SymbolProcessorLSM processor = new P25P1SymbolProcessorLSM(new P25P1DecoderLSM(25000.0), new P25P1MessageFramer());
        processor.setSamplesPerSymbol(SAMPLES_PER_SYMBOL);
        return processor;
    }

    /**
     * Converts radians per symbol to the radians per sample domain of the demodulated sample stream.
     */
    private static float toSample(double radiansPerSymbol)
    {
        return (float)(radiansPerSymbol / SAMPLES_PER_SYMBOL);
    }

    /**
     * Test: samples that don't straddle the phase wrap are linearly interpolated.
     */
    @Test
    void testLinearInterpolation()
    {
        P25P1SymbolProcessorLSM processor = getProcessor();
        assertEquals(toSample(1.5), processor.interpolate(toSample(1.0), toSample(2.0), 0.5), TOLERANCE);
        assertEquals(toSample(-1.25), processor.interpolate(toSample(-1.0), toSample(-2.0), 0.25), TOLERANCE);
    }

    /**
     * Test: samples that straddle the phase wrap near an outer symbol interpolate across the wrap instead of through
     * zero, and the result is wrapped to +/- PI radians per symbol.
     */
    @Test
    void testInterpolationAcrossPhaseWrap()
    {
        P25P1SymbolProcessorLSM processor = getProcessor();

        //+3.0 and -3.0 are 0.283 radians apart across the wrap at +/- PI.
        assertEquals(toSample(Math.PI), Math.abs(processor.interpolate(toSample(3.0), toSample(-3.0), 0.5)), TOLERANCE);

        //A quarter of the way from +3.0 toward -3.0 (across the wrap) is still on the positive side of the wrap.
        double expected = 3.0 + 0.25 * (2.0 * Math.PI - 6.0);
        assertEquals(toSample(expected), processor.interpolate(toSample(3.0), toSample(-3.0), 0.25), TOLERANCE);

        //Three quarters of the way crosses the wrap to the negative side.
        expected = 3.0 + 0.75 * (2.0 * Math.PI - 6.0) - 2.0 * Math.PI;
        assertEquals(toSample(expected), processor.interpolate(toSample(3.0), toSample(-3.0), 0.75), TOLERANCE);
    }
}
