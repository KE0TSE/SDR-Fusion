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

package io.github.dsheirer.module.decode.nxdn.audio;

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
import io.github.dsheirer.audio.codec.mbe.decrypt.VoiceEncryptionContext;
import io.github.dsheirer.audio.codec.mbe.decrypt.VoiceFrameDecryptor;
import io.github.dsheirer.audio.codec.mbe.decrypt.nxdn.NxdnAmbeAdapter;
import io.github.dsheirer.audio.codec.mbe.decrypt.nxdn.NxdnPrivacyFrameDecryptor;
import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.nxdn.layer2.LICH;
import io.github.dsheirer.module.decode.nxdn.layer2.SACCHFragment;
import io.github.dsheirer.module.decode.nxdn.layer3.NXDNMessageType;
import io.github.dsheirer.module.decode.nxdn.layer3.call.Audio;
import io.github.dsheirer.module.decode.nxdn.layer3.call.TransmissionRelease;
import io.github.dsheirer.module.decode.nxdn.layer3.call.VoiceCall;
import io.github.dsheirer.module.decode.nxdn.layer3.scch.CallInfo;
import io.github.dsheirer.module.decode.nxdn.layer3.type.AudioCodec;
import io.github.dsheirer.preference.UserPreferences;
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

class NXDNAudioModuleTest
{
    private NXDNAudioModule mAudioModule;
    private List<AudioCallEvent> mEvents;

    @BeforeEach
    void setUp()
    {
        mAudioModule = new NXDNAudioModule(new UserPreferences(), AliasList.empty("test"))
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
    void unconfirmedVoiceCannotOpenAudioActivity()
    {
        Audio candidate = audio(1_000L, LICH.RDCH_OUTBOUND_SUPER_VOICE_VOICE);
        candidate.setValid(false);
        mAudioModule.receive(candidate);
        assertTrue(mEvents.isEmpty());
    }

    @Test
    void encryptedVoiceSignalingCompletesMetadataOnlyCallWithoutCodec()
    {
        mAudioModule.receive(encryptedVoiceCall(1_000L));
        mAudioModule.receive(transmissionRelease(2_000L));

        AudioCallEvent completed = mEvents.stream()
            .filter(event -> event.eventType() == AudioCallEventType.CALL_COMPLETED).findFirst().orElseThrow();
        assertTrue(completed.snapshot().isEncrypted());
        assertEquals(1_000L, completed.snapshot().startTimestamp());
        assertEquals(2_000L, completed.snapshot().lastActivityTimestamp());
        assertFalse(mEvents.stream().anyMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME));
    }

