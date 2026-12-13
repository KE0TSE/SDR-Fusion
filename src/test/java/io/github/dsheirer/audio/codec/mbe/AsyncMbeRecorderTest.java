/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.codec.mbe;

import static org.junit.jupiter.api.Assertions.*;
import io.github.dsheirer.alias.Alias;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.alias.AliasListDefinition;
import io.github.dsheirer.alias.AliasListFamily;
import io.github.dsheirer.alias.id.talkgroup.Talkgroup;
import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.bits.IntField;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.identifier.IdentifierCollection;
import io.github.dsheirer.identifier.IdentifierUpdateNotification;
import io.github.dsheirer.identifier.configuration.FrequencyConfigurationIdentifier;
import io.github.dsheirer.message.IMessage;
import io.github.dsheirer.module.decode.p25.audio.P25P1CallSequenceRecorder;
import io.github.dsheirer.module.decode.p25.identifier.patch.APCO25PatchGroup;
import io.github.dsheirer.module.decode.p25.identifier.talkgroup.APCO25Talkgroup;
import io.github.dsheirer.module.decode.p25.phase1.message.lc.LinkControlWord;
import io.github.dsheirer.module.decode.p25.phase1.message.lc.LinkControlWordFactory;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDU1Message;
import io.github.dsheirer.module.decode.p25.phase1.message.tdu.TDUMessage;
import io.github.dsheirer.module.decode.p25.reference.Vendor;
import io.github.dsheirer.preference.UserPreferences;
import io.github.dsheirer.preference.directory.DirectoryPreference;
import io.github.dsheirer.protocol.Protocol;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AsyncMbeRecorderTest
{
    @TempDir Path directory;

    @Test void pairingActivationPrecedesEnabledCaptureAndFollowsAliasChanges() throws Exception
    {
        var activations = new AtomicInteger();
        var recorder = new ReferenceRecorder()
        { @Override void activateMbeRecordingPairing() { activations.incrementAndGet(); } };
        var async = new AsyncMbeRecorder(recorder, null, true);
        async.start();
        try
        {
            assertEquals(1, activations.get(), "audio may complete before the first codec sequence flushes");
            async.start();
            assertEquals(1, activations.get(), "an already-active session must not reacquire startup state");
            async.getMessageListener().receive(new Message(1));
            assertEquals(2, activations.get());
        }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);

        var aliases = new AliasList(new AliasListDefinition("Test", AliasListFamily.P25));
        var alias = new Alias("Dispatch");
        alias.setMatchIdentifier(new Talkgroup(Protocol.APCO25, 123));
        aliases.addAlias(alias);
        activations.set(0);
        var selected = new AsyncMbeRecorder(recorder, aliases, false);
        selected.start();
        try
        {
            assertEquals(0, activations.get());
            aliases.removeAlias(alias); alias.setRecordMbe(true); aliases.addAlias(alias);
            selected.getMessageListener().receive(new Message(1));
            assertEquals(1, activations.get(), "enabling codec recording must activate pairing before enqueue");
        }
        finally { selected.stop(); }
        selected.completion().get(3, TimeUnit.SECONDS);
    }

    @Test void completionContextFreezesAtIngressAndSurvivesLaterBindingsAndSessionBoundaries() throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sequences = new java.util.concurrent.atomic.AtomicReferenceArray<MBECallSequence>(4);
        CountDownLatch[] created = {new CountDownLatch(1), new CountDownLatch(1),
            new CountDownLatch(1), new CountDownLatch(1)};
        var recorder = new MBECallSequenceRecorder(preferences(), 851000000, "Test", "Test")
        {
            @Override public void stop() { }
            @Override public void receive(IMessage message)
            {
                int index = (int)message.getTimestamp() - 1;
                if(index == 0)
                {
                    entered.countDown();
                    try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                    catch(InterruptedException exception) { throw new AssertionError(exception); }
                }
                MBECallSequence sequence = newCallSequence("APCO25-PHASE1", 0);
                for(int frame = 0; frame < 5; frame++) sequence.addVoiceFrame(frame * 20, "00".repeat(18));
                sequences.set(index, sequence);
                created[index].countDown();
            }
        };
        var first = new io.github.dsheirer.audio.call.CallAttribution("first");
        var second = new io.github.dsheirer.audio.call.CallAttribution("second");
        var third = new io.github.dsheirer.audio.call.CallAttribution("third");
        var fourth = new io.github.dsheirer.audio.call.CallAttribution("fourth");
        var async = new AsyncMbeRecorder(recorder, null, true);
        async.start();
        try
        {
            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("first", 0, first));
            async.getMessageListener().receive(new Message(1));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("second", 0, second));
            async.getMessageListener().receive(new Message(2));
            release.countDown();
            assertTrue(created[0].await(2, TimeUnit.SECONDS));
            assertTrue(created[1].await(2, TimeUnit.SECONDS));
            assertEquals(io.github.dsheirer.audio.call.SourceCallReference.fromToken("first"),
                sequences.get(0).getRecordingCallReference());
            assertFalse(sequences.get(0).getRecordingCaptureComplete().getAsBoolean());
            assertFalse(sequences.get(1).getRecordingCaptureComplete().getAsBoolean());
            second.complete();
            assertFalse(sequences.get(0).getRecordingCaptureComplete().getAsBoolean(),
                "a later binding's completion must not release the earlier capture");
            assertTrue(sequences.get(1).getRecordingCaptureComplete().getAsBoolean());
            first.complete();
            assertTrue(sequences.get(0).getRecordingCaptureComplete().getAsBoolean());

            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("third", 0, third));
            async.getMessageListener().receive(new Message(3));
            assertTrue(created[2].await(2, TimeUnit.SECONDS));
            assertFalse(sequences.get(2).getRecordingCaptureComplete().getAsBoolean());
            async.reset();
            assertTrue(sequences.get(2).getRecordingCaptureComplete().getAsBoolean());

            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("fourth", 0, fourth));
            async.getMessageListener().receive(new Message(4));
            assertTrue(created[3].await(2, TimeUnit.SECONDS));
            assertFalse(sequences.get(3).getRecordingCaptureComplete().getAsBoolean());
            async.stop();
            assertTrue(sequences.get(3).getRecordingCaptureComplete().getAsBoolean());
            var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(sequences.get(0));
            assertFalse(json.has("recordingCaptureComplete"));
            assertFalse(json.has("recordingCallReference"));
        }
        finally { release.countDown(); async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
    }

    @Test void producerLeaseRemainsOwnedUntilBlockedFileWorkFinishes() throws Exception
    {
        var registered = new AtomicInteger();
        var closed = new AtomicInteger();
        var recorder = new BlockingRecorder()
        {
            @Override AutoCloseable registerMbeRecordingProducer()
            {
                registered.incrementAndGet();
                return closed::incrementAndGet;
            }
        };
        var async = new AsyncMbeRecorder(recorder, null, true);
        async.start();
        try
        {
            async.start();
            assertEquals(1, registered.get());
            async.getMessageListener().receive(new Message(1));
            assertTrue(recorder.entered.await(2, TimeUnit.SECONDS));
            async.stop();
            assertEquals(0, closed.get(), "stop must not release ownership while its writer is still running");
        }
        finally { recorder.release.countDown(); async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        assertEquals(1, closed.get());
    }

    @Test void rejectedProducerCannotStartUnownedCodecFileWork() throws Exception
    {
        var received = new AtomicInteger();
        var recorder = new ReferenceRecorder()
        {
            @Override AutoCloseable registerMbeRecordingProducer() { return null; }
            @Override public void receive(IMessage message) { received.incrementAndGet(); }
        };
        var async = new AsyncMbeRecorder(recorder, null, true);
        async.start();
        async.getMessageListener().receive(new Message(1));
        async.stop();
        async.completion().get(1, TimeUnit.SECONDS);
        assertEquals(0, received.get());
    }

    @Test void startupFailureReleasesItsProducerLease()
    {
        var closed = new AtomicInteger();
        var recorder = new ReferenceRecorder()
        {
            @Override AutoCloseable registerMbeRecordingProducer() { return closed::incrementAndGet; }
            @Override void activateMbeRecordingPairing() { throw new IllegalStateException("Injected start failure"); }
        };
        var async = new AsyncMbeRecorder(recorder, null, true);
        assertThrows(IllegalStateException.class, async::start);
        assertEquals(1, closed.get());
        assertTrue(async.completion().isDone());
    }

    @Test void selectedFrameCopyPreservesOnlyTheSerializedEnvelope() throws Exception
    {
        var sequence = new MBECallSequence("NXDN");
        sequence.setCodec("HALF_RATE"); sequence.setCallType("GROUP CONFERENCE");
        sequence.setFromIdentifier("101"); sequence.setToIdentifier("123");
        sequence.setSystem("System"); sequence.setSite("Site"); sequence.setEncrypted(true);
        sequence.setRecordingIdentifiers(new io.github.dsheirer.identifier.MutableIdentifierCollection());
        sequence.setRecordingReferenceSupplier(() -> io.github.dsheirer.audio.call.SourceCallReference.fromToken("call"));
        sequence.setRecordingCaptureComplete(() -> false);
        for(int frame = 0; frame < 6; frame++)
            sequence.addEncryptedVoiceFrame(frame * 20, "00".repeat(9), 1, 2, "00112233");
        var selected = new java.util.ArrayList<>(sequence.getVoiceFrames().subList(0, 5));
        var copy = sequence.copyWithVoiceFrames(selected);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var expected = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(sequence);
        expected.set("frames", mapper.valueToTree(selected));
        assertEquals(expected, mapper.valueToTree(copy));
        assertNull(copy.getRecordingIdentifiers());
        assertNull(copy.getRecordingCallReference());
        assertTrue(copy.getRecordingCaptureComplete().getAsBoolean());
        selected.clear();
        assertEquals(5, copy.getVoiceFrames().size());
    }

    @Test void atomicWriterPreservesExistingFilesAndDanglingSymlinks() throws Exception
    {
        var sequence = new MBECallSequence("APCO25-PHASE1");
        for(int frame = 0; frame < 5; frame++) sequence.addVoiceFrame(frame * 20, "00".repeat(18));
        Path existing = directory.resolve("existing.mbe");
        Files.writeString(existing, "retained");
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> MbeRecordingFiles.write(sequence, existing));
        assertEquals("retained", Files.readString(existing));
        Path dangling = directory.resolve("dangling.mbe");
        Files.createSymbolicLink(dangling, directory.resolve("absent"));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> MbeRecordingFiles.write(sequence, dangling));
        assertTrue(Files.isSymbolicLink(dangling));
        assertEquals(directory.resolve("name.with.dots.mbe"),
            MbeRecordingFiles.companionPath(directory.resolve("name.with.dots.mp3")));
        try(var paths = Files.list(directory)) { assertEquals(2, paths.count()); }
    }

    @Test void standaloneTimeslotNamesAreSharedByDmrAndP25AndNeverDuplicateExplicitTags() throws Exception
    {
        var recorder = new ReferenceRecorder();
        int callNumber = 0;
        for(String protocol: List.of("DMR", "APCO25-PHASE2"))
        {
            for(int timeslot = 0; timeslot <= 2; timeslot++)
            {
                for(boolean explicitTag: timeslot == 0 ? List.of(false) : List.of(false, true))
                {
                    var sequence = new MBECallSequence(protocol);
                    sequence.setToIdentifier("123");
                    sequence.setFromIdentifier("456");
                    for(int frame = 0; frame < 5; frame++)
                        sequence.addVoiceFrame(1_000 + frame * 20L, "00".repeat(9));
                    if(explicitTag) recorder.writeCallSequence(sequence, "TS" + timeslot);
                    else recorder.writeCallSequence(sequence, null, timeslot);

                    String suffix = "_851000000_" + ++callNumber +
                        (timeslot > 0 ? "_TS" + timeslot : "") + "_123_456.mbe";
                    try(var files = Files.list(directory))
                    {
                        Path saved = files.filter(path -> path.getFileName().toString().endsWith(suffix))
                            .findFirst().orElseThrow();
                        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(saved.toFile());
                        assertEquals(protocol, json.path("protocol").asText());
                        assertEquals(5, json.path("frames").size());
                    }
                }
            }
        }
        try(var files = Files.list(directory)) { assertEquals(10, files.count()); }
    }

    @Test void standaloneFrequencyUsesTheFrozenCaptureBeforeAndAfterSourceRotation() throws Exception
    {
        var async = new AsyncMbeRecorder(new ReferenceRecorder(), null, true);
        long oldFrequency = 852_000_000L, newFrequency = 853_000_000L;
        async.start();
        try
        {
            async.getIdentifierUpdateListener().receive(new IdentifierUpdateNotification(
                FrequencyConfigurationIdentifier.create(oldFrequency), IdentifierUpdateNotification.Operation.SILENT_ADD, 0));
            async.getMessageListener().receive(new Message(1));
            async.getIdentifierUpdateListener().receive(new IdentifierUpdateNotification(
                FrequencyConfigurationIdentifier.create(newFrequency), IdentifierUpdateNotification.Operation.SILENT_ADD, 0));
            async.getMessageListener().receive(new Message(2)); // Flush the old capture after the source has rotated.
            async.getMessageListener().receive(new Message(1));
        }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);

        try(var files = Files.list(directory))
        {
            var names = files.map(path -> path.getFileName().toString()).toList();
            assertEquals(2, names.size());
            assertTrue(names.stream().anyMatch(name -> name.endsWith("_" + oldFrequency + "_1.mbe")));
            assertTrue(names.stream().anyMatch(name -> name.endsWith("_" + newFrequency + "_2.mbe")));
        }
    }

    @Test void standaloneFrequencyFallsBackToTheConfiguredSourceWhenCaptureHasNoUsableFrequency() throws Exception
    {
        var recorder = new ReferenceRecorder();
        for(Long frequency: new Long[]{null, 0L, -1L})
        {
            var sequence = new MBECallSequence("APCO25-PHASE1");
            if(frequency != null) sequence.setRecordingIdentifiers(new IdentifierCollection(
                List.of(FrequencyConfigurationIdentifier.create(frequency))));
            for(int frame = 0; frame < 5; frame++) sequence.addVoiceFrame(1_000 + frame * 20L, "00".repeat(18));
            recorder.writeCallSequence(sequence);
        }
        try(var files = Files.list(directory))
        {
            var names = files.map(path -> path.getFileName().toString()).toList();
            assertEquals(3, names.size());
            assertTrue(names.stream().allMatch(name -> name.contains("_851000000_")));
        }
    }

    @Test void blockedDiskAndSaturatedQueueNeverRunAssemblyOrWritingOnProducer() throws Exception
    {
        var recorder = new BlockingRecorder();
        var async = new AsyncMbeRecorder(recorder, null, true, 2);
        async.start();
        try
        {
            async.getMessageListener().receive(new Message(1));
            assertTrue(recorder.entered.await(2, TimeUnit.SECONDS));
            // A blocked disk cannot prevent this separate producer from finishing its bounded offers.
            var producer = new Thread(() -> {
                for(int i = 0; i < 1000; i++) async.getMessageListener().receive(new Message(2));
            }, "test-decoder");
            producer.start(); producer.join(2000);
            assertFalse(producer.isAlive(), "decoder waited for blocked MBE storage");
            async.stop(); // Also must not wait for disk.
        }
        finally { recorder.release.countDown(); async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        assertEquals("mbe-recording", recorder.writerThread);
        assertEquals(1, recorder.writes.get());
        assertTrue(recorder.discards.get() >= 2, "overflow must discard the interrupted sequence");
        try(var files = Files.list(directory)) { assertEquals(1, files.count()); }
    }

    @Test void restartingWhileOldStorageIsBlockedDoesNotWaitOrReuseItsDelegateConcurrently() throws Exception
    {
        var recorder = new BlockingRecorder();
        var async = new AsyncMbeRecorder(recorder, null, true, 2);
        async.start();
        try
        {
            async.getMessageListener().receive(new Message(1));
            assertTrue(recorder.entered.await(2, TimeUnit.SECONDS));
            var restart = new Thread(() -> {
                async.stop(); async.start();
                async.getMessageListener().receive(new Message(2));
                async.stop();
            }, "test-channel-restart");
            restart.start(); restart.join(2000);
            assertFalse(restart.isAlive(), "channel restart waited for old MBE storage");
            assertEquals(1, recorder.secondReceived.getCount(), "new session must not concurrently use the delegate");
        }
        finally { recorder.release.countDown(); async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        assertEquals(0, recorder.secondReceived.getCount(), "replacement session must drain accepted messages");
        assertEquals(1, recorder.writes.get());
    }

    @Test void completedFilesAppearOnlyAfterJsonClosesAndKeepTheSameContents() throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sequence = new MBECallSequence("APCO25-PHASE1")
        {
            @Override public List<VoiceFrame> getVoiceFrames()
            {
                entered.countDown();
                try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                catch(InterruptedException exception) { throw new AssertionError(exception); }
                return super.getVoiceFrames();
            }
        };
        for(int frame = 0; frame < 5; frame++) sequence.addVoiceFrame(frame * 20, "00".repeat(18));
        var recorder = new ReferenceRecorder();
        var writer = new Thread(() -> recorder.writeCallSequence(sequence));
        writer.start();
        try
        {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            try(var paths = Files.list(directory))
            {
                var names = paths.map(path -> path.getFileName().toString()).toList();
                assertEquals(1, names.size());
                assertTrue(names.getFirst().endsWith(".tmp"));
                assertTrue(names.stream().noneMatch(name -> name.endsWith(".mbe")));
            }
        }
        finally { release.countDown(); writer.join(3000); }
        assertFalse(writer.isAlive());
        try(var paths = Files.list(directory))
        {
            var files = paths.toList(); assertEquals(1, files.size());
            assertTrue(files.getFirst().toString().endsWith(".mbe"));
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            assertEquals(mapper.readTree(mapper.writeValueAsBytes(sequence)), mapper.readTree(files.getFirst().toFile()));
        }
    }

    @Test void failedSerializationLeavesNeitherCompletedFileNorTemporaryFile() throws Exception
    {
        var sequence = new MBECallSequence("DMR")
        { @Override public List<VoiceFrame> getVoiceFrames() { throw new IllegalStateException("Injected write failure"); } };
        for(int frame = 0; frame < 5; frame++) sequence.addVoiceFrame(frame * 20, "00".repeat(9));
        new ReferenceRecorder().writeCallSequence(sequence);
        try(var paths = Files.list(directory)) { assertEquals(0, paths.count()); }
    }

    @Test void filenameReferencesFreezeAtIngressAndStayWithTheCorrectTimeslotAndCall() throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var recorder = new ReferenceRecorder()
        {
            private boolean blocked;
            @Override public void receive(IMessage message)
            {
                if(!blocked)
                {
                    blocked = true; entered.countDown();
                    try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                    catch(InterruptedException exception) { throw new AssertionError(exception); }
                }
                super.receive(message);
            }
        };
        var async = new AsyncMbeRecorder(recorder, null, true);
        var bus = new com.google.common.eventbus.EventBus();
        async.setInterModuleEventBus(bus);
        async.start();
        try
        {
            bus.post(new io.github.dsheirer.audio.call.AudioActivityCallEvent("first-call", 1));
            async.getMessageListener().receive(new Message(1, 1));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            bus.post(new io.github.dsheirer.audio.call.AudioActivityCallEvent("other-timeslot", 2));
            async.getMessageListener().receive(new Message(1, 2));
            bus.post(new io.github.dsheirer.audio.call.AudioActivityCallEvent("next-call", 1));
            async.getMessageListener().receive(new Message(2, 1)); // Flush first after the next binding arrives.
            async.getMessageListener().receive(new Message(1, 1));
        }
        finally { release.countDown(); async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        try(var paths = Files.list(directory))
        {
            var files = paths.toList(); assertEquals(3, files.size());
            for(String token: List.of("first-call", "other-timeslot", "next-call"))
            {
                String reference = io.github.dsheirer.audio.call.SourceCallReference.fromToken(token);
                Path file = files.stream().filter(path -> path.toString().endsWith("_call-" + reference + ".mbe"))
                    .findFirst().orElseThrow();
                var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(file.toFile());
                assertEquals(5, json.path("frames").size());
                assertFalse(json.has("recordingCallReference"));
                assertFalse(json.has("recordingReferenceSupplier"));
                assertEquals(2, json.path("version").asInt());
            }
        }
    }

    @Test void completedOldBindingsAndMixedCallsCannotClaimAReference() throws Exception
    {
        var recorder = new ReferenceRecorder();
        var async = new AsyncMbeRecorder(recorder, null, true);
        async.start();
        try
        {
            var old = new io.github.dsheirer.audio.call.CallAttribution("old-call"); old.complete();
            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("old-call", 0, old));
            async.getMessageListener().receive(new Message(1));
            async.getMessageListener().receive(new Message(2));
            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("call-a", 0));
            async.getMessageListener().receive(new Message(1));
            async.activityCallBound(new io.github.dsheirer.audio.call.AudioActivityCallEvent("call-b", 0));
            async.getMessageListener().receive(new Message(1));
        }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        try(var paths = Files.list(directory))
        {
            var files = paths.toList(); assertEquals(2, files.size());
            assertTrue(files.stream().noneMatch(path -> path.toString().contains("_call-")));
        }
    }

    @Test void allExistingCodecFamiliesUseIndependentAliasSelections()
    {
        for(var entry: List.of(new Object[]{"APCO25-PHASE1", Protocol.APCO25, AliasListFamily.P25},
            new Object[]{"APCO25-PHASE2", Protocol.APCO25, AliasListFamily.P25},
            new Object[]{"DMR", Protocol.DMR, AliasListFamily.DMR},
            new Object[]{"NXDN", Protocol.NXDN, AliasListFamily.NXDN}))
        {
            var definition = new AliasListDefinition("Test", (AliasListFamily)entry[2]);
            var aliases = new AliasList(definition);
            Alias selected = new Alias("Dispatch");
            selected.setMatchIdentifier(new Talkgroup((Protocol)entry[1], 123));
            selected.setRecordMbe(true); selected.setRecordable(false);
            aliases.addAlias(selected);
            var sequence = new MBECallSequence((String)entry[0]);
            sequence.setCallType(entry[1] == Protocol.NXDN ? "GROUP CONFERENCE" : "GROUP");
            sequence.setToIdentifier("123");
            assertTrue(aliases.isMbeRecordingEnabled());
            assertTrue(MbeAliasRecordingPolicy.matches(aliases, sequence, null));
            sequence.setToIdentifier("124");
            assertFalse(MbeAliasRecordingPolicy.matches(aliases, sequence, null));
        }
    }

    private static AliasList selectedTalkgroup(int talkgroup)
    {
        var aliases = new AliasList(new AliasListDefinition("Test", AliasListFamily.P25));
        var alias = new Alias("Dispatch");
        alias.setMatchIdentifier(new Talkgroup(Protocol.APCO25, talkgroup));
        alias.setRecordMbe(true);
        aliases.addAlias(alias);
        return aliases;
    }

    @Test void patchSelectionRequiresTheSameSupergroupAndKnownMembership()
    {
        var patch = APCO25PatchGroup.create(9001);
        patch.getValue().addPatchedTalkgroup(APCO25Talkgroup.create(1201));
        var context = new IdentifierCollection(List.of(patch));
        var sequence = new MBECallSequence(P25P1CallSequenceRecorder.PROTOCOL);
        sequence.setCallType("GROUP");
        var member = selectedTalkgroup(1201);
        sequence.setToIdentifier("P:9001");
        assertTrue(MbeAliasRecordingPolicy.matches(selectedTalkgroup(9001), sequence, context));
        assertTrue(MbeAliasRecordingPolicy.matches(member, sequence, context));
        assertFalse(MbeAliasRecordingPolicy.matches(selectedTalkgroup(1202), sequence, context));
        assertFalse(MbeAliasRecordingPolicy.matches(member, sequence,
            new IdentifierCollection(List.of(APCO25PatchGroup.create(9001)))));
        sequence.setToIdentifier("P:900");
        assertFalse(MbeAliasRecordingPolicy.matches(member, sequence, context));
        sequence.setToIdentifier("9001");
        assertTrue(MbeAliasRecordingPolicy.matches(member, sequence, context));
    }

    @Test void regroupRecordingUsesCapturedMembersAndKeepsTheOriginalDestination() throws Exception
    {
        var patch = APCO25PatchGroup.create(9001);
        patch.getValue().addPatchedTalkgroup(APCO25Talkgroup.create(1201));
        var bits = new CorrectedBinaryMessage(72);
        bits.setInt(Vendor.MOTOROLA.getValue(), IntField.length8(8));
        bits.setInt(9001, IntField.length16(32));
        bits.setInt(101, IntField.length24(48));
        var word = LinkControlWordFactory.create(bits, 1_000L, false);
        word.setValid(true);
        var voice = new LDU1Message(new CorrectedBinaryMessage(1568), 0x123, 1_000L)
        {
            @Override public LinkControlWord getLinkControlWord() { return word; }
        };
        var recorder = new P25P1CallSequenceRecorder(preferences(), 851000000, "Test", "Test");
        var async = new AsyncMbeRecorder(recorder, selectedTalkgroup(1201), false);
        async.start();
        try
        {
            var updates = async.getIdentifierUpdateListener();
            updates.receive(new IdentifierUpdateNotification(patch, IdentifierUpdateNotification.Operation.ADD, 0));
            async.getMessageListener().receive(voice);
            updates.receive(new IdentifierUpdateNotification(patch, IdentifierUpdateNotification.Operation.REMOVE, 0));
            async.getMessageListener().receive(new TDUMessage(new CorrectedBinaryMessage(28), 0x123, 1_200L));
        }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        try(var files = Files.list(directory))
        {
            var paths = files.toList();
            assertEquals(1, paths.size());
            var saved = paths.getFirst();
            assertTrue(saved.getFileName().toString().endsWith("_851000000_1_P9001_101.mbe"));
            var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(saved.toFile());
            assertEquals("P:9001", json.path("to").asText());
            assertEquals("101", json.path("from").asText());
            assertEquals(9, json.path("frames").size());
            assertFalse(json.has("recordingIdentifiers"));
        }
    }

    @Test void disablingAndReenablingCaptureCannotJoinFramesAcrossTheGap() throws Exception
    {
        var aliases = new AliasList(new AliasListDefinition("Test", AliasListFamily.P25));
        var alias = new Alias("Dispatch");
        alias.setMatchIdentifier(new Talkgroup(Protocol.APCO25, 123));
        alias.setRecordMbe(true); aliases.addAlias(alias);
        var firstFrames = new CountDownLatch(5);
        var recorder = new MBECallSequenceRecorder(preferences(), 851000000, "Test", "Test")
        {
            private MBECallSequence sequence;
            @Override public void receive(IMessage message)
            {
                if(message.getTimestamp() == 2) { stop(); return; }
                if(sequence == null)
                {
                    sequence = newCallSequence("APCO25-PHASE1", 0);
                    sequence.setCallType("GROUP"); sequence.setToIdentifier("123");
                }
                sequence.addVoiceFrame(message.getTimestamp(), "00".repeat(18));
                firstFrames.countDown();
            }
            @Override public void stop()
            {
                writeCallSequence(sequence);
                sequence = null;
            }
        };
        var async = new AsyncMbeRecorder(recorder, aliases, false);
        async.start();
        try
        {
            for(int i = 0; i < 5; i++) async.getMessageListener().receive(new Message(1));
            assertTrue(firstFrames.await(2, TimeUnit.SECONDS));
            aliases.removeAlias(alias); alias.setRecordMbe(false); aliases.addAlias(alias);
            async.getMessageListener().receive(new Message(1)); // Disabled capture establishes a gap.
            aliases.removeAlias(alias); alias.setRecordMbe(true); aliases.addAlias(alias);
            for(int i = 0; i < 5; i++) async.getMessageListener().receive(new Message(1));
            async.getMessageListener().receive(new Message(2));
        }
        finally { async.stop(); }
        async.completion().get(3, TimeUnit.SECONDS);
        try(var files = Files.list(directory))
        {
            var paths = files.toList(); assertEquals(1, paths.size());
            var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(paths.getFirst().toFile());
            assertEquals(5, json.path("frames").size());
            assertFalse(json.has("recordingIdentifiers"));
        }
    }

    private class ReferenceRecorder extends MBECallSequenceRecorder
    {
        private final MBECallSequence[] sequences = new MBECallSequence[3];
        ReferenceRecorder() { super(preferences(), 851000000, "Test", "Test"); }
        @Override public void receive(IMessage message)
        {
            int slot = message.getTimeslot();
            if(message.getTimestamp() == 2) { flush(slot); return; }
            if(sequences[slot] == null) sequences[slot] = newCallSequence("APCO25-PHASE1", slot);
            for(int frame = 0; frame < 5; frame++) sequences[slot].addVoiceFrame(frame * 20, "00".repeat(18));
        }
        private void flush(int slot)
        {
            writeCallSequence(sequences[slot], slot > 0 ? "TS" + slot : null, slot);
            sequences[slot] = null;
        }
        @Override public void stop() { for(int slot = 0; slot < sequences.length; slot++) flush(slot); }
    }

    private class BlockingRecorder extends MBECallSequenceRecorder
    {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger writes = new AtomicInteger(), discards = new AtomicInteger();
        final CountDownLatch secondReceived = new CountDownLatch(1);
        String writerThread;
        BlockingRecorder() { super(preferences(), 851000000, "Test", "Test"); }
        @Override public void receive(IMessage message)
        {
            if(message.getTimestamp() == 1) writeCallSequence(sequence());
            else if(message.getTimestamp() == 2) secondReceived.countDown();
        }
        @Override protected void writeCallSequence(MBECallSequence sequence, String tag, int timeslot)
        {
            writerThread = Thread.currentThread().getName();
            entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
            catch(InterruptedException exception) { throw new AssertionError(exception); }
            super.writeCallSequence(sequence, tag, timeslot);
            writes.incrementAndGet();
        }
        @Override public void stop() { discards.incrementAndGet(); }
        private MBECallSequence sequence()
        {
            var sequence = new MBECallSequence("APCO25-PHASE1");
            sequence.setCallType("GROUP"); sequence.setToIdentifier("123");
            for(int i = 0; i < 5; i++) sequence.addVoiceFrame(i * 20, "00".repeat(18));
            return sequence;
        }
    }

    private UserPreferences preferences()
    {
        return new UserPreferences()
        {
            private final DirectoryPreference recording = new DirectoryPreference(type -> {})
            { @Override public Path getDirectoryRecording() { return directory; } };
            @Override public DirectoryPreference getDirectoryPreference() { return recording; }
        };
    }

    private record Message(long getTimestamp, int getTimeslot) implements IMessage
    {
        Message(long timestamp) { this(timestamp, 0); }
        public long getTimestamp() { return getTimestamp; }
        public boolean isValid() { return true; }
        public Protocol getProtocol() { return Protocol.APCO25; }
        public int getTimeslot() { return getTimeslot; }
        public List<Identifier> getIdentifiers() { return List.of(); }
    }
}
