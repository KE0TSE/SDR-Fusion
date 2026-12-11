/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * *****************************************************************************
 */

package io.github.dsheirer.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.audio.codec.mbe.AsyncMbeRecorder;
import io.github.dsheirer.audio.codec.mbe.MBECallSequenceRecorder;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.module.Module;
import io.github.dsheirer.module.decode.DecoderType;
import io.github.dsheirer.module.decode.config.DecodeConfiguration;
import io.github.dsheirer.module.decode.dmr.DecodeConfigDMR;
import io.github.dsheirer.module.decode.dmr.audio.DMRCallSequenceRecorder;
import io.github.dsheirer.module.decode.nbfm.DecodeConfigNBFM;
import io.github.dsheirer.module.decode.nxdn.DecodeConfigNXDN;
import io.github.dsheirer.module.decode.nxdn.audio.NXDNCallSequenceRecorder;
import io.github.dsheirer.module.decode.p25.audio.P25P1CallSequenceRecorder;
import io.github.dsheirer.module.decode.p25.audio.P25P2CallSequenceRecorder;
import io.github.dsheirer.module.decode.p25.phase1.DecodeConfigP25Phase1;
import io.github.dsheirer.module.decode.p25.phase2.DecodeConfigP25Phase2;
import io.github.dsheirer.preference.UserPreferences;
import io.github.dsheirer.preference.directory.DirectoryPreference;
import io.github.dsheirer.record.binary.BinaryRecorder;
import io.github.dsheirer.record.config.RecordConfiguration;
import io.github.dsheirer.record.wave.ComplexSamplesWaveRecorder;
import io.github.dsheirer.source.config.SourceConfigNone;
import io.github.dsheirer.source.config.SourceConfigRecording;
import io.github.dsheirer.source.config.SourceConfigRemote;
import io.github.dsheirer.source.config.SourceConfigTuner;
import io.github.dsheirer.source.config.SourceConfigTunerMultipleFrequency;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecorderFactoryRoleSelectionTest
{
    private static final long FREQUENCY = 451_012_500L;

    @TempDir
    Path mTemporaryDirectory;

    @Test
    void standardChannelSelectsAllStandardRecorderKinds()
    {
        List<Module> modules = RecorderFactory.getRecorders(preferences(), channel(Channel.ChannelType.STANDARD,
            RecorderType.BASEBAND, RecorderType.DEMODULATED_BIT_STREAM, RecorderType.MBE_CALL_SEQUENCE));

        assertEquals(3, modules.size());
        assertInstanceOf(ComplexSamplesWaveRecorder.class, modules.get(0));
        assertInstanceOf(BinaryRecorder.class, modules.get(1));
        assertInstanceOf(io.github.dsheirer.audio.codec.mbe.AsyncMbeRecorder.class, modules.get(2));
    }

    @Test
    void trafficChannelSelectsAllTrafficRecorderKinds()
    {
        List<Module> modules = RecorderFactory.getRecorders(preferences(), channel(Channel.ChannelType.TRAFFIC,
            RecorderType.TRAFFIC_BASEBAND, RecorderType.TRAFFIC_DEMODULATED_BIT_STREAM,
            RecorderType.TRAFFIC_MBE_CALL_SEQUENCE));

        assertEquals(3, modules.size());
        assertInstanceOf(ComplexSamplesWaveRecorder.class, modules.get(0));
        assertInstanceOf(BinaryRecorder.class, modules.get(1));
        assertInstanceOf(io.github.dsheirer.audio.codec.mbe.AsyncMbeRecorder.class, modules.get(2));
    }

    @Test
    void standardChannelRejectsTrafficRecorderSettings()
    {
        List<Module> modules = RecorderFactory.getRecorders(preferences(), channel(Channel.ChannelType.STANDARD,
            RecorderType.TRAFFIC_BASEBAND, RecorderType.TRAFFIC_DEMODULATED_BIT_STREAM,
            RecorderType.TRAFFIC_MBE_CALL_SEQUENCE));

        assertTrue(modules.isEmpty());
    }

    @Test
    void trafficChannelRejectsStandardRecorderSettings()
    {
        List<Module> modules = RecorderFactory.getRecorders(preferences(), channel(Channel.ChannelType.TRAFFIC,
            RecorderType.BASEBAND, RecorderType.DEMODULATED_BIT_STREAM, RecorderType.MBE_CALL_SEQUENCE));

        assertTrue(modules.isEmpty());
    }

    @Test
    void tunerSourcesSelectTheRoleAppropriateCodecRecorder() throws Exception
    {
        for(CodecCase test: codecSourcesAndRoles())
        {
            RecorderType selection = test.role == Channel.ChannelType.TRAFFIC ?
                RecorderType.TRAFFIC_MBE_CALL_SEQUENCE : RecorderType.MBE_CALL_SEQUENCE;
            Channel channel = codecChannel(test.decoder, test.multiple, test.role, selection);
            List<Module> modules = RecorderFactory.getRecorders(preferences(), channel);

            assertEquals(1, modules.size(), test.toString());
            MBECallSequenceRecorder recorder = codecRecorder(modules.getFirst());
            assertEquals(codecRecorderClass(test.decoder), recorder.getClass(), test.toString());
            var frequency = MBECallSequenceRecorder.class.getDeclaredField("mChannelFrequency");
            frequency.setAccessible(true);
            assertEquals(FREQUENCY, frequency.getLong(recorder), "Use the tuner's selected initial frequency");

            channel.getRecordConfiguration().getRecorders().clear();
            channel.getRecordConfiguration().addRecorder(test.role == Channel.ChannelType.TRAFFIC ?
                RecorderType.MBE_CALL_SEQUENCE : RecorderType.TRAFFIC_MBE_CALL_SEQUENCE);
            assertTrue(RecorderFactory.getRecorders(preferences(), channel).isEmpty(),
                "Adding multiple-frequency sources must preserve the existing recorder role boundary: " + test);
        }
    }

    @Test
    void tunerSourcesInstallAliasSelectedCodecObserversWithoutChannelWideRecording() throws Exception
    {
        for(CodecCase test: codecSourcesAndRoles())
        {
            Channel channel = codecChannel(test.decoder, test.multiple, test.role);
            List<Module> modules = RecorderFactory.getRecorders(preferences(), channel, AliasList.empty("Codec selection"));

            assertEquals(1, modules.size(), test.toString());
            assertEquals(codecRecorderClass(test.decoder), codecRecorder(modules.getFirst()).getClass(), test.toString());
            assertTrue(channel.getRecordConfiguration().getRecorders().isEmpty());
        }
    }

    @Test
    void nonTunerSourcesAndUnsupportedDecodersDoNotAcquireCodecObservers()
    {
        for(var source: List.of(new SourceConfigNone(), new SourceConfigRecording(), new SourceConfigRemote()))
        {
            Channel channel = channel(Channel.ChannelType.STANDARD, RecorderType.MBE_CALL_SEQUENCE);
            channel.setSourceConfiguration(source);
            assertTrue(RecorderFactory.getRecorders(preferences(), channel, AliasList.empty("Codec selection")).isEmpty());
        }
        for(boolean multiple: List.of(false, true))
        {
            Channel channel = codecChannel(DecoderType.DMR, multiple, Channel.ChannelType.STANDARD,
                RecorderType.MBE_CALL_SEQUENCE);
            channel.setDecodeConfiguration(new DecodeConfigNBFM());
            assertTrue(RecorderFactory.getRecorders(preferences(), channel, AliasList.empty("Codec selection")).isEmpty());
        }
    }

    @Test
    void remoteP25ChannelsSelectExactlyOneRoleAppropriateBitstreamRecorderAndPreserveSelections() throws Exception
    {
        List<RecorderType> selected = List.of(RecorderType.BASEBAND, RecorderType.DEMODULATED_BIT_STREAM,
            RecorderType.MBE_CALL_SEQUENCE, RecorderType.TRAFFIC_BASEBAND,
            RecorderType.TRAFFIC_DEMODULATED_BIT_STREAM, RecorderType.TRAFFIC_MBE_CALL_SEQUENCE);
        for(boolean phase2: List.of(false, true))
        {
            for(Channel.ChannelType type: List.of(Channel.ChannelType.STANDARD, Channel.ChannelType.TRAFFIC))
            {
                Channel channel = remoteChannel(type, phase2, selected.toArray(RecorderType[]::new));
                List<Module> modules = RecorderFactory.getRecorders(preferences(), channel);

                assertEquals(1, modules.size(), "Both role settings must not activate two recorders for one chain");
                BinaryRecorder recorder = assertInstanceOf(BinaryRecorder.class, modules.getFirst());
                var frequency = BinaryRecorder.class.getDeclaredField("mFrequency");
                frequency.setAccessible(true);
                assertEquals(FREQUENCY, frequency.getLong(recorder));
                assertEquals(selected, channel.getRecordConfiguration().getRecorders());
            }
        }
    }

    @Test
    void remoteP25ChannelsRejectIQAndMbeRecorderKindsForBothPhasesAndRoles()
    {
        for(boolean phase2: List.of(false, true))
        {
            for(Channel.ChannelType type: List.of(Channel.ChannelType.STANDARD, Channel.ChannelType.TRAFFIC))
            {
                Channel channel = remoteChannel(type, phase2, RecorderType.BASEBAND, RecorderType.TRAFFIC_BASEBAND,
                    RecorderType.MBE_CALL_SEQUENCE, RecorderType.TRAFFIC_MBE_CALL_SEQUENCE);
                assertTrue(RecorderFactory.getRecorders(preferences(), channel).isEmpty());
            }
        }
    }

    @Test
    void remoteP25ChannelsDoNotActivateTheOtherRolesBitstreamRecorder()
    {
        for(boolean phase2: List.of(false, true))
        {
            assertTrue(RecorderFactory.getRecorders(preferences(), remoteChannel(Channel.ChannelType.STANDARD,
                phase2, RecorderType.TRAFFIC_DEMODULATED_BIT_STREAM)).isEmpty());
            assertTrue(RecorderFactory.getRecorders(preferences(), remoteChannel(Channel.ChannelType.TRAFFIC,
                phase2, RecorderType.DEMODULATED_BIT_STREAM)).isEmpty());
        }
    }

    private static Channel remoteChannel(Channel.ChannelType type, boolean phase2, RecorderType... recorderTypes)
    {
        Channel channel = channel(type, recorderTypes);
        channel.setDecodeConfiguration(phase2 ? new DecodeConfigP25Phase2() : new DecodeConfigP25Phase1());
        SourceConfigRemote source = new SourceConfigRemote();
        source.setSenderId("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        source.setFeedId("11111111-2222-4333-8444-555555555555");
        source.setFrequency(FREQUENCY);
        channel.setSourceConfiguration(source);
        return channel;
    }

    private record CodecCase(DecoderType decoder, boolean multiple, Channel.ChannelType role) {}

    private static List<CodecCase> codecSourcesAndRoles()
    {
        return Stream.of(DecoderType.P25_PHASE1, DecoderType.P25_PHASE2, DecoderType.DMR, DecoderType.NXDN)
            .flatMap(decoder -> Stream.of(false, true).flatMap(multiple ->
                Stream.of(Channel.ChannelType.STANDARD, Channel.ChannelType.TRAFFIC)
                    .map(role -> new CodecCase(decoder, multiple, role)))).toList();
    }

    private static Channel codecChannel(DecoderType decoder, boolean multiple, Channel.ChannelType role,
                                        RecorderType... selections)
    {
        Channel channel = channel(role, selections);
        DecodeConfiguration configuration = switch(decoder)
        {
            case P25_PHASE1 -> new DecodeConfigP25Phase1();
            case P25_PHASE2 -> new DecodeConfigP25Phase2();
            case DMR -> new DecodeConfigDMR();
            case NXDN -> new DecodeConfigNXDN();
            default -> throw new IllegalArgumentException("Unsupported test decoder");
        };
        channel.setDecodeConfiguration(configuration);
        if(multiple)
        {
            var source = new SourceConfigTunerMultipleFrequency();
            source.setFrequencies(List.of(FREQUENCY + 12_500L, FREQUENCY));
            source.setPreferredFrequency(FREQUENCY);
            channel.setSourceConfiguration(source);
        }
        return channel;
    }

    private static MBECallSequenceRecorder codecRecorder(Module module) throws Exception
    {
        AsyncMbeRecorder async = assertInstanceOf(AsyncMbeRecorder.class, module);
        var field = AsyncMbeRecorder.class.getDeclaredField("mRecorder");
        field.setAccessible(true);
        return (MBECallSequenceRecorder)field.get(async);
    }

    private static Class<? extends MBECallSequenceRecorder> codecRecorderClass(DecoderType decoder)
    {
        return switch(decoder)
        {
            case P25_PHASE1 -> P25P1CallSequenceRecorder.class;
            case P25_PHASE2 -> P25P2CallSequenceRecorder.class;
            case DMR -> DMRCallSequenceRecorder.class;
            case NXDN -> NXDNCallSequenceRecorder.class;
            default -> throw new IllegalArgumentException("Unsupported test decoder");
        };
    }

    private UserPreferences preferences()
    {
        return new TestUserPreferences(mTemporaryDirectory);
    }

    private static Channel channel(Channel.ChannelType channelType, RecorderType... recorderTypes)
    {
        Channel channel = new Channel("Role Selection", channelType);
        channel.setDecodeConfiguration(new DecodeConfigDMR());
        SourceConfigTuner sourceConfiguration = new SourceConfigTuner();
        sourceConfiguration.setFrequency(FREQUENCY);
        channel.setSourceConfiguration(sourceConfiguration);
        RecordConfiguration recordConfiguration = new RecordConfiguration();

        for(RecorderType recorderType : recorderTypes)
        {
            recordConfiguration.addRecorder(recorderType);
        }

        channel.setRecordConfiguration(recordConfiguration);
        return channel;
    }

    private static class TestUserPreferences extends UserPreferences
    {
        private final DirectoryPreference mDirectoryPreference;

        private TestUserPreferences(Path recordingDirectory)
        {
            mDirectoryPreference = new TestDirectoryPreference(recordingDirectory);
        }

        @Override
        public DirectoryPreference getDirectoryPreference()
        {
            return mDirectoryPreference;
        }
    }

    private static class TestDirectoryPreference extends DirectoryPreference
    {
        private final Path mRecordingDirectory;

        private TestDirectoryPreference(Path recordingDirectory)
        {
            super(preferenceType -> {});
            mRecordingDirectory = recordingDirectory;
        }

        @Override
        public Path getDirectoryRecording()
        {
            return mRecordingDirectory;
        }
    }
}
