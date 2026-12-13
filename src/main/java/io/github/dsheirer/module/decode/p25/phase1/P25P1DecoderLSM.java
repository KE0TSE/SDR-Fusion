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

import com.google.common.eventbus.Subscribe;
import io.github.dsheirer.channel.state.DecoderStateEvent;
import io.github.dsheirer.channel.state.IDecoderStateEventProvider;
import io.github.dsheirer.dsp.filter.FilterFactory;
import io.github.dsheirer.dsp.filter.decimate.DecimationFilterFactory;
import io.github.dsheirer.dsp.filter.decimate.IRealDecimationFilter;
import io.github.dsheirer.dsp.filter.fir.real.IRealFilter;
import io.github.dsheirer.dsp.squelch.PowerMonitor;
import io.github.dsheirer.module.decode.DecoderType;
import io.github.dsheirer.module.decode.FeedbackDecoder;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.sample.buffer.IByteBufferProvider;
import io.github.dsheirer.sample.complex.ComplexSamples;
import io.github.dsheirer.sample.complex.IComplexSamplesListener;
import io.github.dsheirer.source.ISourceEventListener;
import io.github.dsheirer.source.SourceEvent;
import java.nio.ByteBuffer;

/**
 * APCO25 Phase 1 Linear Simulcast Modulation (LSM) decoder.  Decimates incoming sample buffers to 4-8 samples per
 * symbol.  Employs a flat baseband (channel) filter without a matched (root raised cosine) filter since the differential
 * demodulator is a limiter-discriminator receiver where narrowing the bandwidth ahead of the discriminator distorts the
 * phase trajectory and degrades performance (see BASEBAND_FILTER_PASS_BAND).  The differential demodulator
 * (mDemodulator) removes the coarse carrier offset and differentially demodulates the filtered complex baseband (I/Q)
 * sample stream into the phase change across each symbol period, in the same radians per sample domain as the C4FM
 * decoder.  This allows the LSM decoder to share the C4FM symbol processor (mSymbolProcessor) that performs sync
 * detection, timing correction, equalization and balance (PLL) residual mistune correction.  Message framer performs
 * message framing and message creation, using the demodulator's soft symbol reliabilities to weight soft decision
 * decoding.  A registered message listener receives the detected and framed messages.
 *
 * As a child of the FeedbackDecoder, this decoder provides periodic PLL measurements to the tuner for automatic PPM
 * correction.  It also provides a stream of demodulated soft symbols (in radians) for display to the user.
 */
