/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.record;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.audio.call.AudioCallId;
import io.github.dsheirer.audio.call.AudioCallSnapshot;
import io.github.dsheirer.audio.call.CallEncryptionState;
import io.github.dsheirer.audio.call.CallLegId;
import io.github.dsheirer.audio.call.CallLegSource;
import io.github.dsheirer.audio.call.CallLegSummary;
import io.github.dsheirer.audio.call.CompletedAudioCall;
import io.github.dsheirer.audio.call.LogicalCallId;
import io.github.dsheirer.audio.call.RecordingVoiceFrames;
import io.github.dsheirer.audio.call.SourceCallReference;
import io.github.dsheirer.audio.call.TimestampedVoiceFingerprint;
import io.github.dsheirer.audio.call.VoiceCallQuality;
import io.github.dsheirer.audio.call.VoiceFrameFingerprint;
import io.github.dsheirer.audio.codec.mbe.MBECallSequence;
import io.github.dsheirer.audio.codec.mbe.MbeRecordingFiles;
import io.github.dsheirer.identifier.MutableIdentifierCollection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MbeRecordingPairingTest
{
    @TempDir Path directory;
    private final List<MbeRecordingPairing> services = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000);
    private static final long GRACE = 100;

    @AfterEach void stopServices() throws Exception
    {
        for(MbeRecordingPairing service: services) assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
    }

    @Test void eitherCompletionOrderProducesTheAudioStemAndReleasesItsReservation() throws Exception
    {
        for(boolean rawFirst: List.of(false, true))
        {
            MbeRecordingPairing service = service();
            String token = "order-" + rawFirst;
            MBECallSequence sequence = sequence(token, 1, 5);
            Path audio = path(token + ".mp3"), fallback = path(token + "-raw.mbe");
            if(rawFirst) assertTrue(service.capture(sequence, fallback, 0, () -> true));
            service.audioRecorded(audio(token, sequence), audio);
            if(!rawFirst)
            {
                assertTrue(service.isReserved(audio));
                assertTrue(service.capture(sequence, fallback, 0, () -> true));
            }
            await(() -> Files.exists(MbeRecordingFiles.companionPath(audio)) && !service.isReserved(audio));
            assertFalse(Files.exists(fallback));
            assertEquals(5, new ObjectMapper().readTree(MbeRecordingFiles.companionPath(audio).toFile()).path("frames").size());
        }
    }

    @Test void onlyTheNativeWinnerCanSupplyTheCompanion() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence winnerFrames = sequence("winner", 10, 5), loserFrames = sequence("loser", 30, 5);
        CompletedAudioCall winner = audio("winner", winnerFrames);
        CallLegSummary loser = summary(new CallLegId(2, 2, 0), "loser", loserFrames, false, false);
        CompletedAudioCall resolved = new CompletedAudioCall(winner.logicalCallId(), winner.snapshot(), winner.audioBuffers(),
            winner.resolvedPolicy(), List.of(loser, winner.callLegSummaries().getFirst()), winner.nativeAudioSnapshot(), null);
        Path recording = path("elected.mp3"), loserFallback = path("loser-raw.mbe");
        assertTrue(service.capture(loserFrames, loserFallback, 0, () -> false));
        assertTrue(service.capture(winnerFrames, path("winner-raw.mbe"), 0, () -> false));
        service.audioRecorded(resolved, recording);
        await(() -> Files.exists(path("elected.mbe")));
        assertEquals(winnerFrames.getVoiceFrames().getFirst().getFrame(),
            new ObjectMapper().readTree(path("elected.mbe").toFile()).path("frames").get(0).path("hex").asText());
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertTrue(Files.exists(loserFallback));
        assertFalse(Files.exists(path("winner-raw.mbe")));
    }

    @Test void wholeAdjacentChunksCombineAndUseTheLastChunksMetadata() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("chunks", 1, 5), last = sequence("chunks", 6, 5);
        first.setSite("Earlier site"); last.setSite("Final site");
        MBECallSequence combined = sequence("chunks", 1, 10);
        service.audioRecorded(audio("chunks", combined), path("joined.mp3"));
        assertTrue(service.capture(first, path("first.mbe"), 0, () -> false));
        assertTrue(service.capture(last, path("last.mbe"), 0, () -> false));
        await(() -> Files.exists(path("joined.mbe")));
        var json = new ObjectMapper().readTree(path("joined.mbe").toFile());
        assertEquals(10, json.path("frames").size());
        assertEquals("Final site", json.path("site").asText());
        assertFalse(Files.exists(path("first.mbe")));
        assertFalse(Files.exists(path("last.mbe")));
    }

    @Test void reusedSourceTokenKeepsDifferentPiecesAndTimeslotsIndependent() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("reuse", 1, 5), second = sequence("reuse", 20, 5);
        assertTrue(service.capture(first, path("first-raw.mbe"), 0, () -> false));
        assertTrue(service.capture(second, path("second-raw.mbe"), 0, () -> false));
        service.audioRecorded(audio("reuse", second), path("second.mp3"));
        await(() -> Files.exists(path("second.mbe")));
        assertFalse(Files.exists(path("first.mbe")));
        service.audioRecorded(audio("reuse", first), path("first.mp3"));
        await(() -> Files.exists(path("first.mbe")));
        MBECallSequence otherSlot = sequence("reuse", 40, 5);
        assertTrue(service.capture(otherSlot, path("wrong-slot.mbe"), 2, () -> false));
        service.audioRecorded(audio("reuse", otherSlot), path("wrong.mp3"));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertFalse(Files.exists(path("wrong.mbe")));
        assertTrue(Files.exists(path("wrong-slot.mbe")));
    }

    @Test void partialOrDifferentEvidenceCannotClaimAWholeCodecChunk() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence raw = sequence("mismatch", 1, 10);
        assertTrue(service.capture(raw, path("raw.mbe"), 0, () -> false));
        service.audioRecorded(audio("mismatch", sequence("mismatch", 3, 5)), path("cropped.mp3"));
        service.audioRecorded(audio("mismatch", sequence("mismatch", 30, 10)), path("different.mp3"));
        CompletedAudioCall complete = audio("mismatch", raw);
        service.audioRecorded(new CompletedAudioCall(complete.logicalCallId(), complete.snapshot(), List.of(new float[160]),
            complete.resolvedPolicy(), complete.callLegSummaries(), complete.nativeAudioSnapshot(), null), path("missing.mp3"));
        assertFalse(service.isReserved(path("missing.mp3")));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        for(String name: List.of("cropped.mbe", "different.mbe", "missing.mbe")) assertFalse(Files.exists(path(name)));
        assertTrue(Files.exists(path("raw.mbe")));
    }

    @Test void repeatedIdenticalPiecesCannotClaimOneAnothersAudioRecording() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("repeated", 1, 5), second = sequence("repeated", 1, 5);
        first.setFromIdentifier("101"); first.setSite("First piece");
        second.setFromIdentifier("202"); second.setSite("Second piece");
        for(var frame: second.getVoiceFrames()) frame.setTimestamp(frame.getTimestamp() + 2_000L);
        Path firstFallback = path("first-repeat.mbe"), secondFallback = path("second-repeat.mbe");
        assertTrue(service.capture(first, firstFallback, 0, () -> false));
        assertTrue(service.capture(second, secondFallback, 0, () -> false));
        Path recording = path("only-second-repeat.mp3");
        service.audioRecorded(audio("repeated", second), recording);
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));

        assertFalse(Files.exists(MbeRecordingFiles.companionPath(recording)),
            "identical content in two pending pieces is not a unique recording match");
        assertFalse(service.isReserved(recording));
        var mapper = new ObjectMapper();
        var firstJson = mapper.readTree(firstFallback.toFile());
        var secondJson = mapper.readTree(secondFallback.toFile());
        assertEquals("101", firstJson.path("from").asText());
        assertEquals("202", secondJson.path("from").asText());
        assertEquals("First piece", firstJson.path("site").asText());
        assertEquals("Second piece", secondJson.path("site").asText());
        assertEquals(1_000L, firstJson.path("frames").get(0).path("time").asLong());
        assertEquals(3_000L, secondJson.path("frames").get(0).path("time").asLong());
        assertEquals(5, firstJson.path("frames").size());
        assertEquals(5, secondJson.path("frames").size());
    }

    @Test void identicalAudioReceiptsCannotClaimTheOnlyCodecPiece() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("audio-repeat", 1, 5), second = sequence("audio-repeat", 1, 5);
        first.setSite("First audio piece"); second.setSite("Second audio piece");
        for(var frame: second.getVoiceFrames()) frame.setTimestamp(frame.getTimestamp() + 2_000L);
        Path firstAudio = path("first-audio-repeat.mp3"), secondAudio = path("second-audio-repeat.mp3");
        service.audioRecorded(audio("audio-repeat", first, 1), firstAudio);
        service.audioRecorded(audio("audio-repeat", second, 2), secondAudio);
        Path fallback = path("only-second-audio-repeat.mbe");
        assertTrue(service.capture(second, fallback, 0, () -> false));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));

        assertFalse(Files.exists(MbeRecordingFiles.companionPath(firstAudio)));
        assertFalse(Files.exists(MbeRecordingFiles.companionPath(secondAudio)));
        assertFalse(service.isReserved(firstAudio));
        assertFalse(service.isReserved(secondAudio));
        assertEquals("recorded audio", Files.readString(firstAudio));
        assertEquals("recorded audio", Files.readString(secondAudio));
        var json = new ObjectMapper().readTree(fallback.toFile());
        assertEquals("Second audio piece", json.path("site").asText());
        assertEquals(3_000L, json.path("frames").get(0).path("time").asLong());
        assertEquals(5, json.path("frames").size());
    }

    @Test void overlappingAudioClaimsRefuseEvenWhenTheOtherReceiptHasSeveralMatchingRanges() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("overlap", 1, 5), second = sequence("overlap", 6, 5);
        MBECallSequence repeatedSecond = sequence("overlap", 6, 5);
        Path completeAudio = path("complete-overlap.mp3"), shorterAudio = path("shorter-overlap.mp3");
        service.audioRecorded(audio("overlap", sequence("overlap", 1, 10), 1), completeAudio);
        service.audioRecorded(audio("overlap", second, 2), shorterAudio);
        assertTrue(service.capture(first, path("first-overlap.mbe"), 0, () -> false));
        assertTrue(service.capture(second, path("second-overlap.mbe"), 0, () -> false));
        assertTrue(service.capture(repeatedSecond, path("repeated-overlap.mbe"), 0, () -> false));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));

        assertFalse(Files.exists(MbeRecordingFiles.companionPath(completeAudio)));
        assertFalse(Files.exists(MbeRecordingFiles.companionPath(shorterAudio)));
        assertEquals("recorded audio", Files.readString(completeAudio));
        assertEquals("recorded audio", Files.readString(shorterAudio));
        for(String name: List.of("first-overlap.mbe", "second-overlap.mbe", "repeated-overlap.mbe"))
            assertEquals(5, new ObjectMapper().readTree(path(name).toFile()).path("frames").size());
    }

    @Test void staggeredExpiryCannotReviveAPreviouslyAmbiguousGroup() throws Exception
    {
        Path barrierAudio = path("ambiguity-barrier.mp3");
        var barrier = new CountDownLatch(1);
        MbeRecordingPairing service = service((sequence, target) -> {
            MbeRecordingFiles.write(sequence, target);
            if(target.equals(MbeRecordingFiles.companionPath(barrierAudio))) barrier.countDown();
        }, 16, 1_000);
        MBECallSequence first = sequence("sticky", 1, 5), second = sequence("sticky", 1, 5);
        for(var frame: second.getVoiceFrames()) frame.setTimestamp(frame.getTimestamp() + 2_000L);
        Path firstFallback = path("sticky-first.mbe"), secondFallback = path("sticky-second.mbe");
        assertTrue(service.capture(first, firstFallback, 0, () -> true));
        assertTrue(service.capture(second, secondFallback, 0, () -> false));
        Path oldAudio = path("sticky-old.mp3");
        service.audioRecorded(audio("sticky", second, 2), oldAudio);

        // This unrelated successful pair proves the worker processed both conflicting raw pieces and the receipt.
        MBECallSequence barrierFrames = sequence("barrier", 20, 5);
        assertTrue(service.capture(barrierFrames, path("barrier-fallback.mbe"), 0, () -> false));
        service.audioRecorded(audio("barrier", barrierFrames), barrierAudio);
        assertTrue(barrier.await(2, TimeUnit.SECONDS));
        clock.addAndGet(GRACE + 1);
        await(() -> Files.exists(firstFallback) && !service.isReserved(oldAudio));
        assertFalse(Files.exists(secondFallback), "the incomplete second piece remains pending");

        Path laterAudio = path("sticky-later.mp3");
        service.audioRecorded(audio("sticky", second, 3), laterAudio);
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertFalse(Files.exists(MbeRecordingFiles.companionPath(oldAudio)));
        assertFalse(Files.exists(MbeRecordingFiles.companionPath(laterAudio)),
            "expiry must not erase the already-observed ambiguity");
        assertTrue(Files.exists(firstFallback));
        assertTrue(Files.exists(secondFallback));
        assertEquals("recorded audio", Files.readString(oldAudio));
        assertEquals("recorded audio", Files.readString(laterAudio));
    }

    @Test void incompatibleChunkFormatsAreNotJoined() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence first = sequence("format", 1, 5), second = sequence("format", 6, 5);
        second.setCodec("other-codec");
        assertTrue(service.capture(first, path("format-first.mbe"), 0, () -> false));
        assertTrue(service.capture(second, path("format-second.mbe"), 0, () -> false));
        service.audioRecorded(audio("format", sequence("format", 1, 10)), path("format.mp3"));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertFalse(Files.exists(path("format.mbe")));
        assertTrue(Files.exists(path("format-first.mbe")));
        assertTrue(Files.exists(path("format-second.mbe")));
    }

    @Test void originalRecordingEvidencePairsEncryptedFramesEvenWhenPlayableAudioHasFewerDifferentFrames() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence raw = sequence("received", 1, 10);
        raw.setEncrypted(true);
        CompletedAudioCall base = audio("received", raw);
        CallLegSummary nativeLeg = base.callLegSummaries().getFirst();
        List<TimestampedVoiceFingerprint> decrypted = List.of(new TimestampedVoiceFingerprint(987_654L, 1_000));
        CallLegSummary winner = new CallLegSummary(nativeLeg.callLegId(), nativeLeg.source(), 1_000, 2_000,
            VoiceCallQuality.EMPTY, 160L, false, false, true, null,
            (io.github.dsheirer.identifier.Identifier<?>)null, null, decrypted)
            .withActivityCallToken("received").withRecordingVoiceFrames(nativeLeg.recordingVoiceFrames());
        CompletedAudioCall filtered = new CompletedAudioCall(base.logicalCallId(), base.snapshot(),
            List.of(new float[160]), base.resolvedPolicy(), List.of(winner), base.nativeAudioSnapshot(), null);
        Path audio = path("received.mp3"), fallback = path("received-raw.mbe");
        assertTrue(service.capture(raw, fallback, 0, () -> true));
        service.audioRecorded(filtered, audio);
        await(() -> Files.exists(path("received.mbe")));
        var json = new ObjectMapper().readTree(path("received.mbe").toFile());
        assertEquals(10, json.path("frames").size());
        assertTrue(json.path("encrypted").asBoolean());
        assertFalse(Files.exists(fallback));
    }

    @Test void audioMatchingFingerprintsCannotSubstituteForUnavailableOrIncompleteRecordingEvidence() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence raw = sequence("incomplete", 1, 5);
        CompletedAudioCall base = audio("incomplete", raw);
        for(RecordingVoiceFrames evidence: List.of(RecordingVoiceFrames.UNAVAILABLE,
            new RecordingVoiceFrames(base.callLegSummaries().getFirst().recordingVoiceFrames().fingerprints(), false)))
        {
            CallLegSummary winner = base.callLegSummaries().getFirst().withRecordingVoiceFrames(evidence);
            CompletedAudioCall incomplete = new CompletedAudioCall(base.logicalCallId(), base.snapshot(),
                base.audioBuffers(), base.resolvedPolicy(), List.of(winner), base.nativeAudioSnapshot(), null);
            Path audio = path(evidence == RecordingVoiceFrames.UNAVAILABLE ? "unavailable.mp3" : "incomplete.mp3");
            service.audioRecorded(incomplete, audio);
            assertFalse(service.isReserved(audio));
        }
        assertTrue(service.capture(raw, path("incomplete-raw.mbe"), 0, () -> false));
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertTrue(Files.exists(path("incomplete-raw.mbe")));
        assertFalse(Files.exists(path("unavailable.mbe")));
        assertFalse(Files.exists(path("incomplete.mbe")));
    }

    @Test void rawExpiryStartsOnlyAfterItsPhysicalCallCompletesAndAudioReceiptsExpire() throws Exception
    {
        MbeRecordingPairing service = service();
        AtomicBoolean complete = new AtomicBoolean();
        CountDownLatch observedActive = new CountDownLatch(1), observedComplete = new CountDownLatch(1);
        assertTrue(service.capture(sequence("active", 1, 5), path("active-raw.mbe"), 0, () -> {
            if(complete.get()) { observedComplete.countDown(); return true; }
            observedActive.countDown(); return false;
        }));
        assertTrue(observedActive.await(2, TimeUnit.SECONDS));
        clock.addAndGet(GRACE * 100);
        service.audioRecorded(audio("receipt", sequence("receipt", 30, 5)), path("receipt.mp3"));
        assertTrue(service.isReserved(path("receipt.mp3")));
        // Give the receipt its full interval after worker admission, without depending on wall-clock call timestamps.
        await(() -> observedActive.getCount() == 0);
        Thread.sleep(75);
        clock.addAndGet(GRACE + 1);
        await(() -> !service.isReserved(path("receipt.mp3")));
        assertFalse(Files.exists(path("active-raw.mbe")));
        complete.set(true);
        assertTrue(observedComplete.await(2, TimeUnit.SECONDS));
        clock.addAndGet(GRACE + 1);
        await(() -> Files.exists(path("active-raw.mbe")));
    }

    @Test void blockedStorageCannotBackpressureOffersAndBoundsAreReleasedOnRejection() throws Exception
    {
        CountDownLatch writing = new CountDownLatch(1), release = new CountDownLatch(1);
        MbeRecordingPairing service = service((sequence, path) -> {
            writing.countDown();
            try { if(!release.await(3, TimeUnit.SECONDS)) throw new IOException("test writer timed out"); }
            catch(InterruptedException exception) { throw new IOException(exception); }
            MbeRecordingFiles.write(sequence, path);
        }, 2, 20);
        try
        {
            MBECallSequence matched = sequence("blocked", 1, 5);
            assertTrue(service.capture(matched, path("blocked-raw.mbe"), 0, () -> true));
            service.audioRecorded(audio("blocked", matched), path("blocked.mp3"));
            assertTrue(writing.await(2, TimeUnit.SECONDS));
            assertTrue(service.capture(sequence("pending-a", 10, 5), path("a.mbe"), 0, () -> false));
            assertTrue(service.capture(sequence("pending-b", 20, 5), path("b.mbe"), 0, () -> false));
            assertTimeoutPreemptively(Duration.ofMillis(500), () ->
                assertFalse(service.capture(sequence("overflow", 30, 5), path("overflow.mbe"), 0, () -> false)));
            service.audioRecorded(audio("rejected", sequence("rejected", 40, 5)), path("rejected.mp3"));
            assertFalse(service.isReserved(path("rejected.mp3")));
        }
        finally { release.countDown(); }
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertTrue(Files.exists(path("a.mbe")));
        assertTrue(Files.exists(path("b.mbe")));
        assertFalse(Files.exists(path("overflow.mbe")));
    }

    @Test void existingSidecarAndWriteFailurePreserveAudioAndOrdinaryCodecFiles() throws Exception
    {
        for(boolean existing: List.of(false, true))
        {
            String prefix = "collision-" + existing;
            Path audio = path(prefix + ".mp3"), companion = path(prefix + ".mbe");
            Files.writeString(audio, "valid audio");
            if(existing) Files.writeString(companion, "keep me");
            MbeRecordingPairing service = service((sequence, target) -> {
                if(target.equals(companion)) throw new IOException("injected sidecar failure");
                MbeRecordingFiles.write(sequence, target);
            }, 16, 100);
            MBECallSequence raw = sequence(prefix, 1, 5);
            assertTrue(service.capture(raw, path(prefix + "-raw.mbe"), 0, () -> false));
            service.audioRecorded(audio(prefix, raw), audio);
            await(() -> Files.exists(path(prefix + "-raw.mbe")) && !service.isReserved(audio));
            assertEquals("valid audio", Files.readString(audio));
            if(existing) assertEquals("keep me", Files.readString(companion));
            else assertFalse(Files.exists(companion));
        }
    }

    @Test void anAudioFileRemovedBeforeCodecCompletionCannotCreateAnOrphanCompanion() throws Exception
    {
        MbeRecordingPairing service = service();
        Path recording = path("removed.mp3");
        MBECallSequence raw = sequence("removed", 1, 5);
        service.audioRecorded(audio("removed", raw), recording);
        Files.delete(recording);
        assertTrue(service.capture(raw, path("removed-raw.mbe"), 0, () -> false));
        await(() -> Files.exists(path("removed-raw.mbe")) && !service.isReserved(recording));
        assertFalse(Files.exists(path("removed.mbe")));
    }

    @Test void closingFlushesRawAndWaitsForCodecWorkerLeases() throws Exception
    {
        MbeRecordingPairing service = service();
        AutoCloseable producer = service.registerProducer();
        assertNotNull(producer);
        assertFalse(service.stopAndAwait(10, TimeUnit.MILLISECONDS));
        assertNull(service.registerProducer());
        assertTrue(service.capture(sequence("draining", 1, 5), path("drained.mbe"), 0, () -> false));
        producer.close(); producer.close();
        assertTrue(service.stopAndAwait(3, TimeUnit.SECONDS));
        assertTrue(Files.exists(path("drained.mbe")));
        assertFalse(service.capture(sequence("late", 1, 5), path("late.mbe"), 0, () -> true));
    }

    @Test void unsupportedOrUnknownCaptureRemainsOwnedByTheCaller() throws Exception
    {
        MbeRecordingPairing service = service();
        MBECallSequence unknown = new MBECallSequence("APCO25-PHASE1");
        unknown.addVoiceFrame(1, "00".repeat(18));
        assertFalse(service.capture(unknown, path("unknown.mbe"), 0, () -> true));
        MBECallSequence unsupported = sequence("unsupported", 1, 5);
        unsupported.setProtocol("ANALOG");
        assertFalse(service.capture(unsupported, path("unsupported.mbe"), 0, () -> true));
        assertFalse(service.capture(sequence("slot", 1, 5), path("slot.mbe"), 3, () -> true));
    }

    private MbeRecordingPairing service()
    {
        return service(MbeRecordingFiles::write, 16, 1_000);
    }

    private MbeRecordingPairing service(MbeRecordingPairing.Writer writer, int queueCapacity, int budget)
    {
        MbeRecordingPairing service = new MbeRecordingPairing(writer, clock::get, queueCapacity, budget, GRACE);
        services.add(service);
        service.start(); service.activate();
        return service;
    }

    private Path path(String name)
    {
        Path result = directory.resolve(name);
        if(name.endsWith(".mp3") && !Files.exists(result))
        {
            try { Files.writeString(result, "recorded audio"); }
            catch(IOException exception) { throw new UncheckedIOException(exception); }
        }
        return result;
    }

    private static MBECallSequence sequence(String token, int first, int count)
    {
        MBECallSequence sequence = new MBECallSequence("APCO25-PHASE1");
        sequence.setRecordingReferenceSupplier(() -> SourceCallReference.fromToken(token));
        for(int index = 0; index < count; index++)
        {
            byte[] bytes = new byte[18]; bytes[17] = (byte)(first + index);
            sequence.addVoiceFrame(1_000 + index * 20L, HexFormat.of().formatHex(bytes));
        }
        return sequence;
    }

    private static CompletedAudioCall audio(String token, MBECallSequence frames)
    {
        return audio(token, frames, 1);
    }

    private static CompletedAudioCall audio(String token, MBECallSequence frames, long legSequence)
    {
        AudioCallId id = new AudioCallId(1, legSequence, 0);
        CallLegId leg = CallLegId.from(id);
        AudioCallSnapshot snapshot = new AudioCallSnapshot(id, null, AliasList.empty("pairing"),
            new MutableIdentifierCollection(), Set.of(), 1_000, 2_000, 1, 1, 1_000, 2_000, false, true,
            CallEncryptionState.CLEAR, true, null, VoiceCallQuality.EMPTY, leg, CallLegSource.UNKNOWN, null, null, token);
        return new CompletedAudioCall(new LogicalCallId(1, legSequence), snapshot,
            List.of(new float[frames.getVoiceFrames().size() * 160]), null,
            List.of(summary(leg, token, frames, true, false)), snapshot, null);
    }

    private static CallLegSummary summary(CallLegId leg, String token, MBECallSequence frames,
                                           boolean winner, boolean truncated)
    {
        List<TimestampedVoiceFingerprint> fingerprints = frames.getVoiceFrames().stream()
            .map(frame -> new TimestampedVoiceFingerprint(VoiceFrameFingerprint.compute(frame.getFrameBytes()),
                Math.max(1, frame.getTimestamp()))).toList();
        return new CallLegSummary(leg, CallLegSource.UNKNOWN, 1_000, 2_000, VoiceCallQuality.EMPTY,
            frames.getVoiceFrames().size() * 160L, false, truncated, winner, null,
            (io.github.dsheirer.identifier.Identifier<?>)null, null, fingerprints).withActivityCallToken(token)
            .withRecordingVoiceFrames(new RecordingVoiceFrames(fingerprints, true));
    }

    private static void await(BooleanSupplier condition) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while(!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "asynchronous codec recording did not finish");
    }
}
