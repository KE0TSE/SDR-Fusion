/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.dsheirer.database.ActivityDatabasePath;
import io.github.dsheirer.database.ConfigurationHistoryDatabase;
import io.github.dsheirer.database.SqliteSchemaValidator;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class Format81To82DatabaseMigrationTest
{
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;

    @Test void preservesExistingReceiverKeysAndHistoryAndRollsBackForRetry() throws Exception
    {
        Path database = Format81TestDatabase.create(directory.resolve("configuration.sqlite"));
        String original = """
            {"disabledTuners":[{"tunerClass":"AIRSPY","id":"AIRSPY USB Bus:1 Port:2"}],
             "tunerConfigurations":[{"type":"airspyTunerConfiguration","uniqueID":"AIRSPY USB Bus:1 Port:2",
                "frequency":851012500,"customSetting":"preserved"},
                {"type":"r820tTunerConfiguration","uniqueID":"RTL-2832 USB Bus:1 Port:3","frequency":852000000}],
             "unrecognizedFutureSetting":{"value":17}}
            """;
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity"))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString()); attach.execute();
            try(var write = connection.prepareStatement("INSERT OR REPLACE INTO application_settings VALUES('tuner.settings',?,123)"))
            {
                write.setString(1, original); write.executeUpdate();
            }
            try(var statement = connection.createStatement())
            {
                statement.executeUpdate("UPDATE application_settings SET settings_json=" +
                    "'{\"tuner-11111111111111111111111111111111\":\"Roof receiver\"}' WHERE key='receiver.nicknames'");
            }
            String names = rows(connection, "SELECT * FROM application_settings WHERE key='receiver.nicknames'");
            String channels = rows(connection, "SELECT * FROM configuration_channel ORDER BY configuration_id");
            String events = rows(connection, "SELECT * FROM activity.receiver_activity_event ORDER BY id");
            String trees = rows(connection, "SELECT type,name,rootpage,sql FROM activity.sqlite_schema ORDER BY name");
            String allocators = rows(connection, "SELECT * FROM activity.sqlite_sequence ORDER BY name");
            String configurationFingerprint = SqliteSchemaValidator.fingerprint(connection);
            connection.setAutoCommit(false);
            new Format81To82DatabaseMigration().migrate(connection);
            assertEquals("82|", rows(connection, "SELECT value FROM activity.database_metadata WHERE key='database_format_version'"));
            assertEquals(events, rows(connection, "SELECT * FROM activity.receiver_activity_event ORDER BY id"));
            assertEquals(trees, rows(connection, "SELECT type,name,rootpage,sql FROM activity.sqlite_schema ORDER BY name"));
            assertEquals(allocators, rows(connection, "SELECT * FROM activity.sqlite_sequence ORDER BY name"));
            connection.rollback();
            assertEquals(81, DatabaseFormatCatalog.inspect(connection).version());
            assertEquals(JSON.readTree(original), tunerSettings(connection));

            new Format81To82DatabaseMigration().migrate(connection);
            DatabaseFormatCatalog.stampForMigration(connection, 82);
            assertEquals(82, DatabaseFormatCatalog.inspect(connection).version());
            ObjectNode expected = (ObjectNode)JSON.readTree(original);
            expected.putArray("identityBindings");
            assertEquals(expected, tunerSettings(connection));
            assertEquals("123|", rows(connection, "SELECT updated_at_ms FROM application_settings WHERE key='tuner.settings'"));
            assertEquals(names, rows(connection, "SELECT * FROM application_settings WHERE key='receiver.nicknames'"));
            assertEquals(channels, rows(connection, "SELECT * FROM configuration_channel ORDER BY configuration_id"));
            assertEquals(configurationFingerprint, SqliteSchemaValidator.fingerprint(connection));
            assertEquals(events, rows(connection, "SELECT * FROM activity.receiver_activity_event ORDER BY id"));
            assertEquals(trees, rows(connection, "SELECT type,name,rootpage,sql FROM activity.sqlite_schema ORDER BY name"));
            connection.commit();
        }
        ConfigurationHistoryDatabase.validatePairIdentity(database);
    }

    @Test void missingPriorTunerSettingsGetsAnEmptyObservationList() throws Exception
    {
        Path database = Format81TestDatabase.create(directory.resolve("missing.sqlite"));
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity"))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString()); attach.execute();
            try(var statement = connection.createStatement())
            { statement.executeUpdate("DELETE FROM application_settings WHERE key='tuner.settings'"); }
            connection.setAutoCommit(false);
            new Format81To82DatabaseMigration().migrate(connection);
            DatabaseFormatCatalog.stampForMigration(connection, 82);
            assertTrue(tunerSettings(connection).get("identityBindings").isEmpty());
            assertEquals(82, DatabaseFormatCatalog.inspect(connection).version());
            connection.commit();
        }
    }

    @Test void malformedOrUnexpectedPriorIdentityCannotBeResetToEmpty() throws Exception
    {
        Path database = Format81TestDatabase.create(directory.resolve("refusal.sqlite"));
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity"))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString()); attach.execute();
            connection.setAutoCommit(false);
            for(String original: java.util.List.of("[]", "{\"identityBindings\":[{}]}"))
            {
                try(var write = connection.prepareStatement("INSERT OR REPLACE INTO application_settings VALUES('tuner.settings',?,123)"))
                { write.setString(1, original); write.executeUpdate(); }
                assertThrows(java.sql.SQLException.class, () -> new Format81To82DatabaseMigration().migrate(connection));
                assertEquals(JSON.readTree(original), tunerSettings(connection));
                assertEquals("81|", rows(connection,
                    "SELECT value FROM activity.database_metadata WHERE key='database_format_version'"));
                connection.rollback();
            }
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode tunerSettings(Connection connection) throws Exception
    {
        try(var statement = connection.createStatement(); var row = statement.executeQuery(
            "SELECT settings_json FROM application_settings WHERE key='tuner.settings'"))
        {
            assertTrue(row.next()); return JSON.readTree(row.getString(1));
        }
    }

    private static String rows(Connection connection, String sql) throws Exception
    {
        StringBuilder result = new StringBuilder();
        try(var statement = connection.createStatement(); var rows = statement.executeQuery(sql))
        {
            int columns = rows.getMetaData().getColumnCount();
            while(rows.next()) for(int index = 1; index <= columns; index++) result.append(rows.getString(index)).append('|');
        }
        return result.toString();
    }
}
