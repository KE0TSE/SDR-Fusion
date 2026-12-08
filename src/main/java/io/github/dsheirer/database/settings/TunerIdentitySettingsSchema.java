/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.settings;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.dsheirer.source.tuner.configuration.TunerIdentityBinding;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

/** Format-82 identity metadata inside the existing bounded tuner settings document. */
public final class TunerIdentitySettingsSchema
{
    // Reuse the existing administrative application-setting payload allowance.
    public static final int MAXIMUM_BYTES = 4_194_304;
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String EMPTY_SETTINGS =
        "{\"disabledTuners\":[],\"tunerConfigurations\":[],\"identityBindings\":[]}";

    private TunerIdentitySettingsSchema() {}

    /** Fresh-profile creation only; startup validation must never manufacture missing identity metadata. */
    public static void initializeMissing(Connection connection) throws SQLException
    {
        try(var insert = connection.prepareStatement("""
            INSERT INTO application_settings(key,settings_json,updated_at_ms)
            SELECT ?, ?, ? WHERE NOT EXISTS(SELECT 1 FROM application_settings WHERE key=?)
            """))
        {
            insert.setString(1, ApplicationSettingsStore.TUNER_SETTINGS);
            insert.setString(2, EMPTY_SETTINGS);
            insert.setLong(3, System.currentTimeMillis());
            insert.setString(4, ApplicationSettingsStore.TUNER_SETTINGS);
            insert.executeUpdate();
        }
        validate(connection);
    }

    /** The adjacent migrator adds an empty observation list without inventing hardware facts or rekeying settings. */
    public static void addIdentityBindings(Connection connection, String schema) throws SQLException
    {
        requireSchema(schema);
        String existing = read(connection, schema, false);
        if(existing == null)
        {
            try(var insert = connection.prepareStatement("INSERT INTO " + schema +
                ".application_settings(key,settings_json,updated_at_ms) VALUES (?, ?, ?)"))
            {
                insert.setString(1, ApplicationSettingsStore.TUNER_SETTINGS);
                insert.setString(2, EMPTY_SETTINGS);
                insert.setLong(3, System.currentTimeMillis());
                insert.executeUpdate();
            }
            return;
        }
        ObjectNode settings = object(existing);
        if(settings.has("identityBindings"))
        {
            // An explicitly supplied empty default is harmless; prior-format learned associations are untrusted.
            JsonNode bindings = settings.get("identityBindings");
            if(!bindings.isArray() || !bindings.isEmpty()) throw invalid();
        }
        else settings.putArray("identityBindings");
        String updated;
        try { updated = JSON.writeValueAsString(settings); }
        catch(java.io.IOException invalid) { throw invalid(); }
        if(updated.getBytes(StandardCharsets.UTF_8).length > MAXIMUM_BYTES) throw invalid();
        try(var update = connection.prepareStatement("UPDATE " + schema +
            ".application_settings SET settings_json=? WHERE key=?"))
        {
            update.setString(1, updated);
            update.setString(2, ApplicationSettingsStore.TUNER_SETTINGS);
            if(update.executeUpdate() != 1) throw invalid();
        }
    }

    public static void validate(Connection connection) throws SQLException
    {
        decode(read(connection, "main", true));
    }

    public static void decode(String json) throws SQLException
    {
        try { TunerIdentityBinding.decode(object(json).get("identityBindings")); }
        catch(IllegalArgumentException invalid) { throw invalid(); }
    }

    private static ObjectNode object(String json) throws SQLException
    {
        if(json == null || json.getBytes(StandardCharsets.UTF_8).length > MAXIMUM_BYTES) throw invalid();
        try
        {
            JsonNode value = JSON.readTree(json);
            if(!(value instanceof ObjectNode object)) throw invalid();
            return object;
        }
        catch(java.io.IOException invalid) { throw invalid(); }
    }

    private static String read(Connection connection, String schema, boolean required) throws SQLException
    {
        requireSchema(schema);
        try(var query = connection.prepareStatement("SELECT CASE WHEN typeof(settings_json)='text' AND " +
            "length(CAST(settings_json AS BLOB))<=? THEN settings_json END,typeof(updated_at_ms),updated_at_ms " +
            "FROM " + schema + ".application_settings WHERE key=?"))
        {
            query.setInt(1, MAXIMUM_BYTES);
            query.setString(2, ApplicationSettingsStore.TUNER_SETTINGS);
            try(var row = query.executeQuery())
            {
                if(!row.next())
                {
                    if(required) throw invalid();
                    return null;
                }
                String json = row.getString(1);
                if(json == null || !"integer".equals(row.getString(2)) || row.getLong(3) <= 0) throw invalid();
                return json;
            }
        }
    }

    private static void requireSchema(String schema) throws SQLException
    {
        if(!"main".equals(schema) && !"configuration".equals(schema)) throw invalid();
    }

    private static SQLException invalid()
    {
        return new SQLException("Tuner identity settings are missing or invalid; use the Application Migrator with a valid profile");
    }
}
