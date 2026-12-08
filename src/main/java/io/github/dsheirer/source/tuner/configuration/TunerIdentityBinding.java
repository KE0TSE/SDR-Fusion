/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.source.tuner.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Observed hardware identity associated with one unchanged logical receiver ID. */
public record TunerIdentityBinding(String id, String family, String serial, String lastAttachment,
                                   boolean ambiguousSerial)
{
    public TunerIdentityBinding
    {
        requireText(id, 1024, false);
        requireText(family, 128, false);
        requireText(serial, 256, true);
        requireText(lastAttachment, 1024, true);
    }

    public static List<TunerIdentityBinding> snapshot(List<TunerIdentityBinding> bindings)
    {
        if(bindings == null) throw new IllegalArgumentException("Tuner identity bindings are required");
        Set<String> ids = new HashSet<>();
        for(TunerIdentityBinding binding: bindings)
        {
            if(binding == null || !ids.add(binding.id().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Tuner identity bindings contain a duplicate or missing receiver");
        }
        return List.copyOf(bindings);
    }

    /** Critical ambiguity metadata is never discarded as an unsupported optional tuner entry. */
    public static List<TunerIdentityBinding> decode(JsonNode bindings)
    {
        if(bindings == null || !bindings.isArray())
            throw new IllegalArgumentException("Tuner identity bindings must be an array");
        List<TunerIdentityBinding> decoded = new ArrayList<>();
        for(JsonNode entry: bindings)
        {
            if(!entry.isObject() || entry.size() != 5 || !text(entry, "id") || !text(entry, "family") ||
                !text(entry, "serial") || !text(entry, "lastAttachment") ||
                entry.get("ambiguousSerial") == null || !entry.get("ambiguousSerial").isBoolean())
                throw new IllegalArgumentException("Tuner identity binding is incomplete or invalid");
            decoded.add(new TunerIdentityBinding(entry.get("id").textValue(), entry.get("family").textValue(),
                entry.get("serial").textValue(), entry.get("lastAttachment").textValue(),
                entry.get("ambiguousSerial").booleanValue()));
        }
        return snapshot(decoded);
    }

    private static boolean text(JsonNode node, String field)
    {
        return node.get(field) != null && node.get(field).isTextual();
    }

    private static void requireText(String text, int maximumLength, boolean emptyAllowed)
    {
        if(text == null || text.length() > maximumLength || !text.equals(text.trim()) ||
            !emptyAllowed && text.isBlank() || text.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Tuner identity text is invalid");
    }
}