    @Test
    void clearVoiceSignalingCompletesMetadataOnlyCallWithoutCodec()
    {
        mAudioModule.receive(voiceCall(1_000L, 101, 202, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(2_000L));

        assertEquals(CallEncryptionState.CLEAR, completedEvents().getFirst().snapshot().encryptionState());
        assertFalse(mEvents.stream().anyMatch(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME));
    }

    @Test
    void typeDSignalingBeforeAudioPublishesBothKnownStatesWithoutCreatingAnEarlyCall()
    {
        for(boolean encrypted: new boolean[]{false, true})
        {
            mEvents.clear();
            mAudioModule.receive(callInfo(900L, encrypted));
            assertTrue(mEvents.isEmpty(), "Call information alone must not create an audio call");
            mAudioModule.receive(audio(1_000L, LICH.RTCH_2_OUTBOUND_SUPER_VOICE_VOICE));
            mAudioModule.receive(transmissionRelease(2_000L));

            assertEquals(CallEncryptionState.fromEncrypted(encrypted),
                completedEvents().getFirst().snapshot().encryptionState());
            assertEquals(1_000L, completedEvents().getFirst().snapshot().startTimestamp());
        }
    }

    @Test
    void lateClearTypeDSignalingEnrichesTheExistingCallWithoutDuplicatingIt()
    {
        mAudioModule.receive(audio(1_000L, LICH.RTCH_2_OUTBOUND_SUPER_VOICE_VOICE));
        assertEquals(CallEncryptionState.UNKNOWN, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(callInfo(1_200L));
        assertEquals(CallEncryptionState.CLEAR, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(callInfo(1_400L));
        mAudioModule.receive(transmissionRelease(2_000L));

        assertEquals(1, completedEvents().size());
        assertEquals(CallEncryptionState.CLEAR, completedEvents().getFirst().snapshot().encryptionState());
        assertEquals(1_000L, completedEvents().getFirst().snapshot().startTimestamp());
    }

    @Test
    void contradictoryPeriodicVoiceSignalingRemainsUnknownAfterAnotherClearObservation()
    {
        mAudioModule.receive(voiceCall(1_000L, 101, 202, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(encryptedVoiceCall(1_200L));
        assertEquals(CallEncryptionState.UNKNOWN, mEvents.getLast().snapshot().encryptionState());
        mAudioModule.receive(voiceCall(1_400L, 101, 202, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(audio(1_600L, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(2_000L));

        assertEquals(1, completedEvents().size());
        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void missingOrInvalidSignalingNeverAssertsClear()
    {
        VoiceCall invalid = voiceCall(900L, 101, 202, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE);
        invalid.setValid(false);
        mAudioModule.receive(invalid);
        mAudioModule.receive(audio(1_000L, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(2_000L));

        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void completedCallsDoNotLeakKnownEncryptionStateIntoTheNextCall()
    {
        mAudioModule.receive(voiceCall(1_000L, 101, 202, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(2_000L));
        mAudioModule.receive(audio(3_000L, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(4_000L));
        mAudioModule.receive(encryptedVoiceCall(5_000L));
        mAudioModule.receive(transmissionRelease(6_000L));

        assertEquals(List.of(CallEncryptionState.CLEAR, CallEncryptionState.UNKNOWN, CallEncryptionState.ENCRYPTED),
            completedEvents().stream().map(event -> event.snapshot().encryptionState()).toList());
    }

    @Test
    void resetDiscardsSignalingThatArrivedBeforeVoice()
    {
        mAudioModule.receive(callInfo(900L));
        mAudioModule.reset();
        mAudioModule.receive(audio(1_000L, LICH.RTCH_2_OUTBOUND_SUPER_VOICE_VOICE));
        mAudioModule.receive(transmissionRelease(2_000L));

        assertEquals(CallEncryptionState.UNKNOWN, completedEvents().getFirst().snapshot().encryptionState());
    }

    @Test
    void scramblerRecoversMissingFirstBlockAndMixedVoiceControlAt4800() throws Exception
    {
        assertScramblerAlignment(false);
    }

    @Test
    void scramblerRecoversMissingFirstBlockAndRepeatedVoicePositionAt9600() throws Exception
    {
        assertScramblerAlignment(true);
    }

    private void assertScramblerAlignment(boolean highRate) throws Exception
    {
        UserPreferences preferences = new UserPreferences();
        VoiceEncryptionKey key = new VoiceEncryptionKey();
        key.setProtocol(VoiceEncryptionProtocol.NXDN);
        key.setAlgorithmId(NxdnPrivacyFrameDecryptor.SCRAMBLER);
        key.setKeyId(7);
        key.setKeyHex("01".repeat(2));

        // Generate one complete, uninterrupted Scramble superframe. Only the receiver sees the gaps.
        var context = new VoiceEncryptionContext(key.getProtocol(), key.getAlgorithmId(), key.getKeyId(), null, 0, null);
        var sender = new NxdnPrivacyFrameDecryptor(context, key);
        byte[] clear = NxdnAmbeAdapter.encode(new boolean[49]);
        List<byte[]> frames = new ArrayList<>();
        for(int i = 0; i < 16; i++)
        {
            frames.add(sender.decrypt(clear));
        }

        TestAudioCodec codec = new TestAudioCodec();
        NXDNAudioModule module = new NXDNAudioModule(preferences, AliasList.empty("scrambler"))
        {
            @Override public IAudioCodec getAudioCodec() { return codec; }
        };
        try
        {
            preferences.getEncryptionKeyPreference().addKey(key);
            module.receive(encryptedVoiceCall(1_000L, LICH.RDCH_OUTBOUND_SINGLE_FACCH1_FACCH1, highRate));
            LICH voice = LICH.RDCH_OUTBOUND_SUPER_VOICE_VOICE;
            if(highRate)
            {
                module.receive(voiceBlock(1_120L, 3, voice, frames.subList(8, 12)));
                module.receive(voiceBlock(1_200L, 1, voice, frames.subList(0, 4)));
                module.receive(voiceBlock(1_360L, 1, voice, frames.subList(0, 4)));
            }
            else
            {
                module.receive(voiceBlock(1_160L, 2, voice, frames.subList(4, 8)));
                module.receive(voiceBlock(1_240L, 3, LICH.RDCH_OUTBOUND_SUPER_FACCH1_VOICE, frames.subList(10, 12)));
                module.receive(voiceBlock(1_320L, 4, LICH.RDCH_OUTBOUND_SUPER_VOICE_FACCH1, frames.subList(12, 14)));
                module.receive(voiceBlock(1_400L, 1, voice, frames.subList(0, 4)));
                // Corrupt signaling must not move otherwise contiguous speech to quarter four.
                Audio damaged = voiceBlock(1_480L, 4, voice, frames.subList(4, 8));
                damaged.getSACCHFragment().setValid(false);
                module.receive(damaged);
            }
            assertEquals(highRate ? 12 : 16, codec.mFrames.size());
            for(byte[] decoded : codec.mFrames)
            {
                assertArrayEquals(clear, decoded);
            }
        }
        finally
        {
            module.dispose();
            preferences.getEncryptionKeyPreference().removeKey(key);
        }
    }

    private static Audio voiceBlock(long timestamp, int quarter, LICH lich, List<byte[]> frames)
    {
        Audio audio = new Audio(AudioCodec.HALF_RATE, frames, timestamp, 3, lich);
        CorrectedBinaryMessage bits = new CorrectedBinaryMessage(32);
        bits.load(0, 2, 4 - quarter);
        bits.load(2, 6, 3);
        audio.setSACCHFragment(new SACCHFragment(bits, timestamp, lich));
        return audio;
    }

    @Test
    void audioCarriesRawReceivedFingerprintsBeforeDecryptionOrCodecMutation() throws Exception
    {
        assertRawReceivedFingerprints(false);
        assertRawReceivedFingerprints(true);
    }

    private void assertRawReceivedFingerprints(boolean encrypted) throws Exception
    {
        IAudioCodec codec = new TestAudioCodec(new float[160], true);
        NXDNAudioModule module = new NXDNAudioModule(new UserPreferences(), AliasList.empty("timestamp"))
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
            module.receive(voiceCall(1_000L, 101, 202, LICH.RTCH_OUTBOUND_SINGLE_FACCH1_FACCH1));
            if(encrypted)
            {
                Field state = NXDNAudioModule.class.getDeclaredField("mEncryptionState");
                state.setAccessible(true);
                state.set(module, CallEncryptionState.ENCRYPTED);
                Field decryptor = NXDNAudioModule.class.getDeclaredField("mDecryptor");
                decryptor.setAccessible(true);
                decryptor.set(module, mutatingDecryptor());
            }
            List<byte[]> frames = List.of(new byte[9], new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9});
            List<Long> rawFingerprints = frames.stream().map(VoiceFrameFingerprint::compute).toList();
            module.receive(new Audio(AudioCodec.HALF_RATE, frames, 1_200L, 3, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
            List<AudioCallEvent> audio = events.stream()
                .filter(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME).toList();
            assertEquals(rawFingerprints, audio.stream().map(AudioCallEvent::voiceFrameFingerprint).toList());
            assertEquals(List.of(1_200L, 1_220L), audio.stream().map(AudioCallEvent::voiceFrameTimestamp).toList());
            assertTrue(audio.stream().allMatch(event -> event.snapshot().timeslot() == 0 && event.audioFrame().length == 160));
            var recording = events.stream().flatMap(event -> event.recordingFrames().fingerprints().stream()).toList();
            assertEquals(rawFingerprints, recording.stream().map(frame -> frame.fingerprint()).toList());
            assertEquals(List.of(1_200L, 1_220L), recording.stream().map(frame -> frame.carrierTimestamp()).toList());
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
    void preservesNativeCodecLevelsWithoutScalingOrClamping()
    {
        float[] decoded = Arrays.copyOf(new float[]{0.8f, -0.6f, 0.3f, -0.2f, 0.1f, -0.05f}, 160);
        float[] expected = decoded.clone();
        IAudioCodec codec = new TestAudioCodec(decoded);
        NXDNAudioModule module = new NXDNAudioModule(new UserPreferences(), AliasList.empty("native-levels"))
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
            module.receive(voiceCall(1_000L, 101, 202, LICH.RTCH_OUTBOUND_SINGLE_FACCH1_FACCH1));
            module.receive(audio(1_200L, LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
            AudioCallEvent audio = events.stream()
                .filter(event -> event.eventType() == AudioCallEventType.AUDIO_FRAME).findFirst().orElseThrow();

            assertArrayEquals(expected, audio.audioFrame(), "Decoder observers must receive native codec PCM");
            assertArrayEquals(expected, decoded, "Decoder processing must preserve the codec's PCM buffer");
            assertEquals(1_200L, audio.voiceFrameTimestamp());
        }
        finally
        {
            module.dispose();
        }
    }

    @Test
    void pendingPreEncryptionAudioDropsOldestAtFixedBoundAndReset() throws ReflectiveOperationException
    {
        NXDNAudioModule module = new NXDNAudioModule(new UserPreferences(), AliasList.empty("bounded"))
        {
            @Override
            protected boolean hasAudioCodec()
            {
                return true;
            }
        };

        try
        {
            for(int index = 0; index < NXDNAudioModule.MAX_PENDING_AUDIO_MESSAGES + 20; index++)
            {
                module.receive(new Audio(AudioCodec.HALF_RATE, List.of(new byte[9]), 1_000L + index, 3,
                    LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE));
            }

            assertEquals(NXDNAudioModule.MAX_PENDING_AUDIO_MESSAGES, pendingAudioCount(module));
            module.receive(transmissionRelease(2_000L));
            assertEquals(0, pendingAudioCount(module));
        }
        finally
        {
            module.dispose();
        }
    }

    @Test
    void initialFacchCopiesCoalescePeriodicVoiceCallDoesNotSplitAndNextInitialClosesMissedRelease()
    {
        LICH initial = LICH.RTCH_OUTBOUND_SINGLE_FACCH1_FACCH1;
        LICH periodic = LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE;

        mAudioModule.receive(voiceCall(1_000L, 101, 202, initial));
        mAudioModule.receive(voiceCall(1_000L, 101, 202, initial));
        mAudioModule.receive(audio(1_200L, periodic));
        mAudioModule.receive(voiceCall(1_400L, 101, 202, periodic));

        //The prior release was lost.  The next non-superframe FACCH1 header is an explicit new transmission even
        //though the same radio and destination are reused.
        mAudioModule.receive(voiceCall(2_000L, 101, 202, initial));
        mAudioModule.receive(voiceCall(2_000L, 101, 202, initial));
        mAudioModule.receive(audio(2_200L, periodic));
        mAudioModule.receive(transmissionRelease(3_000L));

        List<AudioCallEvent> completed = completedEvents();
        assertEquals(2, completed.size());
        assertEquals(1_000L, completed.getFirst().snapshot().startTimestamp());
        assertEquals(2_000L, completed.getFirst().snapshot().lastActivityTimestamp());
        assertEquals(2_000L, completed.getLast().snapshot().startTimestamp());
        assertEquals(3_000L, completed.getLast().snapshot().lastActivityTimestamp());
        assertNotEquals(completed.getFirst().snapshot().callLegId(), completed.getLast().snapshot().callLegId());
    }

    @Test
    void periodicTypeDCallInfoDoesNotSplitCall()
    {
        mAudioModule.receive(voiceCall(1_000L, 101, 202,
            LICH.RTCH_2_OUTBOUND_SINGLE_FACCH1_FACCH1, NXDNMessageType.TYPE_D_OUT_01_CC_VOICE_CALL));
        mAudioModule.receive(callInfo(1_200L));
        mAudioModule.receive(callInfo(1_400L));
        mAudioModule.receive(transmissionRelease(2_000L));

        List<AudioCallEvent> completed = completedEvents();
        assertEquals(1, completed.size());
        assertEquals(1_000L, completed.getFirst().snapshot().startTimestamp());
        assertEquals(2_000L, completed.getFirst().snapshot().lastActivityTimestamp());
    }

    @Test
    void changedVoiceCallIdentityClosesOldCallWhenInitialFrameWasMissed()
    {
        LICH periodic = LICH.RTCH_OUTBOUND_SUPER_VOICE_VOICE;
        mAudioModule.receive(voiceCall(1_000L, 101, 202, periodic));
        mAudioModule.receive(audio(1_200L, periodic));
        mAudioModule.receive(voiceCall(2_000L, 303, 404, periodic));
        mAudioModule.receive(transmissionRelease(3_000L));

        List<AudioCallEvent> completed = completedEvents();
        assertEquals(2, completed.size());
        assertEquals(2_000L, completed.getFirst().snapshot().lastActivityTimestamp());
        assertEquals(2_000L, completed.getLast().snapshot().startTimestamp());
        assertNotEquals(completed.getFirst().snapshot().callLegId(), completed.getLast().snapshot().callLegId());
    }

    private static int pendingAudioCount(NXDNAudioModule module) throws ReflectiveOperationException
    {
        Field field = NXDNAudioModule.class.getDeclaredField("mCachedAudioMessages");
        field.setAccessible(true);
        return ((Collection<?>)field.get(module)).size();
    }

    private List<AudioCallEvent> completedEvents()
    {
        return mEvents.stream().filter(event -> event.eventType() == AudioCallEventType.CALL_COMPLETED).toList();
    }

    private static Audio audio(long timestamp, LICH lich)
    {
        return new Audio(AudioCodec.HALF_RATE, List.of(new byte[9]), timestamp, 3, lich);
    }

    private static VoiceCall voiceCall(long timestamp, int source, int destination, LICH lich)
    {
        return voiceCall(timestamp, source, destination, lich, NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL);
    }

    private static VoiceCall voiceCall(long timestamp, int source, int destination, LICH lich, NXDNMessageType type)
    {
        return new VoiceCall(callBits(source, destination), timestamp, type, 3, lich);
    }

    private static CallInfo callInfo(long timestamp)
    {
        return callInfo(timestamp, false);
    }

    private static CallInfo callInfo(long timestamp, boolean encrypted)
    {
        CorrectedBinaryMessage message = new CorrectedBinaryMessage(32);
        if(encrypted)
        {
            message.load(16, 2, 1);
            message.load(18, 6, 7);
        }
        return new CallInfo(message, timestamp,
            NXDNMessageType.TYPE_D_SCCH_OUT_INFO_1_CALL_INFO, 3,
            LICH.RTCH_2_OUTBOUND_SUPER_VOICE_VOICE);
    }

    private static VoiceCall encryptedVoiceCall(long timestamp)
    {
        return encryptedVoiceCall(timestamp, LICH.RTCH_OUTBOUND_SUPER_FACCH1_FACCH1, false);
    }

    private static VoiceCall encryptedVoiceCall(long timestamp, LICH lich, boolean highRate)
    {
        CorrectedBinaryMessage message = callBits();
        message.load(19, 5, highRate ? 2 : 0);
        message.load(56, 2, 1);
        message.load(58, 6, 7);
        return new VoiceCall(message, timestamp, NXDNMessageType.TRAFFIC_OUT_01_CC_VOICE_CALL, 3, lich);
    }

    private static TransmissionRelease transmissionRelease(long timestamp)
    {
        return new TransmissionRelease(callBits(), timestamp,
            NXDNMessageType.TRAFFIC_OUT_08_CC_TRANSMISSION_RELEASE, 3,
            LICH.RTCH_OUTBOUND_SUPER_FACCH1_FACCH1);
    }

    private static CorrectedBinaryMessage callBits()
    {
        return callBits(101, 202);
    }

    private static CorrectedBinaryMessage callBits(int source, int destination)
    {
        CorrectedBinaryMessage message = new CorrectedBinaryMessage(176);
        message.load(24, 16, source);
        message.load(40, 16, destination);
        return message;
    }

    private static final class TestAudioCodec implements IAudioCodec
    {
        private final List<byte[]> mFrames = new ArrayList<>();
        private final float[] mAudio;
        private final boolean mMutateInput;

        private TestAudioCodec()
        {
            this(new float[160]);
        }

        private TestAudioCodec(float[] audio)
        {
            this(audio, false);
        }

        private TestAudioCodec(float[] audio, boolean mutateInput)
        {
            mAudio = audio;
            mMutateInput = mutateInput;
        }

        @Override
        public String getCodecName()
        {
            return "TEST AMBE";
        }

        @Override
        public float[] getAudio(byte[] frame)
        {
            return mAudio;
        }

        @Override
        public IAudioWithMetadata getAudioWithMetadata(byte[] frame)
        {
            mFrames.add(frame.clone());
            if(mMutateInput) Arrays.fill(frame, (byte)0x55);
            return new IAudioWithMetadata()
            {
                @Override
                public float[] getAudio()
                {
                    return mAudio;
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
