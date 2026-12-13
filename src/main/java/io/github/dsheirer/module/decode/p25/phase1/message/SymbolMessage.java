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

package io.github.dsheirer.module.decode.p25.phase1.message;

import java.util.Arrays;

/**
 * Stores the raw demodulated symbol phase angles for an assembled P25 Phase 1 message, one
 * floating-point value per dibit position. When present, LSM symbol reliabilities travel with
 * the phases through message assembly, block slicing and deinterleaving.
 */
public class SymbolMessage
{
    private float[] mSymbols;
    private float[] mReliabilities;
    private int mPointer;

    public SymbolMessage(int dibitCount)
    {
        mSymbols = new float[dibitCount];
    }

    public SymbolMessage(float[] symbols)
    {
        mSymbols = Arrays.copyOf(symbols, symbols.length);
        mPointer = symbols.length;
    }

    public void add(float symbolPhase)
    {
        add(symbolPhase, Float.NaN);
    }

    public void add(float symbolPhase, float reliability)
    {
        set(mPointer, symbolPhase, reliability);
        mPointer++;
    }

    public boolean isFull()
    {
        return mPointer >= mSymbols.length;
    }

    /**
     * Capacity — total number of symbol positions allocated.
     */
    public int size()
    {
        return mSymbols.length;
    }

    /**
     * Write pointer — number of symbol phase values written so far.
     */
    public int currentSize()
    {
        return mPointer;
    }

    public float get(int index)
    {
        return mSymbols[index];
    }

    public void set(int index, float value)
    {
        set(index, value, Float.NaN);
    }

    public float getReliability(int index)
    {
        return mReliabilities == null ? Float.NaN : mReliabilities[index];
    }

    public void set(int index, float value, float reliability)
    {
        mSymbols[index] = value;

        //C4FM and hard-bit input carry no weights. Preserve missing LSM weights as NaN, distinct from a fade.
        if(mReliabilities == null && !Float.isNaN(reliability))
        {
            mReliabilities = new float[mSymbols.length];
            Arrays.fill(mReliabilities, Float.NaN);
        }

        if(mReliabilities != null)
        {
            mReliabilities[index] = reliability;
        }
    }

    public void setSize(int dibitCount)
    {
        if(dibitCount != mSymbols.length)
        {
            if(mReliabilities != null)
            {
                mReliabilities = Arrays.copyOf(mReliabilities, dibitCount);
                if(dibitCount > mSymbols.length)
                {
                    Arrays.fill(mReliabilities, mSymbols.length, dibitCount, Float.NaN);
                }
            }

            mSymbols = Arrays.copyOf(mSymbols, dibitCount);
            mPointer = Math.min(mPointer, dibitCount);
        }
    }

    /**
     * Returns a sub-message using bit offsets so callers can mirror CorrectedBinaryMessage slicing.
     * Uses currentSize() (write pointer) as the upper bound to avoid reading unwritten positions.
     */
    public SymbolMessage getSubMessage(int startBit, int endBit)
    {
        int startDibit = Math.max(0, startBit / 2);
        int endDibit = Math.min(currentSize(), (endBit + 1) / 2);
        startDibit = Math.min(startDibit, endDibit);
        SymbolMessage block = new SymbolMessage(endDibit - startDibit);
        System.arraycopy(mSymbols, startDibit, block.mSymbols, 0, block.size());
        block.mPointer = block.size();

        if(mReliabilities != null)
        {
            block.mReliabilities = Arrays.copyOfRange(mReliabilities, startDibit, endDibit);
        }

        return block;
    }
}