public class P25P1DecoderLSM extends FeedbackDecoder implements IByteBufferProvider, IComplexSamplesListener, ISourceEventListener,
    Listener<ComplexSamples>, IDecoderStateEventProvider
{
    //Upstream testing found that a 7250 Hz pass band passes adjacent channel
    //interference and a matched (4800 baud root raised cosine) filter increases symbol errors.  Without injected noise,
    //flat pass bands from 4800 to 5600 Hz perform best, while narrower pass bands perform better with injected noise.
    //A 4400 Hz pass band balances both: relative to 5200 Hz, 0.3% fewer valid messages without injected noise and
    //25-50% more valid messages at 3-0 dB carrier to noise.
    private static final double BASEBAND_FILTER_PASS_BAND = 4400.0; //Hertz
    private static final double BASEBAND_FILTER_STOP_BAND = 5600.0; //Hertz
    private static final int SYMBOL_RATE = 4800;

    private final P25P1SymbolProcessorLSM mSymbolProcessor;
    private final P25P1DifferentialDemodulatorLSM mDemodulator = new P25P1DifferentialDemodulatorLSM();
    private final P25P1MessageFramer mMessageFramer = new P25P1MessageFramer();
    private final P25P1MessageProcessor mMessageProcessor;
    private final PowerMonitor mPowerMonitor = new PowerMonitor();
    private IRealDecimationFilter mDecimationFilterI;
    private IRealDecimationFilter mDecimationFilterQ;
    private IRealFilter mBasebandFilterI;
    private IRealFilter mBasebandFilterQ;

    @Override
    public DecoderType getDecoderType()
    {
        return DecoderType.P25_PHASE1;
    }

    public P25P1DecoderLSM(double initialSampleRate)
    {
        this(initialSampleRate, false);
    }

    public P25P1DecoderLSM(double initialSampleRate, boolean controlNACGuardEnabled)
    {
        mMessageProcessor = new P25P1MessageProcessor(controlNACGuardEnabled);
        mMessageProcessor.setMessageListener(getMessageListener());
        mMessageFramer.setRequireValidNID(controlNACGuardEnabled);
        mSymbolProcessor = new P25P1SymbolProcessorLSM(this, mMessageFramer);
        setSampleRate(initialSampleRate);
    }

    /**
     * Pins a dynamically allocated traffic decoder to the NAC from its controlling channel before samples arrive.
     */
    @Subscribe
    public void process(P25P1NACPreloadDataContent preloadData)
    {
        if(preloadData != null && preloadData.hasData())
        {
            mMessageFramer.setExpectedNAC(preloadData.getNAC());
        }
    }

    @Override
    public String getProtocolDescription()
    {
        return "P25 Phase 1 LSM";
    }

    /**
     * Sets the sample rate and configures internal components.
     * @param sampleRate of the channel to decode
     */
    public void setSampleRate(double sampleRate)
    {
        if(!Double.isFinite(sampleRate) || sampleRate <= SYMBOL_RATE * 2)
        {
            throw new IllegalArgumentException("Sample rate [" + sampleRate + "] must be >9600 (2 * " +
                    SYMBOL_RATE + " symbol rate)");
        }

        int decimation = 1;

        //Identify decimation that gets as close to 4.0 Samples Per Symbol as possible (4800 x 4.0 = 19.2 kHz)
        while((sampleRate / decimation) >= 38400)
        {
            decimation *= 2;
        }

        mDecimationFilterI = DecimationFilterFactory.getRealDecimationFilter(decimation);
        mDecimationFilterQ = DecimationFilterFactory.getRealDecimationFilter(decimation);

        float decimatedSampleRate = (float)sampleRate / decimation;

        //Set the decimated sample rate to use for PLL error reporting.
        setDecimatedSampleRate(decimatedSampleRate);

        mPowerMonitor.setSampleRate((int)decimatedSampleRate);

        float[] basebandTaps = FilterFactory.getRemezLowPass(decimatedSampleRate, BASEBAND_FILTER_PASS_BAND,
                BASEBAND_FILTER_STOP_BAND);
        mBasebandFilterI = FilterFactory.getRealFilter(basebandTaps.clone());
        mBasebandFilterQ = FilterFactory.getRealFilter(basebandTaps);
        float samplesPerSymbol = decimatedSampleRate / (float)SYMBOL_RATE;

        mDemodulator.setSamplesPerSymbol(samplesPerSymbol);
        mSymbolProcessor.setSamplesPerSymbol(samplesPerSymbol);

        mMessageFramer.setListener(mMessageProcessor);
    }

    /**
     * Primary method for processing incoming complex sample buffers
     * @param samples containing channelized complex samples
     */
    @Override
    public void receive(ComplexSamples samples)
    {
        //Update the message framer with the timestamp from the incoming sample buffer.
        mMessageFramer.setTimestamp(samples.timestamp());

        float[] i = samples.i();
        float[] q = samples.q();

        i = mDecimationFilterI.decimateReal(i);
        q = mDecimationFilterQ.decimateReal(q);

        mPowerMonitor.process(i, q);
        i = mBasebandFilterI.filter(i);
        q = mBasebandFilterQ.filter(q);

        //Differential demodulation: phase change across each symbol period (radians per sample)
        float[] demodulated = mDemodulator.demodulate(i, q, mSymbolProcessor.isSynchronized());

        //Process demodulated samples into symbols and apply message sync detection and framing.  The soft symbol
        //reliabilities weight the soft decision decoding.
        mSymbolProcessor.process(demodulated, mDemodulator.getReliabilities());
    }

    /**
     * Includes the coarse carrier offset that the differential demodulator removes ahead of the symbol processor,
     * since the symbol processor's PLL error only represents the residual offset.  The symbol processor invokes this
     * method when the message framer decodes a valid NID, which also verifies the demodulator's carrier offset range.
     * @param pllError residual carrier offset (radians per sample) from the symbol processor
     */
    @Override
    public void processSamplePLLError(float pllError)
    {
        mDemodulator.offsetVerified();
        super.processSamplePLLError(pllError - mDemodulator.getFrequencyOffset());
    }

    /**
     * Implements the IByteBufferProvider interface - delegates to the symbol processor
     */
    @Override
    public void setBufferListener(Listener<ByteBuffer> listener)
    {
        mSymbolProcessor.setBufferListener(listener);
    }

    /**
     * Implements the IByteBufferProvider interface - delegates to the symbol processor
     */
    @Override
    public void removeBufferListener(Listener<ByteBuffer> listener)
    {
        mSymbolProcessor.setBufferListener(null);
    }

    /**
     * Implements the IByteBufferProvider interface - delegates to the symbol processor
     */
    @Override
    public boolean hasBufferListeners()
    {
        return mSymbolProcessor.hasBufferListener();
    }

    @Override
    public Listener<SourceEvent> getSourceEventListener()
    {
        return this::process;
    }

    /**
     * Sets the source event listener to receive source events from this decoder.
     */
    @Override
    public void setSourceEventListener(Listener<SourceEvent> listener)
    {
        super.setSourceEventListener(listener);
        mPowerMonitor.setSourceEventListener(listener);
    }

    @Override
    public void removeSourceEventListener()
    {
        super.removeSourceEventListener();
        mPowerMonitor.setSourceEventListener(null);
    }

    @Override
    public void start()
    {
        super.start();
        mMessageFramer.start();
    }

    @Override
    public void stop()
    {
        mSymbolProcessor.flushBitstream();
        super.stop();
        mMessageFramer.stop();
    }

    /**
     * Process source events
     */
    private void process(SourceEvent sourceEvent)
    {
        switch(sourceEvent.getEvent())
        {
            case NOTIFICATION_FREQUENCY_CHANGE:
                reset();
                break;
            case NOTIFICATION_FREQUENCY_CORRECTION_CHANGE:
                //The estimator and balance track small tuner corrections. Resetting would force a new
                //ambiguity search when the offset exceeds the +/- 600 Hz fourth power estimator range.
                break;
            case NOTIFICATION_SAMPLE_RATE_CHANGE:
                setSampleRate(sourceEvent.getValue().doubleValue());
                break;
            default:
                break;
        }
    }

    @Override
    public void reset()
    {
        mMessageFramer.resetForSourceFrequencyChange();
        mSymbolProcessor.resetBalance();
        mDemodulator.reset();
        mMessageProcessor.resetForSourceFrequencyChange();
    }

    @Override
    public void setDecoderStateListener(Listener<DecoderStateEvent> listener)
    {
        mMessageProcessor.setDecoderStateListener(listener);
    }

    @Override
    public void removeDecoderStateListener()
    {
        mMessageProcessor.removeDecoderStateListener();
    }

    @Override
    public Listener<ComplexSamples> getComplexSamplesListener()
    {
        return this;
    }
}
