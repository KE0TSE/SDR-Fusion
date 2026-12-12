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

package io.github.dsheirer.module.decode.nxdn.layer3.call;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.module.decode.nxdn.NXDNMessage;
import io.github.dsheirer.module.decode.nxdn.layer2.LICH;
import io.github.dsheirer.module.decode.nxdn.layer2.SACCHFragment;
import io.github.dsheirer.module.decode.nxdn.layer3.type.AudioCodec;
import io.github.dsheirer.util.ByteUtil;
import java.util.Collections;
import java.util.List;

/**
 * NXDN audio frame data
 */
public class Audio extends NXDNMessage
{
    private final AudioCodec mAudioCodec;
    private final List<byte[]> mAudioFrames;
    private SACCHFragment mSACCHFragment;

    /**
     * Constructs an instance
     *
     * @param audioCodec code used for the channel
     * @param frames of raw AMBE audio
     * @param timestamp for the message
     * @param ran from the SR field
     * @param lich from the SR field
     */
    public Audio(AudioCodec audioCodec, List<byte[]> frames, long timestamp, int ran, LICH lich)
    {
        super(new CorrectedBinaryMessage(0), timestamp, ran, lich);
        mAudioCodec = audioCodec;
        mAudioFrames = frames;

        // Golay(23,12) is a perfect code. Every complete word is correctable, including random input.
        // Check payload shape here. NXDNMessageProcessor qualifies conventional voice from signaling.
        int frameBytes = audioCodec == AudioCodec.HALF_RATE ? 9 : 18;
        setValid(!frames.isEmpty());
        for(byte[] frame: frames)
        {
            if(frame == null || frame.length != frameBytes)
            {
                setValid(false);
                break;
            }
        }
    }

    /**
     * Optional SACCH fragment
     */
    public SACCHFragment getSACCHFragment()
    {
        return mSACCHFragment;
    }

    /**
     * Indicates if this audio has an optional SACCH fragment
     */
    public boolean hasSACCHFragment()
    {
        return mSACCHFragment != null;
    }

    /**
     * Sets the optional SACCH fragment
     */
    public void setSACCHFragment(SACCHFragment fragment)
    {
        mSACCHFragment = fragment;
    }

    public boolean hasValidSACCH()
    {
        return mSACCHFragment != null && mSACCHFragment.isValid();
    }

    // RAN belongs to the SACCH. A damaged fragment cannot identify a different transmitter.
    @Override
    public boolean hasRAN()
    {
        return super.hasRAN() && (!hasSACCHFragment() || hasValidSACCH());
    }

    @Override
    protected String getInvalidPrefix()
    {
        return "[UNCONFIRMED] ";
    }

    @Override
    public String toString()
    {
        StringBuilder sb = getMessageBuilder().append("AUDIO FRAMES");

        for(byte[] frame: mAudioFrames)
        {
            sb.append(" ").append(ByteUtil.toHexString(frame));
        }

        return sb.toString();
    }

    /**
     * Audio frame data
     */
    public List<byte[]> getAudioFrames()
    {
        return mAudioFrames;
    }

    /**
     * AMBE+ audio codec format
     * @return full or half rate
     */
    public AudioCodec getAudioCodec()
    {
        return mAudioCodec;
    }

    @Override
    public List<Identifier> getIdentifiers()
    {
        return Collections.emptyList();
    }
}
