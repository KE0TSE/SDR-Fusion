/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.source.tuner.configuration.TunerIdentityBinding;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TunerIdentityResolverTest
{
    private static TunerIdentityResolver.Observation usb(String serial, String port, String current)
    {
        return new TunerIdentityResolver.Observation("AIRSPY", serial, port, port, current, current != null, false);
    }

    @Test void uniqueSerialFollowsPortsWithoutChangingTheSavedReceiverId()
    {
        var first = TunerIdentityResolver.resolve(List.of(usb("radio-a", "port-a", null)), List.of());
        var moved = TunerIdentityResolver.resolve(List.of(usb("radio-a", "port-b", null)), first.bindings());
        assertEquals("port-a", moved.resolutions().getFirst().id());
        assertEquals("port-b", moved.bindings().getFirst().lastAttachment());
        assertEquals("radio-a", moved.bindings().getFirst().serial());
    }

    @Test void simultaneousPortSwapKeepsEachRadioOnItsOwnSavedIdentity()
    {
        var first = TunerIdentityResolver.resolve(List.of(usb("a", "left", null), usb("b", "right", null)), List.of());
        var swapped = TunerIdentityResolver.resolve(List.of(usb("b", "left", null), usb("a", "right", null)), first.bindings());
        assertEquals(List.of("right", "left"), swapped.resolutions().stream().map(TunerIdentityResolver.Resolution::id).toList());
        assertTrue(swapped.bindings().stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
    }

    @Test void differentSerialAtAnOccupiedLegacyPortDoesNotInheritTheOldRadiosSettings()
    {
        var first = TunerIdentityResolver.resolve(List.of(usb("a", "left", null)), List.of());
        var replacement = TunerIdentityResolver.resolve(List.of(usb("b", "left", null)), first.bindings());
        assertNotEquals("left", replacement.resolutions().getFirst().id());
        assertEquals("a", replacement.bindings().stream().filter(value -> value.id().equals("left")).findFirst().orElseThrow().serial());
    }

    @Test void duplicatesRetainSeparatePortAssignmentsAndAmbiguitySurvivesDisappearanceAndRestart()
    {
        var first = TunerIdentityResolver.resolve(List.of(usb("same", "left", null)), List.of());
        var both = TunerIdentityResolver.resolve(List.of(usb("same", "left", "left"), usb("same", "right", null)), first.bindings());
        assertEquals(2, both.resolutions().stream().map(TunerIdentityResolver.Resolution::id).distinct().count());
        assertTrue(both.bindings().stream().allMatch(TunerIdentityBinding::ambiguousSerial));
        var remaining = TunerIdentityResolver.resolve(List.of(usb("same", "right", null)), both.bindings());
        assertEquals("right", remaining.resolutions().getFirst().id());
        assertTrue(remaining.bindings().stream().allMatch(TunerIdentityBinding::ambiguousSerial));
        var unknownPort = TunerIdentityResolver.resolve(List.of(usb("same", "third", null)), remaining.bindings());
        assertEquals("third", unknownPort.resolutions().getFirst().id());
        assertTrue(unknownPort.bindings().stream().allMatch(TunerIdentityBinding::ambiguousSerial));
    }

    @Test void missingSerialUsesThePortWithoutBorrowingAKnownRadiosBinding()
    {
        var first = TunerIdentityResolver.resolve(List.of(usb("a", "left", null)), List.of());
        var missing = TunerIdentityResolver.resolve(List.of(usb(null, "left", null)), first.bindings());
        assertNotEquals("left", missing.resolutions().getFirst().id());
        assertTrue(missing.resolutions().getFirst().selectable());
        assertEquals("", missing.resolutions().getFirst().serial());
        var repeat = TunerIdentityResolver.resolve(List.of(usb(null, "left", null)), missing.bindings());
        assertEquals(missing.resolutions().getFirst().id(), repeat.resolutions().getFirst().id());
    }

    @Test void freshLegacyPortAssignmentIsPreservedWhenFirstLearningASerial()
    {
        var learned = TunerIdentityResolver.resolve(List.of(usb("a", "existing-config-id", null)), List.of());
        assertEquals("existing-config-id", learned.resolutions().getFirst().id());
    }

    @Test void sdrplayMissingOrDuplicateSerialCannotSelectANewRadio()
    {
        var missing = new TunerIdentityResolver.Observation("RSP/RSP1B", "", "slot-0", "legacy", null, false, true);
        var result = TunerIdentityResolver.resolve(List.of(missing), List.of());
        assertFalse(result.resolutions().getFirst().selectable());
        assertTrue(result.bindings().isEmpty(), "Missing API identity must not invent a saved relationship");
        var first = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "slot-0", "legacy", null, false, true);
        var second = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "slot-1", "legacy", null, false, true);
        var duplicate = TunerIdentityResolver.resolve(List.of(first, second), List.of());
        assertTrue(duplicate.resolutions().stream().noneMatch(TunerIdentityResolver.Resolution::selectable));
        var later = TunerIdentityResolver.resolve(List.of(first), duplicate.bindings());
        assertFalse(later.resolutions().getFirst().selectable(), "One remaining unit does not resolve the past collision");
    }

    @Test void alreadyRunningSdrplayRetainsItsOwnershipDuringACollision()
    {
        var first = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "slot-0", "legacy", "legacy", true, true);
        var second = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "slot-1", "legacy", null, false, true);
        var duplicate = TunerIdentityResolver.resolve(List.of(first, second), List.of());
        assertEquals("legacy", duplicate.resolutions().getFirst().id());
        assertTrue(duplicate.resolutions().getFirst().selectable());
        assertFalse(duplicate.resolutions().get(1).selectable());
    }

    @Test void blockedSdrplayDuplicatesKeepOneStickyMarkerAcrossRepeatedInventoryChanges()
    {
        var original = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "", "legacy", "legacy", true, true);
        var clone = new TunerIdentityResolver.Observation("RSP/RSP1B", "same", "", "legacy", null, false, true);
        var batch = TunerIdentityResolver.resolve(List.of(original, clone), List.of());
        assertEquals(1, batch.bindings().size());
        assertTrue(batch.bindings().getFirst().ambiguousSerial());
        for(int scan = 0; scan < 10; scan++)
        {
            batch = TunerIdentityResolver.resolve(scan % 2 == 0 ? List.of(clone) : List.of(original, clone), batch.bindings());
            assertEquals(1, batch.bindings().size());
            assertFalse(batch.resolutions().getLast().selectable());
            assertTrue(batch.bindings().getFirst().ambiguousSerial());
        }
    }

    @Test void sameSerialInDifferentFamiliesAndDuoHalvesIsNotACollision()
    {
        var first = new TunerIdentityResolver.Observation("RSP/RSPduo/1", "same", "first", "duo-one", null, false, true);
        var second = new TunerIdentityResolver.Observation("RSP/RSPduo/2", "same", "second", "duo-two", null, false, true);
        var result = TunerIdentityResolver.resolve(List.of(usb("same", "airspy", null), first, second), List.of());
        assertTrue(result.resolutions().stream().allMatch(TunerIdentityResolver.Resolution::selectable));
        assertTrue(result.bindings().stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
    }

    @Test void aProvenDuoCollisionOnOneRoleAlsoBlocksTheOtherRoleAfterRestart()
    {
        var slave = new TunerIdentityResolver.Observation("RSP/RSPduo/2", "same", "", "slave", null, false, true);
        var duplicate = TunerIdentityResolver.resolve(List.of(slave, slave), List.of());
        assertTrue(duplicate.resolutions().stream().noneMatch(TunerIdentityResolver.Resolution::selectable));
        var master = new TunerIdentityResolver.Observation("RSP/RSPduo/1", "same", "", "master", null, false, true);
        var returning = TunerIdentityResolver.resolve(List.of(master), duplicate.bindings());
        assertFalse(returning.resolutions().getFirst().selectable());
    }

    @Test void duplicateSavedBindingsCannotSilentlyRegainUniqueness()
    {
        var bindings = List.of(new TunerIdentityBinding("one", "AIRSPY", "SAME", "left", false),
            new TunerIdentityBinding("two", "AIRSPY", "SAME", "right", false));
        var result = TunerIdentityResolver.resolve(List.of(usb("SAME", "third", null)), bindings);
        assertEquals("third", result.resolutions().getFirst().id());
        assertTrue(result.bindings().stream().allMatch(TunerIdentityBinding::ambiguousSerial));
    }

    @Test void serialNormalizationRejectsVendorPlaceholdersWithoutMergingCaseSensitiveIdentifiers()
    {
        assertEquals("", TunerIdentityResolver.serial("00000000-00000000"));
        assertEquals("", TunerIdentityResolver.serial("0"));
        assertEquals("", TunerIdentityResolver.serial(" UNKNOWN "));
        assertEquals("", TunerIdentityResolver.serial("bad\u0001serial"));
        assertEquals("AbC", TunerIdentityResolver.serial(" AbC "));
        var first = TunerIdentityResolver.resolve(List.of(usb("abc", "left", null)), List.of());
        var different = TunerIdentityResolver.resolve(List.of(usb("ABC", "right", null)), first.bindings());
        assertEquals("right", different.resolutions().getFirst().id());
        assertTrue(different.bindings().stream().noneMatch(TunerIdentityBinding::ambiguousSerial));
    }
}
