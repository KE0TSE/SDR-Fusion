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

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.dsp.symbol.Dibit;
import io.github.dsheirer.module.decode.p25.phase1.message.SymbolMessage;
import java.util.Arrays;

/**
 * Abstract base for unquantized maximum-likelihood Viterbi decoding of QPSK trellis-coded modulation (TCM).
 *
 * <h2>Algorithm</h2>
 * <p>This is a standard Viterbi decoder operating on a rate-constrained trellis. At each symbol
 * interval the decoder evaluates all valid state transitions, computes a branch metric for each,
 * accumulates path metrics, and retains only the surviving path into each candidate next state
 * (the Viterbi "add-compare-select" step). After processing all symbols, the decoder traces back
 * through the survivor array to recover the most-likely input sequence.</p>
 *
 * <h2>Branch Metric</h2>
 * <p>Each trellis symbol spans two QPSK dibits. The branch metric for a candidate transition is
 * the sum of the absolute angular distances between the two observed demodulated phase angles and
 * the two ideal QPSK constellation phases prescribed by the transition's expected output symbol.
 * Angular distance is computed on the unit circle, wrapping at ±π, so the metric is bounded
 * and symmetric regardless of phase offset. For LSM half-rate blocks with usable reliabilities,
 * each angular distance is squared and weighted by the corresponding normalized reliability.
 * Three-quarter-rate and unweighted blocks retain the absolute angular distance metric.</p>
 *
 * <p>This is an <em>unquantized</em> branch metric. Classical soft-decision Viterbi implementations
 * discretize the channel reliability information to 3 or 4 bits before decoding in order to use
 * integer arithmetic and lookup tables. This implementation operates directly on the raw
 * single-precision floating-point phase angles delivered by the demodulator, eliminating
 * quantization loss entirely. Path metrics are accumulated as double-precision floating-point
 * values to avoid rounding accumulation over the trellis depth.</p>
 *
 * <h2>Trellis Structure</h2>
 * <p>The trellis is defined by a state transition matrix supplied by each concrete subclass.
 * The matrix entry {@code TRANSITION_MATRIX[previousState][inputValue]} gives the 4-bit output
 * symbol (two dibits) that the encoder would have produced for that state/input combination.
 * The number of states equals the number of valid input values, and is determined by the matrix
 * dimension. The number of input bits per symbol ({@code inputBitLength}) determines the output
 * message length: {@code (symbolCount - 1) * inputBitLength} bits, where the final symbol is a
 * flush symbol that drives the encoder back to the zero state.</p>
 *
 * <h2>Subclassing</h2>
 * <p>Concrete subclasses provide a P25-rate-specific transition matrix and input bit length:</p>
 * <ul>
 *   <li>{@link QPSKViterbiDecoder_1_2_P25} — 1/2-rate, 4 states, 2 input bits/symbol.
 *       Used for TSBK, PDU headers, and unconfirmed data blocks.</li>
 *   <li>{@link QPSKViterbiDecoder_3_4_P25} — 3/4-rate, 8 states, 3 input bits/symbol.
 *       Used for confirmed data blocks.</li>
 * </ul>
 *
 * <h2>Output</h2>
 * <p>The decoded {@link io.github.dsheirer.bits.CorrectedBinaryMessage} is returned with
 * {@code correctedBitCount} set to zero. Downstream CRC correction adds its own count. The
 * caller is responsible for CRC checking and for interpreting the corrected bit count.</p>
 */
public abstract class QPSKViterbiDecoder
{
    private static final Dibit[] DIBITS = new Dibit[]{
        Dibit.D00_PLUS_1, Dibit.D01_PLUS_3, Dibit.D10_MINUS_1, Dibit.D11_MINUS_3
    };

    private final int mInputBitLength;
    private final int[][] mTransitionMatrix;

