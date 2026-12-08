/* Copyright (C) 2026. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.source.tuner.configuration.TunerIdentityBinding;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Resolves observed hardware to unchanged saved receiver IDs; confined to the discovery worker. */
public final class TunerIdentityResolver
{
    record Observation(String family, String serial, String attachment, String legacyId,
                       String currentId, boolean running, boolean serialRequired) { }
    record Resolution(String id, String serial, boolean selectable) { }
    record Batch(List<Resolution> resolutions, List<TunerIdentityBinding> bindings) { }

    public static String serial(String value)
    {
        if(value == null) return "";
        String normalized = value.trim();
        if(normalized.isEmpty() || normalized.length() > 256 || normalized.chars().anyMatch(Character::isISOControl) ||
            normalized.equalsIgnoreCase("unknown") || normalized.replace("-", "").matches("0+")) return "";
        // USB serial strings are identifiers, including their case. Vendor binary serial readers already
        // supply a consistent hexadecimal representation; arbitrary RTL strings must not be folded together.
        return normalized;
    }

    private static String key(String family, String serial) { return family + "\n" + serial; }

    static Batch resolve(List<Observation> observations, List<TunerIdentityBinding> saved)
    {
        Map<String,TunerIdentityBinding> bindings = new LinkedHashMap<>();
        saved.forEach(binding -> bindings.put(binding.id(), binding));
        Map<String,Integer> counts = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for(TunerIdentityBinding binding: saved)
            if(binding.ambiguousSerial() && !binding.serial().isEmpty())
                ambiguous.add(key(binding.family(), serial(binding.serial())));
        Map<String,Integer> savedCounts = new HashMap<>();
        for(TunerIdentityBinding binding: saved)
            if(!serial(binding.serial()).isEmpty()) savedCounts.merge(key(binding.family(), serial(binding.serial())), 1, Integer::sum);
        savedCounts.forEach((key, count) -> { if(count > 1) ambiguous.add(key); });
        for(Observation observation: observations)
        {
            String serial = serial(observation.serial());
            if(!serial.isEmpty()) counts.merge(key(observation.family(), serial), 1, Integer::sum);
        }
        counts.forEach((key, count) -> { if(count > 1) ambiguous.add(key); });
        // Duo roles are counted separately so its legitimate master/slave pair is one radio. A collision
        // proven on either role still invalidates the physical serial for both roles, including later scans.
        for(String collision: List.copyOf(ambiguous))
        {
            if(collision.startsWith("RSP/RSPduo/1\n"))
                ambiguous.add(collision.replaceFirst("RSP/RSPduo/1", "RSP/RSPduo/2"));
            else if(collision.startsWith("RSP/RSPduo/2\n"))
                ambiguous.add(collision.replaceFirst("RSP/RSPduo/2", "RSP/RSPduo/1"));
        }
        // Ambiguity survives a disappearance and restart: the remaining unit may be the other physical radio.
        bindings.replaceAll((id, binding) -> ambiguous.contains(key(binding.family(), serial(binding.serial()))) ?
            new TunerIdentityBinding(id, binding.family(), binding.serial(), binding.lastAttachment(), true) : binding);
        List<Resolution> resolved = new ArrayList<>();
        Set<String> assigned = new HashSet<>();
        for(Observation observation: observations)
        {
            String serial = serial(observation.serial());
            boolean collision = !serial.isEmpty() && ambiguous.contains(key(observation.family(), serial));
            String id = observation.currentId();
            if(id == null && !serial.isEmpty() && !collision)
            {
                List<TunerIdentityBinding> matches = bindings.values().stream().filter(binding ->
                    binding.family().equals(observation.family()) && serial(binding.serial()).equals(serial)).toList();
                if(matches.size() == 1) id = matches.getFirst().id();
                else if(matches.size() > 1) collision = true;
            }
            if(id == null && !observation.serialRequired())
            {
                List<TunerIdentityBinding> attached = bindings.values().stream().filter(binding ->
                    binding.family().equals(observation.family()) &&
                    binding.lastAttachment().equals(observation.attachment()) &&
                    (serial(binding.serial()).equals(serial) || binding.serial().isEmpty())).toList();
                if(attached.size() == 1) id = attached.getFirst().id();
            }
            if(id == null || assigned.contains(id))
            {
                id = observation.legacyId();
                if(bindings.containsKey(id) || assigned.contains(id))
                    id = observation.family() + " receiver " + UUID.randomUUID();
            }
            assigned.add(id);
            boolean selectable = !observation.serialRequired() || !serial.isEmpty() && !collision || observation.running();
            // The SDK has no physical attachment key. One sticky marker is enough for an unselectable RSP
            // serial; never create a saved receiver for each scan position of a blocked duplicate.
            boolean blockedSerialRecorded = collision && bindings.values().stream().anyMatch(binding ->
                binding.family().equals(observation.family()) && serial(binding.serial()).equals(serial));
            if(!observation.serialRequired() || observation.currentId() != null ||
                !serial.isEmpty() && !blockedSerialRecorded)
                bindings.put(id, new TunerIdentityBinding(id, observation.family(), serial, observation.attachment(), collision));
            resolved.add(new Resolution(id, serial, selectable));
        }
        return new Batch(List.copyOf(resolved), List.copyOf(bindings.values()));
    }
}
