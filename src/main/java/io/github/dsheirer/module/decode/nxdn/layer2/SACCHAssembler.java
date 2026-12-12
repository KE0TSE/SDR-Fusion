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

package io.github.dsheirer.module.decode.nxdn.layer2;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNLayer3Message;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNMessageFactory;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNMessageType;
import io.github.dsheirer.module.decode.nxdn.layer3.type.Structure;
import java.util.Arrays;

/**
 * Assembles SACCH fragments into a Layer 3 message
 */
public class SACCHAssembler
{
    private final SACCHFragment[] mParts = new SACCHFragment[4];
    private final int mSuperframeMillis;
    private int mCount;

    public SACCHAssembler(int superframeMillis)
    {
        mSuperframeMillis = superframeMillis;
    }

    /**
     * TS 1-A 6.3.3 and TS 1-B 4.1.6. The same structure code denotes a standalone 18-bit
     * message or the last part of a 72-bit message. Only the latter can complete a voice header.
     */
    public NXDNLayer3Message process(SACCHFragment fragment)
    {
        if(!fragment.isValid() || fragment.getMessage().size() < 26)
        {
            reset();
            return null;
        }

        if(!fragment.isSuperFrame())
        {
            reset();
            if(fragment.getStructure() != Structure.SACCH_4_OF_4_LAST_OR_SINGLE)
            {
                return null;
            }

            // TS 1-B 4.1.3: the standalone SACCH carries IDLE. Voice setup and release use FACCH1.
            CorrectedBinaryMessage message = fragment.getFragment();
            NXDNMessageType type = NXDNMessageType.getTraffic(message, fragment.getLICH());
            if(type != NXDNMessageType.TRAFFIC_IN_16_CC_IDLE && type != NXDNMessageType.TRAFFIC_OUT_16_CC_IDLE)
            {
                return null;
            }
            return NXDNMessageFactory.get(type, message, fragment.getTimestamp(), fragment.getRAN(), fragment.getLICH());
        }

        int index = switch(fragment.getStructure())
        {
            case SACCH_1_OF_4 -> 0;
            case SACCH_2_OF_4 -> 1;
            case SACCH_3_OF_4 -> 2;
            case SACCH_4_OF_4_LAST_OR_SINGLE -> 3;
            default -> -1;
        };

        if(index == 0)
        {
            reset();
        }
        else if(index != mCount || !continuesSuperframe(fragment))
        {
            reset();
            return null;
        }

        mParts[mCount++] = fragment;
        if(mCount < mParts.length)
        {
            return null;
        }

        CorrectedBinaryMessage message = new CorrectedBinaryMessage(72);
        for(int i = 0; i < mParts.length; i++)
        {
            message.load(i * 18, mParts[i].getFragment());
        }
        reset();
        NXDNMessageType type = NXDNMessageType.getTraffic(message, fragment.getLICH());
        return NXDNMessageFactory.get(type, message, fragment.getTimestamp(), fragment.getRAN(), fragment.getLICH());
    }

    private boolean continuesSuperframe(SACCHFragment fragment)
    {
        SACCHFragment first = mParts[0];
        // Allow different voice/FACCH1 layouts and timestamp jitter within one superframe.
        return fragment.getRAN() == first.getRAN() &&
            fragment.getLICH().getRFChannel() == first.getLICH().getRFChannel() &&
            fragment.getLICH().getDirection() == first.getLICH().getDirection() &&
            fragment.getTimestamp() >= mParts[mCount - 1].getTimestamp() &&
            fragment.getTimestamp() - first.getTimestamp() < mSuperframeMillis;
    }

    public void reset()
    {
        Arrays.fill(mParts, null);
        mCount = 0;
    }
}