    /**
     * Constructs an instance.
     * @param inputBitLength number of input bits per trellis symbol (e.g. 2 for 1/2-rate, 3 for 3/4-rate)
     * @param transitionMatrix state transition table where entry [state][input] gives the expected 4-bit output symbol
     */
    protected QPSKViterbiDecoder(int inputBitLength, int[][] transitionMatrix)
    {
        mInputBitLength = inputBitLength;
        mTransitionMatrix = transitionMatrix;
    }

    /**
     * Decodes a deinterleaved symbol message using unquantized Viterbi decoding.
     * @param symbols deinterleaved symbol phase angles, two per trellis symbol (each dibit pair is one TCM symbol)
     * @return decoded binary message with corrected bit count set to zero (CRC correction adds its own count)
     */
    public CorrectedBinaryMessage decode(SymbolMessage symbols)
    {
        int symbolCount = symbols.size() / 2;
        int stateCount = mTransitionMatrix.length;
        double[] weights = mInputBitLength == 2 ? getWeights(symbols) : null;
        DecodeContext context = new DecodeContext(symbolCount, stateCount, weights);

        Arrays.fill(context.previousMetrics, Double.POSITIVE_INFINITY);
        context.previousMetrics[0] = 0.0d;

        decodeSurvivorPaths(symbols, symbolCount, stateCount, context);
        int bestState = evaluateFinalFlushSymbol(symbols, symbolCount, stateCount, context);

        return buildMessage(context.previousState, context.inputValue, bestState, symbolCount);
    }

    private void decodeSurvivorPaths(SymbolMessage symbols, int symbolCount, int stateCount, DecodeContext context)
    {
        for(int symbolIndex = 0; symbolIndex < symbolCount - 1; symbolIndex++)
        {
            Arrays.fill(context.nextMetrics, Double.POSITIVE_INFINITY);

            for(int previousStateIndex = 0; previousStateIndex < stateCount; previousStateIndex++)
            {
                double baseMetric = context.previousMetrics[previousStateIndex];

                if(Double.isInfinite(baseMetric))
                {
                    continue;
                }

                updateCandidateTransitions(symbols, stateCount, symbolIndex, previousStateIndex, baseMetric, context);
            }

            double[] swap = context.previousMetrics;
            context.previousMetrics = context.nextMetrics;
            context.nextMetrics = swap;
        }
    }

    private void updateCandidateTransitions(SymbolMessage symbols, int stateCount, int symbolIndex, int previousStateIndex,
                                            double baseMetric, DecodeContext context)
    {
        for(int candidateInput = 0; candidateInput < stateCount; candidateInput++)
        {
            double metric = baseMetric + getBranchMetric(previousStateIndex, candidateInput, symbolIndex, symbols,
                context.weights);

            if(metric < context.nextMetrics[candidateInput])
            {
                context.nextMetrics[candidateInput] = metric;
                context.previousState[symbolIndex][candidateInput] = previousStateIndex;
                context.inputValue[symbolIndex][candidateInput] = candidateInput;
            }
        }
    }

    private int evaluateFinalFlushSymbol(SymbolMessage symbols, int symbolCount, int stateCount, DecodeContext context)
    {
        int finalSymbolIndex = symbolCount - 1;
        double bestMetric = Double.POSITIVE_INFINITY;
        int bestState = 0;

        for(int previousStateIndex = 0; previousStateIndex < stateCount; previousStateIndex++)
        {
            double baseMetric = context.previousMetrics[previousStateIndex];

            if(Double.isInfinite(baseMetric))
            {
                continue;
            }

            double metric = baseMetric + getBranchMetric(previousStateIndex, 0, finalSymbolIndex, symbols, context.weights);

            if(metric < bestMetric)
            {
                bestMetric = metric;
                bestState = 0;
                context.previousState[finalSymbolIndex][0] = previousStateIndex;
                context.inputValue[finalSymbolIndex][0] = 0;
            }
        }

        return bestState;
    }

    private static class DecodeContext
    {
        private double[] previousMetrics;
        private double[] nextMetrics;
        private final int[][] previousState;
        private final int[][] inputValue;
        private final double[] weights;

