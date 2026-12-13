package io.github.dsheirer.module.decode.p25.phase1;

import io.github.dsheirer.dsp.c4fm.C4FMMessageFramer;
import io.github.dsheirer.dsp.symbol.Dibit;
import io.github.dsheirer.module.decode.DecoderType;
import io.github.dsheirer.module.decode.FeedbackDecoder;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class P25P1SymbolProcessorLSMBufferTest
{
    @Test
    void shrinkingAndGrowingBuffersPreserveSymbolsWeightsAndBitstream()
    {
        float[] i = new float[4096];
        float[] q = new float[i.length];

        for(int x = 0; x < i.length; x++)
        {
            double phase = 0.09 * x + 0.8 * Math.sin(0.07 * x);
            double amplitude = 0.8 + 0.2 * Math.cos(0.03 * x);
            i[x] = (float)(amplitude * Math.cos(phase));
            q[x] = (float)(amplitude * Math.sin(phase));
        }

        Stream expected = new Stream();
        expected.process(i, q);
        expected.processor.flushBitstream();
        Stream actual = new Stream();
        int offset = 0;

        for(int length: new int[]{1, 1023, 512, 0, 1, 17, 1024, 1518})
        {
            actual.process(Arrays.copyOfRange(i, offset, offset + length), Arrays.copyOfRange(q, offset, offset + length));
            offset += length;
        }

        assertEquals(i.length, offset);
        assertFalse(actual.symbols.isEmpty());
        assertEquals(expected.symbols, actual.symbols);
        assertEquals(actual.symbols.size(), actual.weights.size());
        assertTrue(actual.weights.stream().anyMatch(weight -> weight > 0));
        assertEquals(expected.weights, actual.weights);
        //Less than a full recorder buffer. The final complete bytes must be delivered before teardown.
        assertEquals(0, actual.recording.size());
        actual.processor.flushBitstream();
        assertEquals(actual.symbols.size() / 4, actual.recording.size());
        assertArrayEquals(expected.recording.toByteArray(), actual.recording.toByteArray());
    }

    @Test
    void frequencyChangeDiscardsPreviousTimingAndReliabilityHistory()
    {
        Stream reused = new Stream();
        float[] samples = new float[733];
        Arrays.fill(samples, 0.15f);
        reused.processor.process(samples, samples);
        reused.processor.resetBalance();
        reused.symbols.clear();
        reused.weights.clear();

        Stream fresh = new Stream();
        float[] quiet = new float[1024];
        reused.processor.process(quiet, quiet);
        fresh.processor.process(quiet, quiet);
        assertEquals(fresh.symbols, reused.symbols);
        assertEquals(fresh.weights, reused.weights);
    }

    private static class Stream extends C4FMMessageFramer
    {
        private static final float SAMPLES_PER_SYMBOL = 25000.0f / 4800;
        private final P25P1DifferentialDemodulatorLSM demodulator = new P25P1DifferentialDemodulatorLSM();
        private final P25P1SymbolProcessorLSM processor;
        private final List<Float> symbols = new ArrayList<>();
        private final List<Float> weights = new ArrayList<>();
        private final ByteArrayOutputStream recording = new ByteArrayOutputStream();

        private Stream()
        {
            FeedbackDecoder feedback = new FeedbackDecoder()
            {
                @Override
                public String getProtocolDescription()
                {
                    return "P25 LSM test";
                }

                @Override
                public DecoderType getDecoderType()
                {
                    return DecoderType.P25_PHASE1;
                }
            };
            feedback.addSymbolObserver(symbols::add);
            demodulator.setSamplesPerSymbol(SAMPLES_PER_SYMBOL);
            processor = new P25P1SymbolProcessorLSM(feedback, this);
            processor.setSamplesPerSymbol(SAMPLES_PER_SYMBOL);
            processor.setBufferListener(buffer -> recording.write(buffer.array(), buffer.position(), buffer.remaining()));
        }

        private void process(float[] i, float[] q)
        {
            float[] samples = demodulator.demodulate(i, q, processor.isSynchronized());
            processor.process(samples, demodulator.getReliabilities());
        }

        @Override
        public boolean process(Dibit dibit, float symbol, float reliability)
        {
            weights.add(reliability);
            return false;
        }

        @Override
        public boolean process(Dibit dibit)
        {
            throw new AssertionError("Dropped reliability");
        }

        @Override
        public void syncDetected()
        {
        }
    }
}
