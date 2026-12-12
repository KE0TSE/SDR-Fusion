/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 * *****************************************************************************
 */
package io.github.dsheirer.module.decode.nxdn.layer1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.nxdn.layer2.LICH;
import io.github.dsheirer.module.decode.nxdn.layer2.SACCHFragment;
import io.github.dsheirer.module.decode.nxdn.layer3.call.Audio;
import io.github.dsheirer.module.decode.nxdn.layer3.type.AudioCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrameQualityTest
{
    @Test
    void assignsOneAggregateCarrierForMultiMessageTypeDFrame()
    {
        SACCHFragment scch = message(1_000L, LICH.RTCH_2_OUTBOUND_SINGLE_FACCH1_FACCH1, false, 2);
        SACCHFragment facch = message(1_000L, LICH.RTCH_2_OUTBOUND_SINGLE_FACCH1_FACCH1, true, 3);

        Frame.assignRfFrameQuality(List.of(scch, facch), false);

        assertTrue(scch.isRfFrameQualityCarrier());
        assertFalse(facch.isRfFrameQualityCarrier());
        assertTrue(scch.isRfFrameValid());
        assertEquals(5, scch.getRfFrameCorrectedBitCount());
    }

    @Test
    void assignsSingleRcchMessageAsFrameCarrier()
    {
        SACCHFragment rcch = message(2_000L, LICH.RCCH_OUTBOUND_SINGLE_CAC_NORMAL, false, -1);

        Frame.assignRfFrameQuality(List.of(rcch), false);

        assertTrue(rcch.isRfFrameQualityCarrier());
        assertFalse(rcch.isRfFrameValid());
        assertEquals(0, rcch.getRfFrameCorrectedBitCount());
    }

    @Test
    void conventionalAudioAloneCannotValidateTheRadioFrame()
    {
        LICH lich = LICH.RDCH_OUTBOUND_SUPER_VOICE_FACCH1;
        SACCHFragment sacch = message(1000, lich, false, 1);
        Audio audio = new Audio(AudioCodec.HALF_RATE, List.of(new byte[9]), 1000, 0, lich);
        audio.setSACCHFragment(sacch);
        Frame.assignRfFrameQuality(List.of(sacch, audio), true);
        assertFalse(sacch.isRfFrameValid());
        Frame.assignRfFrameQuality(List.of(sacch, audio, message(1000, lich, true, 2)), true);
        assertTrue(sacch.isRfFrameValid());
        Frame.assignRfFrameQuality(List.of(sacch, audio), false);
        assertTrue(sacch.isRfFrameValid());
    }

    private static SACCHFragment message(long timestamp, LICH lich, boolean valid, int correctedBits)
    {
        CorrectedBinaryMessage bits = new CorrectedBinaryMessage(26);
        bits.setCorrectedBitCount(correctedBits);
        SACCHFragment message = new SACCHFragment(bits, timestamp, lich);
        message.setValid(valid);
        return message;
    }
}
