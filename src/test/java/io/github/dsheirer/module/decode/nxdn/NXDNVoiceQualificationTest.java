package io.github.dsheirer.module.decode.nxdn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.channel.state.DecoderStateEvent;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.dsp.symbol.Dibit;
import io.github.dsheirer.message.SyncLossMessage;
import io.github.dsheirer.module.decode.nxdn.layer2.LICH;
import io.github.dsheirer.module.decode.nxdn.layer2.SACCHFragment;
import io.github.dsheirer.module.decode.nxdn.layer2.Scrambler;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNMessageType;
import io.github.dsheirer.module.decode.nxdn.layer3.call.Audio;
import io.github.dsheirer.module.decode.nxdn.layer3.call.TransmissionRelease;
import io.github.dsheirer.module.decode.nxdn.layer3.call.VoiceCall;
import io.github.dsheirer.module.decode.nxdn.layer3.type.AudioCodec;
import io.github.dsheirer.module.decode.nxdn.layer3.type.TransmissionMode;
import io.github.dsheirer.protocol.Protocol;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NXDNVoiceQualificationTest
{
    private static final LICH VOICE = LICH.RDCH_OUTBOUND_SUPER_VOICE_VOICE;
    private final List<Audio> received = new ArrayList<>();

    private NXDNMessageProcessor processor(NXDNChannelMode mode, TransmissionMode rate)
    {
        DecodeConfigNXDN config = new DecodeConfigNXDN();
        config.setChannelMode(mode);
        config.setTransmissionMode(rate);
        NXDNMessageProcessor processor = new NXDNMessageProcessor(config);
        processor.setMessageListener(message -> {
            if(message instanceof Audio audio) received.add(audio);
        });
        return processor;
    }

    private static Audio audio(long time, int ran, boolean valid)
    {
        CorrectedBinaryMessage bits = new CorrectedBinaryMessage(32);
        bits.load(2, 6, ran);
        SACCHFragment fragment = new SACCHFragment(bits, time, VOICE);
        fragment.setValid(valid);
        Audio audio = new Audio(AudioCodec.HALF_RATE, List.of(new byte[9]), time, ran, VOICE);
        audio.setSACCHFragment(fragment);
        return audio;
    }

    private static VoiceCall header(long time)
    {
        return new VoiceCall(new CorrectedBinaryMessage(80), time, NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL,
            3, LICH.RDCH_OUTBOUND_SINGLE_FACCH1_FACCH1);
    }

    @Test
    void aVoiceShapedFrameWithFailedSignalingDoesNotSteerTracking()
    {
        for(TransmissionMode mode: List.of(TransmissionMode.M4800, TransmissionMode.M9600))
        {
            received.clear();
            var processor = processor(NXDNChannelMode.CONVENTIONAL, mode);
            var framer = new NXDNMessageFramer(processor, mode, true);
            // Voice-only RDCH LICH with even parity. All-zero SACCH decodes to a failed CRC.
            var bits = new CorrectedBinaryMessage(364);
            for(int i = 0; i < 7; i++)
            {
                bits.set(i * 2, (VOICE.getValue() & (0x40 >> i)) != 0);
            }
            bits.xor(Scrambler.generate(bits.size()));
            framer.syncDetected();
            for(int i = 0; i < bits.size(); i += 2)
            {
                assertFalse(framer.process(Dibit.fromValue(bits.getInt(i, i + 1))));
            }
            assertEquals(1, received.size());
            Audio audio = received.getFirst();
            assertFalse(audio.getSACCHFragment().isValid());
            assertFalse(audio.getSACCHFragment().isRfFrameValid());
            assertFalse(audio.isValid());
        }
    }

    @Test
    void isolatedAudioIsDiagnosticOnly()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        Channel channel = new Channel("Conventional", Channel.ChannelType.STANDARD);
        DecodeConfigNXDN config = new DecodeConfigNXDN();
        config.setChannelMode(NXDNChannelMode.CONVENTIONAL);
        channel.setDecodeConfiguration(config);
        NXDNDecoderState state = new NXDNDecoderState(channel, null);
        List<DecoderStateEvent> events = new ArrayList<>();
        state.setDecoderStateListener(events::add);
        processor.receive(audio(1000, 58, false));
        processor.receive(audio(24000, 44, false));
        processor.receive(audio(40000, 31, false));
        assertEquals(3, received.size());
        for(Audio audio: received)
        {
            state.receive(audio);
            assertFalse(audio.isValid());
            assertTrue(audio.toString().contains("UNCONFIRMED"));
            assertFalse(audio.hasRAN());
        }
        assertTrue(events.isEmpty());
        processor.receive(header(41000));
        processor.receive(audio(41080, 3, true));
        state.receive(received.getLast());
        assertEquals(DecoderStateEvent.Event.CONTINUATION, events.getFirst().getEvent());
    }

    @Test
    void lateEntryKeepsFirstGoodAudioAndToleratesLostSignalingWithoutRefreshingIt()
    {
        for(TransmissionMode mode: List.of(TransmissionMode.M4800, TransmissionMode.M9600))
        {
            received.clear();
            var processor = processor(NXDNChannelMode.CONVENTIONAL, mode);
            int frame = mode == TransmissionMode.M4800 ? 80 : 40;
            Audio first = audio(1000, 3, true);
            processor.receive(first);
            assertTrue(received.isEmpty());
            Audio next = audio(1000 + 2 * frame, 3, true);
            processor.receive(next);
            assertEquals(List.of(first, next), received);
            assertTrue(received.stream().allMatch(Audio::isValid));
            processor.receive(audio(1000 + 3 * frame, 55, false));
            assertTrue(received.getLast().isValid());
            assertFalse(received.getLast().hasRAN());
            processor.receive(audio(1000 + 7 * frame, 55, false));
            assertFalse(received.getLast().isValid());
        }
    }

    @Test
    void goodHeaderAdmitsWeakVoiceImmediatelyButReleaseAndSyncLossClearConfidence()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.receive(header(1000));
        processor.receive(audio(1080, 9, false));
        assertTrue(received.getLast().isValid());
        processor.receive(new TransmissionRelease(new CorrectedBinaryMessage(80), 1160,
            NXDNMessageType.TRAFFIC_OUT_08_CC_TRANSMISSION_RELEASE, 3, VOICE));
        processor.receive(audio(1240, 9, false));
        assertFalse(received.getLast().isValid());
        processor.receive(header(1320));
        processor.receive(new SyncLossMessage(1400, 4800, Protocol.NXDN));
        processor.receive(audio(1480, 3, false));
        assertFalse(received.getLast().isValid());
    }

    @Test
    void differentRanOrReceptionCannotSupplyTheSecondObservation()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.receive(audio(1000, 0, true));
        processor.receive(audio(1080, 3, true));
        processor.reset();
        processor.receive(audio(1160, 3, true));
        processor.receive(audio(1240, 3, false));
        assertTrue(received.stream().noneMatch(Audio::isValid));
    }

    @Test
    void delayedDuplicateOrUnrelatedObservationsCannotEstablishVoice()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.receive(audio(1000, 3, true));
        processor.receive(audio(1000, 3, true));
        processor.receive(audio(1321, 3, true));
        processor.receive(audio(1401, 4, true));
        processor.receive(new SyncLossMessage(1500, 4800, Protocol.NXDN));
        assertEquals(4, received.size());
        assertTrue(received.stream().noneMatch(Audio::isValid));
    }

    @Test
    void onlyAPeriodicHeaderCanRecoverPendingLateEntryAudio()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.receive(audio(1000, 3, true));
        processor.receive(new VoiceCall(new CorrectedBinaryMessage(72), 1080,
            NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL, 3, VOICE));
        assertTrue(received.getFirst().isValid());
        processor.reset();
        processor.receive(audio(2000, 3, true));
        processor.receive(header(2080));
        assertFalse(received.getLast().isValid());
    }

    @Test
    void invalidOrTruncatedHeaderCannotQualifyVoice()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        VoiceCall failed = header(1000);
        failed.setValid(false);
        processor.receive(failed);
        processor.receive(audio(1080, 3, false));
        processor.receive(new VoiceCall(new CorrectedBinaryMessage(18), 1160,
            NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL, 3, VOICE));
        processor.receive(audio(1240, 3, false));
        assertEquals(2, received.size());
        assertTrue(received.stream().noneMatch(Audio::isValid));
    }

    @Test
    void resetDuringPendingDispatchDropsTheOldReception()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.setMessageListener(message -> {
            if(message instanceof Audio audio)
            {
                received.add(audio);
                processor.reset();
            }
        });
        processor.receive(audio(1000, 3, true));
        processor.receive(audio(1080, 3, true));
        assertEquals(1, received.size());
        processor.receive(audio(1160, 3, false));
        assertFalse(received.getLast().isValid());
    }

    @Test
    void syncLossFromOldReceptionCannotResetNewHeaderDuringDispatch()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.setMessageListener(message -> {
            if(message instanceof Audio audio)
            {
                received.add(audio);
                if(received.size() == 1)
                {
                    processor.reset();
                    processor.receive(header(2000));
                }
            }
        });
        processor.receive(audio(1000, 3, true));
        processor.receive(new SyncLossMessage(1100, 4800, Protocol.NXDN));
        processor.receive(audio(2080, 3, false));
        assertEquals(2, received.size());
        assertFalse(received.getFirst().isValid());
        assertTrue(received.getLast().isValid());
    }

    @Test
    void invalidPayloadCannotPiggybackOnAValidHeader()
    {
        var processor = processor(NXDNChannelMode.CONVENTIONAL, TransmissionMode.M4800);
        processor.receive(header(1000));
        processor.receive(new Audio(AudioCodec.HALF_RATE, List.of(), 1080, 3, VOICE));
        processor.receive(new Audio(AudioCodec.HALF_RATE, List.of(new byte[9], new byte[8]), 1160, 3, VOICE));
        assertEquals(2, received.size());
        assertTrue(received.stream().noneMatch(Audio::isValid));
    }

    @Test
    void trunkedTrafficKeepsItsOwnAdmission()
    {
        var processor = processor(NXDNChannelMode.TRUNKED, TransmissionMode.M4800);
        processor.receive(audio(1000, 3, false));
        assertTrue(received.getFirst().isValid());
    }
}
