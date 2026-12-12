package io.github.dsheirer.module.decode.nxdn.layer2;

import static org.junit.jupiter.api.Assertions.*;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.nxdn.DecodeConfigNXDN;
import io.github.dsheirer.module.decode.nxdn.NXDNMessageProcessor;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNLayer3Message;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNMessageType;
import io.github.dsheirer.module.decode.nxdn.layer3.broadcast.Idle;
import io.github.dsheirer.module.decode.nxdn.layer3.call.VoiceCall;
import io.github.dsheirer.module.decode.nxdn.layer3.type.Structure;
import io.github.dsheirer.module.decode.nxdn.layer3.type.TransmissionMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SACCHAssemblerTest
{
    private static final LICH VOICE = LICH.RDCH_OUTBOUND_SUPER_VOICE_VOICE;
    private static final LICH SINGLE = LICH.RDCH_OUTBOUND_SINGLE_FACCH1_FACCH1;
    private final List<NXDNLayer3Message> messages = new ArrayList<>();

    private NXDNMessageProcessor receiver(TransmissionMode mode)
    {
        var config = new DecodeConfigNXDN();
        config.setTransmissionMode(mode);
        var processor = new NXDNMessageProcessor(config);
        processor.setMessageListener(message -> {
            if(message instanceof NXDNLayer3Message layer3) messages.add(layer3);
        });
        return processor;
    }

    private static SACCHFragment part(int number, long time, int ran, LICH lich)
    {
        CorrectedBinaryMessage bits = new CorrectedBinaryMessage(32);
        bits.load(0, 2, 4 - number);
        bits.load(2, 6, ran);
        if(number == 1 || !lich.isSuperFrame()) bits.load(10, 6, 1);
        return new SACCHFragment(bits, time, lich);
    }

    @Test
    void singleSacchCannotCarryVoiceButCanCarryIdle()
    {
        var processor = receiver(TransmissionMode.M4800);
        processor.receive(part(4, 1000, 3, SINGLE));
        assertTrue(messages.isEmpty());
        for(var lich: List.of(SINGLE, LICH.RDCH_INBOUND_SINGLE_FACCH1_FACCH1))
        {
            var idle = part(4, 1080, 3, lich);
            idle.getMessage().load(10, 6, 16);
            processor.receive(idle);
            assertInstanceOf(Idle.class, messages.getLast());
            assertEquals(lich, messages.getLast().getLICH());
        }
    }

    @Test
    void shortVoiceHeaderCannotBeMadeValidWithAnOuterChecksum()
    {
        var shortCall = new VoiceCall(new CorrectedBinaryMessage(63), 1000,
            NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL, 3, VOICE);
        shortCall.setValid(true);
        assertFalse(shortCall.isValid());
        var complete = new VoiceCall(new CorrectedBinaryMessage(64), 1000,
            NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL, 3, VOICE);
        assertTrue(complete.isValid());
        complete.setValid(false);
        assertFalse(complete.isValid());
    }

    @Test
    void requiresOneContiguousSequenceWithMatchingRadioContext()
    {
        for(var second: List.of(part(3, 1080, 3, VOICE), part(2, 1080, 4, VOICE),
            part(2, 1080, 3, LICH.RDCH_INBOUND_SUPER_VOICE_VOICE),
            part(2, 1080, 3, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE),
            part(2, 1080, 3, SINGLE), part(2, 990, 3, VOICE)))
        {
            var processor = receiver(TransmissionMode.M4800);
            processor.receive(part(1, 1000, 3, VOICE));
            processor.receive(second);
            processor.receive(part(second.getStructure() == Structure.SACCH_3_OF_4 ? 2 : 3, 1160, 3, VOICE));
            processor.receive(part(4, 1240, 3, VOICE));
            assertTrue(messages.isEmpty(), second::toString);
        }
    }

    @Test
    void resetCannotJoinFragmentsAcrossReceptions()
    {
        var processor = receiver(TransmissionMode.M4800);
        processor.receive(part(1, 1000, 3, VOICE));
        processor.receive(part(2, 1080, 3, VOICE));
        processor.reset();
        processor.receive(part(3, 1160, 3, VOICE));
        processor.receive(part(4, 1240, 3, VOICE));
        assertTrue(messages.isEmpty());
    }

    @Test
    void invalidFragmentBreaksContinuityEvenIfAReplacementFollows()
    {
        var processor = receiver(TransmissionMode.M4800);
        processor.receive(part(1, 1000, 3, VOICE));
        var bad = part(2, 1080, 3, VOICE);
        bad.setValid(false);
        processor.receive(bad);
        processor.receive(part(2, 1090, 3, VOICE));
        processor.receive(part(3, 1160, 3, VOICE));
        processor.receive(part(4, 1240, 3, VOICE));
        assertTrue(messages.isEmpty());
    }

    @Test
    void discardsStalePartsAndRecoversWithFreshHeaderAtBothRates()
    {
        for(var mode: List.of(TransmissionMode.M4800, TransmissionMode.M9600))
        {
            messages.clear();
            int period = mode == TransmissionMode.M4800 ? 80 : 40;
            var processor = receiver(mode);
            processor.receive(part(1, 1000, 3, VOICE));
            for(int i = 2; i <= 4; i++) processor.receive(part(i, 1000 + (i + 3) * period, 3, VOICE));
            assertTrue(messages.isEmpty());
            processor.receive(part(1, 2000, 9, VOICE));
            processor.receive(part(2, 2000 + period, 9, VOICE));
            var bits = new CorrectedBinaryMessage(72);
            bits.load(2, 6, 1);
            bits.load(24, 16, 123);
            for(int i = 1; i <= 4; i++)
            {
                var fragment = part(i, 3000 + (i - 1) * period, 0,
                    i % 2 == 0 ? LICH.RDCH_OUTBOUND_SUPER_FACCH1_FACCH1 : VOICE);
                fragment.getMessage().load(8, bits.getSubMessage((i - 1) * 18, i * 18));
                processor.receive(fragment);
            }
            assertEquals(1, messages.size());
            var header = assertInstanceOf(VoiceCall.class, messages.getFirst());
            assertTrue(header.isValid());
            assertEquals(0, header.getRAN());
            assertEquals(123, header.getSource().getValue());
            assertEquals(3000 + 3 * period, header.getTimestamp());
        }
    }
}