        private DecodeContext(int symbolCount, int stateCount, double[] weights)
        {
            this.weights = weights;
            previousMetrics = new double[stateCount];
            nextMetrics = new double[stateCount];
            previousState = new int[symbolCount][stateCount];
            inputValue = new int[symbolCount][stateCount];
        }
    }

    /**
     * Computes the branch metric as the sum of angular distances between observed symbol phase angles
     * and the ideal constellation phases for the expected output symbol of the candidate transition.
     */
    private double getBranchMetric(int previousState, int candidateInput, int symbolIndex, SymbolMessage symbols,
                                   double[] weights)
    {
        int expectedOutput = mTransitionMatrix[previousState][candidateInput];
        int dibitIndex = symbolIndex * 2;
        float firstObservedPhase = symbols.get(dibitIndex);
        float secondObservedPhase = symbols.get(dibitIndex + 1);
        Dibit firstExpected = DIBITS[(expectedOutput >> 2) & 0x3];
        Dibit secondExpected = DIBITS[expectedOutput & 0x3];
        double errorFirst = angularDistance(firstObservedPhase, firstExpected.getIdealPhase());
        double errorSecond = angularDistance(secondObservedPhase, secondExpected.getIdealPhase());

        if(weights != null)
        {
            //Differential LSM errors wrap at +/- PI, so they need no further clipping.
            return weights[dibitIndex] * errorFirst * errorFirst +
                weights[dibitIndex + 1] * errorSecond * errorSecond;
        }

        return errorFirst + errorSecond;
    }

    /**
     * Normalize symbol reliabilities to unity mean for the entire block. An incomplete or unusable block
     * falls back to unweighted decoding. Zero weight is valid for an individual faded symbol.
     */
    private static double[] getWeights(SymbolMessage symbols)
    {
        double sum = 0.0;
        int length = symbols.size();

        for(int x = 0; x < length; x++)
        {
            float reliability = symbols.getReliability(x);

            if(reliability < 0.0f || !Float.isFinite(reliability))
            {
                return null;
            }

            sum += reliability;
        }

        if(sum <= 0.0)
        {
            return null;
        }

        double scale = length / sum;
        double[] weights = new double[length];

        for(int x = 0; x < length; x++)
        {
            weights[x] = symbols.getReliability(x) * scale;
        }

        return weights;
    }

    /**
     * Computes the absolute angular distance between two phase values, wrapping at ±π.
     */
    private double angularDistance(float observed, float expected)
    {
        double difference = observed - expected;

        while(difference > Math.PI)
        {
            difference -= Math.PI * 2.0d;
        }

        while(difference < -Math.PI)
        {
            difference += Math.PI * 2.0d;
        }

        return Math.abs(difference);
    }

    private CorrectedBinaryMessage buildMessage(int[][] previousState, int[][] inputValue, int finalState, int symbolCount)
    {
        int[] decodedInputs = new int[symbolCount];
        int currentState = finalState;

        for(int symbolIndex = symbolCount - 1; symbolIndex >= 0; symbolIndex--)
        {
            decodedInputs[symbolIndex] = inputValue[symbolIndex][currentState];
            currentState = previousState[symbolIndex][currentState];
        }

        CorrectedBinaryMessage message = new CorrectedBinaryMessage((symbolCount - 1) * mInputBitLength);

        for(int symbolIndex = 0; symbolIndex < symbolCount - 1; symbolIndex++)
        {
            int decoded = decodedInputs[symbolIndex];
            int messageOffset = symbolIndex * mInputBitLength;

            for(int bit = 0; bit < mInputBitLength; bit++)
            {
                int mask = 1 << (mInputBitLength - bit - 1);

                if((decoded & mask) == mask)
                {
                    message.set(messageOffset + bit);
                }
            }
        }

        // Corrected bit count starts at zero; CRC correction contributes its own count downstream.
        message.setCorrectedBitCount(0);
        return message;
    }
}
