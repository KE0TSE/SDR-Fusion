/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * ****************************************************************************
 */

package io.github.dsheirer.module.decode.dmr.audio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.audio.call.AudioCallEvent;
import io.github.dsheirer.audio.call.AudioCallEventType;
import io.github.dsheirer.audio.call.CallEncryptionState;
import io.github.dsheirer.audio.call.VoiceFrameFingerprint;
import io.github.dsheirer.audio.codec.mbe.decrypt.VoiceEncryptionKeyResolver;
import io.github.dsheirer.audio.codec.mbe.decrypt.VoiceFrameDecryptor;
import io.github.dsheirer.audio.codec.mbe.decrypt.dmr.DmrAmbeAdapter;
import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.dmr.message.data.header.PiHeader;
import io.github.dsheirer.module.decode.dmr.message.data.header.VoiceHeader;
import io.github.dsheirer.module.decode.dmr.message.data.lc.LCOpcode;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.EncryptionParameters;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.GroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.UnitToUnitVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.lc.full.motorola.MotorolaGroupVoiceChannelUser;
import io.github.dsheirer.module.decode.dmr.message.data.terminator.Terminator;
import io.github.dsheirer.module.decode.dmr.message.voice.VoiceAMessage;
import io.github.dsheirer.module.decode.dmr.sync.DMRSyncPattern;
import io.github.dsheirer.preference.UserPreferences;
import io.github.dsheirer.preference.encryption.VoiceEncryptionAlgorithm;
import io.github.dsheirer.preference.encryption.VoiceEncryptionKey;
import io.github.dsheirer.preference.encryption.VoiceEncryptionProtocol;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import jmbe.iface.IAudioCodec;
import jmbe.iface.IAudioWithMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DMRAudioModuleTest
{
    //Upstream PR #2608 recording fixture, with valid protected bits in all three AMBE frames.
    private static final String VALID_VOICE_BURST =
        "5A3AC4B9E881526173002A6BB9E881526755FD7DF75F7173002A6BB9E881526173002A6B";

    @Test
    void callResetClearsLegacyToneSequenceAndCurrentDuration() throws Exception
    {
        Field field = DMRAudioModule.class.getDeclaredField("mToneMetadataProcessor");
        field.setAccessible(true);
        var processor = (DMRAudioModule.ToneMetadataProcessor)field.get(mAudioModule);
        var first = processor.process("TONE","1000.00");
        assertEquals(1,first.getValue().getTones().size());
        assertEquals(1,first.getValue().getTones().getFirst().getDuration());
        processor.process("TONE","1000.00");
        assertEquals(2,first.getValue().getTones().getFirst().getDuration());
        mAudioModule.reset();
        var next = processor.process("TONE","1000.00");
        assertEquals(1,next.getValue().getTones().size());
        assertEquals(1,next.getValue().getTones().getFirst().getDuration());
        assertTrue(mEvents.isEmpty()); //Metadata reset does not create/change an audio frame.
    }

    private static final int TIMESLOT = 1;
    private DMRAudioModule mAudioModule;
    private List<AudioCallEvent> mEvents;

    @Test
    void invalidVoiceCannotStartAMetadataOnlyCall()
    {
        mAudioModule.receive(invalidVoice(1_000L));
        assertTrue(mEvents.isEmpty());
    }

    @Test
    void invalidVoiceCannotExtendAnEstablishedCall()
    {
        mAudioModule.receive(clearVoiceHeader(1_000L));
        mAudioModule.receive(voice(1_200L));
        mAudioModule.receive(invalidVoice(5_000L));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(2_000L, completedEvents().getFirst().snapshot().lastActivityTimestamp());
    }

    private static VoiceAMessage invalidVoice(long timestamp)
    {
        CorrectedBinaryMessage bits = validVoiceBits();

        for(int offset: new int[]{24, 96, 216})
        {
            for(int bit = 0; bit < 16; bit += 4)
            {
                bits.flip(offset + bit);
            }
        }

        return new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE, bits, null, timestamp, TIMESLOT);
    }

    @BeforeEach
    void setUp()
    {
        mAudioModule = new DMRAudioModule(new UserPreferences(), AliasList.empty("test"), TIMESLOT)
        {
            @Override
            protected boolean hasAudioCodec()
            {
                return false;
            }
        };
        mEvents = new ArrayList<>();
        mAudioModule.setAudioCallEventListener(mEvents::add);
    }

    @AfterEach
    void tearDown()
    {
        mAudioModule.dispose();
    }

    @Test
    void encryptedVoiceSignalingCompletesMetadataOnlyCallWithoutCodec()
    {
        mAudioModule.receive(encryptedVoiceHeader(1_000L));
        mAudioModule.receive(new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE,
            validVoiceBits(), null, 1_200L, TIMESLOT));
        mAudioModule.receive(new Terminator(DMRSyncPattern.BASE_STATION_DATA,
            new CorrectedBinaryMessage(288), null, null, 2_000L, TIMESLOT, null));

        AudioCallEvent completed = mEvents.stream()
            .filter(event -> event.eventType() == AudioCallEventType.CALL_COMPLETED).findFirst().orElseThrow();
        assertTrue(completed.snapshot().isEncrypted());
        assertEquals(1_000L, completed.snapshot().startTimestamp());
        assertEquals(2_000L, completed.snapshot().lastActivityTimestamp());
        assertFalse(mEvents.stream().anyMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME));
    }

    @Test
    void clearSignalingCompletesMetadataOnlyCallWithoutCodec()
    {
        mAudioModule.receive(clearVoiceHeader(1_000L));
        mAudioModule.receive(voice(1_200L));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(CallEncryptionState.CLEAR, completedEvents().getFirst().snapshot().encryptionState());
        assertFalse(mEvents.stream().anyMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME));
    }

    @Test
    void standaloneSignalingWaitsForVoiceAndPublishesBothKnownStatesWithoutCodec()
    {
        for(boolean encrypted: new boolean[]{false, true})
        {
            mEvents.clear();
            mAudioModule.receive(voiceChannelUser(900L, encrypted, TIMESLOT));
            assertTrue(mEvents.isEmpty(), "Link control alone must not create an audio call");
            mAudioModule.receive(voice(1_000L));
            mAudioModule.receive(terminator(2_000L));

            assertEquals(CallEncryptionState.fromEncrypted(encrypted),
                completedEvents().getFirst().snapshot().encryptionState());
            assertEquals(1_000L, completedEvents().getFirst().snapshot().startTimestamp());
        }
    }

    @Test
    void lateClearLinkControlEnrichesTheExistingCallWithoutDuplicatingIt()
    {
        mAudioModule.receive(voice(1_000L));
        assertEquals(CallEncryptionState.UNKNOWN, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(voiceChannelUser(1_200L, false, TIMESLOT));
        assertEquals(CallEncryptionState.CLEAR, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(voiceChannelUser(1_400L, false, TIMESLOT));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(1, completedEvents().size());
        assertEquals(CallEncryptionState.CLEAR, completedEvents().getFirst().snapshot().encryptionState());
        assertEquals(1_000L, completedEvents().getFirst().snapshot().startTimestamp());
    }

    @Test
    void contradictoryValidSignalingRemainsUnknownEvenAfterAnotherClearObservation()
    {
        mAudioModule.receive(clearVoiceHeader(1_000L));
        mAudioModule.receive(voiceChannelUser(1_200L, true, TIMESLOT));
        assertEquals(CallEncryptionState.UNKNOWN, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(voiceChannelUser(1_400L, false, TIMESLOT));
        mAudioModule.receive(voice(1_600L));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(1, completedEvents().size());
        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void contradictoryLinkControlDoesNotSwitchTheEstablishedAudioDecision()
    {
        for(boolean encrypted: new boolean[]{false, true})
        {
            DMRAudioModule module = new DMRAudioModule(new UserPreferences(), AliasList.empty("conflict"), TIMESLOT)
            {
                @Override
                protected boolean hasAudioCodec()
                {
                    return true;
                }

                @Override
                public IAudioCodec getAudioCodec()
                {
                    return new TestAudioCodec();
                }
            };
            List<AudioCallEvent> events = new ArrayList<>();
            module.setAudioCallEventListener(events::add);

            try
            {
                module.receive(voiceHeader(1_000L, encrypted));
                module.receive(voiceChannelUser(1_200L, !encrypted, TIMESLOT));
                module.receive(voice(1_400L));
                module.receive(terminator(2_000L));

                assertEquals(!encrypted, events.stream().anyMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME),
                    "Repeated contradictory LC must not change the established audio decoding decision");
                assertEquals(CallEncryptionState.UNKNOWN, events.stream()
                    .filter(event -> event.eventType() == AudioCallEventType.CALL_COMPLETED).findFirst().orElseThrow()
                    .snapshot().encryptionState());
            }
            finally
            {
                module.dispose();
            }
        }
    }

    @Test
    void missingInvalidAndOtherSlotSignalingNeverAssertClear()
    {
        GroupVoiceChannelUser invalid = voiceChannelUser(900L, false, TIMESLOT);
        invalid.setValid(false);
        mAudioModule.receive(invalid);
        mAudioModule.receive(voiceChannelUser(950L, false, 2));
        mAudioModule.receive(voice(1_000L));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void invalidLateLinkControlDoesNotExtendAnEstablishedCall()
    {
        mAudioModule.receive(clearVoiceHeader(1_000L));
        GroupVoiceChannelUser invalid = voiceChannelUser(5_000L, true, TIMESLOT);
        invalid.setValid(false);
        mAudioModule.receive(invalid);
        mAudioModule.receive(terminator(2_000L));

        assertEquals(CallEncryptionState.CLEAR, completedEvents().getFirst().snapshot().encryptionState());
        assertEquals(2_000L, completedEvents().getFirst().snapshot().lastActivityTimestamp());
    }

    @Test
    void directModePlaybackAssumptionDoesNotAssertClearWithoutDecodedAudio()
    {
        mAudioModule.receive(new VoiceAMessage(DMRSyncPattern.DIRECT_VOICE_TIMESLOT_1,
            validVoiceBits(), null, 1_000L, TIMESLOT));
        mAudioModule.receive(terminator(2_000L));

        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void completedCallsDoNotLeakKnownEncryptionStateIntoTheNextCall()
    {
        mAudioModule.receive(clearVoiceHeader(1_000L));
        mAudioModule.receive(terminator(2_000L));
        mAudioModule.receive(voice(3_000L));
        mAudioModule.receive(terminator(4_000L));
        mAudioModule.receive(encryptedVoiceHeader(5_000L));
        mAudioModule.receive(terminator(6_000L));

        assertEquals(List.of(CallEncryptionState.CLEAR, CallEncryptionState.UNKNOWN, CallEncryptionState.ENCRYPTED),
            completedEvents().stream().map(event -> event.snapshot().encryptionState()).toList());
    }

    @Test
    void audioCarriesRawReceivedFingerprintsBeforeDecryptionOrCodecMutation() throws Exception
    {
        assertRawReceivedFingerprints(false);
        assertRawReceivedFingerprints(true);
    }

    private void assertRawReceivedFingerprints(boolean encrypted) throws Exception
    {
        IAudioCodec codec = new TestAudioCodec(true);
        DMRAudioModule module = new DMRAudioModule(new UserPreferences(), AliasList.empty("timestamp"), TIMESLOT)
        {
            @Override
            protected boolean hasAudioCodec()
            {
                return true;
            }

            @Override
            public IAudioCodec getAudioCodec()
            {
                return codec;
            }
        };
        List<AudioCallEvent> events = new ArrayList<>();
        module.setAudioCallEventListener(events::add);

        try
        {
            module.receive(voiceHeader(1_000L, encrypted));
            if(encrypted)
            {
                Field decryptor = DMRAudioModule.class.getDeclaredField("mVoiceFrameDecryptor");
                decryptor.setAccessible(true);
                decryptor.set(module, mutatingDecryptor());
            }
            VoiceAMessage voice = voice(1_200L);
            List<Long> rawFingerprints = voice.getAMBEFrames().stream().map(VoiceFrameFingerprint::compute).toList();
            module.receive(voice);
            List<AudioCallEvent> audio = events.stream()
                .filter(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME).toList();
            assertEquals(rawFingerprints, audio.stream().map(AudioCallEvent::voiceFrameFingerprint).toList());
            assertEquals(3, audio.size());
            assertTrue(audio.stream().allMatch(event -> event.voiceFrameTimestamp() == 1_200L &&
                event.snapshot().timeslot() == TIMESLOT && event.audioFrame().length == 160));
            var recording = events.stream().flatMap(event -> event.recordingFrames().fingerprints().stream()).toList();
            assertEquals(rawFingerprints, recording.stream().map(frame -> frame.fingerprint()).toList());
            assertTrue(recording.stream().allMatch(frame -> frame.carrierTimestamp() == 1_200L));
            assertTrue(events.stream().filter(event -> !event.recordingFrames().fingerprints().isEmpty())
                .allMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME));
        }
        finally
        {
            module.dispose();
        }
    }

    private static VoiceFrameDecryptor mutatingDecryptor()
    {
        return new VoiceFrameDecryptor()
        {
            @Override public boolean isImplemented() { return true; }
            @Override public void reset() { }
            @Override public byte[] decrypt(byte[] frame) { Arrays.fill(frame, (byte)0x22); return frame; }
            @Override public BinaryMessage decrypt(BinaryMessage frame) { return frame; }
        };
    }

    @Test
    void pendingPreEncryptionFramesDropOldestAtFixedBoundAndReset() throws ReflectiveOperationException
    {
        DMRAudioModule module = new DMRAudioModule(new UserPreferences(), AliasList.empty("bounded"), TIMESLOT)
        {
            @Override
            protected boolean hasAudioCodec()
            {
                return true;
            }
        };

        try
        {
            int voiceMessages = DMRAudioModule.MAX_PENDING_AMBE_FRAMES / 3 + 20;

            for(int index = 0; index < voiceMessages; index++)
            {
                module.receive(new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE,
                    validVoiceBits(), null, 1_000L + index, TIMESLOT));
            }

            assertEquals(DMRAudioModule.MAX_PENDING_AMBE_FRAMES, pendingFrameCount(module));
            module.receive(new Terminator(DMRSyncPattern.BASE_STATION_DATA,
                new CorrectedBinaryMessage(288), null, null, 2_000L, TIMESLOT, null));
            assertEquals(0, pendingFrameCount(module));
        }
        finally
        {
            module.dispose();
        }
    }

    @Test
    void newVoiceHeaderAfterPayloadClosesMissedTerminatorButRepeatedStartHeadersStayTogether()
    {
        mAudioModule.receive(encryptedVoiceHeader(1_000L));
        mAudioModule.receive(encryptedVoiceHeader(1_040L));
        mAudioModule.receive(voice(1_200L));

        //The prior terminator was lost.  This header starts the next transmission; its repeated copy must not create
        //another boundary before that transmission's first voice payload.
        mAudioModule.receive(encryptedVoiceHeader(2_000L));
        mAudioModule.receive(encryptedVoiceHeader(2_040L));
        mAudioModule.receive(voice(2_200L));
        mAudioModule.receive(terminator(3_000L));

        List<AudioCallEvent> completed = completedEvents();
        assertEquals(2, completed.size());
        assertEquals(1_000L, completed.getFirst().snapshot().startTimestamp());
        assertEquals(2_000L, completed.getFirst().snapshot().lastActivityTimestamp());
        assertEquals(2_000L, completed.getLast().snapshot().startTimestamp());
        assertEquals(3_000L, completed.getLast().snapshot().lastActivityTimestamp());
        assertNotEquals(completed.getFirst().snapshot().callLegId(), completed.getLast().snapshot().callLegId());
    }

    private static int pendingFrameCount(DMRAudioModule module) throws ReflectiveOperationException
    {
        Field field = DMRAudioModule.class.getDeclaredField("mQueuedAmbeFrames");
        field.setAccessible(true);
        return ((Collection<?>)field.get(module)).size();
    }

    private List<AudioCallEvent> completedEvents()
    {
        return mEvents.stream().filter(event -> event.eventType() == AudioCallEventType.CALL_COMPLETED).toList();
    }

    private static VoiceAMessage voice(long timestamp)
    {
        return new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE,
            validVoiceBits(), null, timestamp, TIMESLOT);
    }

    private static CorrectedBinaryMessage validVoiceBits()
    {
        return CorrectedBinaryMessage.loadHex(VALID_VOICE_BURST);
    }

    private static Terminator terminator(long timestamp)
    {
        return new Terminator(DMRSyncPattern.BASE_STATION_DATA,
            new CorrectedBinaryMessage(288), null, null, timestamp, TIMESLOT, null);
    }

    private static VoiceHeader encryptedVoiceHeader(long timestamp)
    {
        return voiceHeader(timestamp, true);
    }

    private static VoiceHeader clearVoiceHeader(long timestamp)
    {
        return voiceHeader(timestamp, false);
    }

    private static VoiceHeader voiceHeader(long timestamp, boolean encrypted)
    {
        return new VoiceHeader(DMRSyncPattern.BASE_STATION_DATA, new CorrectedBinaryMessage(288),
            null, null, timestamp, TIMESLOT, voiceChannelUser(timestamp, encrypted, TIMESLOT));
    }

    private static GroupVoiceChannelUser voiceChannelUser(long timestamp, boolean encrypted, int timeslot)
    {
        CorrectedBinaryMessage linkControlBits = new CorrectedBinaryMessage(72);

        if(encrypted)
        {
            linkControlBits.load(16, 8, 0x40); //Service-options encryption flag
        }

        linkControlBits.load(24, 24, 91);
        linkControlBits.load(48, 24, 1_234_567);
        return new GroupVoiceChannelUser(linkControlBits, timestamp, timeslot);
    }

    @Test
    void basicPrivacyRequiresMatchingMotorolaVoiceAndYieldsToExplicitSignaling() throws Exception
    {
        TestAudioCodec codec = new TestAudioCodec();
        DMRAudioModule module = new DMRAudioModule(new UserPreferences(), AliasList.empty("BP"), TIMESLOT)
        {
            @Override protected boolean hasAudioCodec() { return true; }
            @Override public IAudioCodec getAudioCodec() { return codec; }
        };
        try
        {
            VoiceEncryptionKey key = new VoiceEncryptionKey();
            key.setProtocol(VoiceEncryptionProtocol.DMR);
            key.setAlgorithmId(VoiceEncryptionAlgorithm.DMR_MOTOROLA_BASIC_PRIVACY.getValue());
            key.setKeyHex("25");
            key.setScope("Talkgroup 91");
            Field resolver = DMRAudioModule.class.getDeclaredField("mEncryptionKeyResolver");
            resolver.setAccessible(true);
            resolver.set(module, new VoiceEncryptionKeyResolver(List.of(key)));
            module.setAudioCallEventListener(mEvents::add);

            CorrectedBinaryMessage bits = new CorrectedBinaryMessage(72);
            bits.load(8, 8, 0x10);
            bits.load(16, 8, 0x40);
            bits.load(24, 24, 91);
            bits.load(48, 24, 1234567);
            var group = new MotorolaGroupVoiceChannelUser(bits, 1000, TIMESLOT);
            var header = new VoiceHeader(DMRSyncPattern.BASE_STATION_DATA, new CorrectedBinaryMessage(288),
                null, null, 1000, TIMESLOT, group);
            module.receive(header);
            module.receive(group);
            byte[] protectedFrame = syntheticFrame("1100010001100001101001001000000000100111100001100");
            module.receive(new VoiceAMessage(DMRSyncPattern.BASE_STATION_VOICE, new CorrectedBinaryMessage(288),
                null, 1200, TIMESLOT)
            {
                @Override public boolean isValid() { return true; }
                @Override public List<byte[]> getAMBEFrames() { return List.of(protectedFrame); }
            });
            assertEquals(1, codec.mInput.size());
            assertArrayEquals(syntheticFrame("1011010101101010110101011010101101010110101011010"), codec.mInput.getFirst());
            assertTrue(mEvents.getLast().snapshot().isEncrypted());

            // An explicit method with no configured match must stop BP and prevent fallback on repeated LC.
            CorrectedBinaryMessage parameters = new CorrectedBinaryMessage(96);
            parameters.load(0, 8, 0x21);
            EncryptionParameters ep = new EncryptionParameters(parameters, 1300, TIMESLOT);
            ep.setValid(true);
            module.receive(new PiHeader(DMRSyncPattern.BASE_STATION_DATA, new CorrectedBinaryMessage(288),
                null, null, 1300, TIMESLOT, ep));
            module.receive(group);
            module.receive(voice(1400));
            module.receive(terminator(1500));
            assertEquals(1, codec.mInput.size());

            module.receive(encryptedVoiceHeader(1600)); // Standard FID with the same destination.
            module.receive(voice(1700));
            module.receive(terminator(1800));
            assertEquals(1, codec.mInput.size());

            bits.load(0, 8, 3);
            var unit = new UnitToUnitVoiceChannelUser(bits, 1900, TIMESLOT);
            assertEquals(LCOpcode.FULL_MOTOROLA_UNIT_TO_UNIT_VOICE_CHANNEL_USER, unit.getOpcode());
            module.receive(unit);
            module.receive(voice(2000));
            module.receive(terminator(2100));
            assertEquals(1, codec.mInput.size());
            key.setScope("Radio 91");
            module.receive(unit); // Late entry using valid embedded link control.
            module.receive(voice(2200));
            assertEquals(4, codec.mInput.size());
            module.receive(terminator(2300));
            module.receive(clearVoiceHeader(2400));
            module.receive(voice(2500));
            assertArrayEquals(voice(2500).getAMBEFrames().getFirst(), codec.mInput.get(4));
        }
        finally
        {
            module.dispose();
        }
    }

    private static byte[] syntheticFrame(String parameters) throws Exception
    {
        boolean[] voice = new boolean[49];
        for(int i = 0; i < voice.length; i++) voice[i] = parameters.charAt(i) == '1';
        return DmrAmbeAdapter.encodeVoice49To9(voice);
    }

    private static final class TestAudioCodec implements IAudioCodec
    {
        private final List<byte[]> mInput = new ArrayList<>();
        private final boolean mMutateInput;

        private TestAudioCodec() { this(false); }
        private TestAudioCodec(boolean mutateInput) { mMutateInput = mutateInput; }

        @Override
        public String getCodecName()
        {
            return "TEST AMBE";
        }

        @Override
        public float[] getAudio(byte[] frame)
        {
            return new float[160];
        }

        @Override
        public IAudioWithMetadata getAudioWithMetadata(byte[] frame)
        {
            mInput.add(frame.clone());
            if(mMutateInput) Arrays.fill(frame, (byte)0x55);
            return new IAudioWithMetadata()
            {
                @Override
                public float[] getAudio()
                {
                    return new float[160];
                }

                @Override
                public boolean hasMetadata()
                {
                    return false;
                }

                @Override
                public Map<String,String> getMetadata()
                {
                    return Map.of();
                }
            };
        }

        @Override
        public void reset()
        {
        }
    }
}
