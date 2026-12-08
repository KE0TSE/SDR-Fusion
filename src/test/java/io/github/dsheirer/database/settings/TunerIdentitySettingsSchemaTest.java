/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.settings;

import io.github.dsheirer.database.SdrTrunkDatabaseStartup;
import io.github.dsheirer.database.upgrade.DatabaseFormatCatalog;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TunerIdentitySettingsSchemaTest
{
    @TempDir Path directory;

    @Test void emptyFreshIdentityMetadataIsRequiredAndNeverRecreatedByAdmission() throws Exception
    {
        Path database = directory.resolve("configuration.sqlite");
        SdrTrunkDatabaseStartup.createGlobalDatabase(database);
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var statement = connection.createStatement())
        {
            TunerIdentitySettingsSchema.validate(connection);
            statement.executeUpdate("DELETE FROM application_settings WHERE key='tuner.settings'");
            assertThrows(SQLException.class, () -> DatabaseFormatCatalog.requireCurrent(connection));
            try(var row = statement.executeQuery("SELECT count(*) FROM application_settings WHERE key='tuner.settings'"))
            { assertTrue(row.next()); assertEquals(0, row.getInt(1)); }
        }
    }

    @Test void malformedCollisionMetadataIsRefusedRatherThanTreatedAsAnEmptyList() throws Exception
    {
        String binding = """
            {"id":"AIRSPY USB Bus:1 Port:2","family":"AIRSPY","serial":"synthetic-serial",
             "lastAttachment":"AIRSPY USB Bus:1 Port:2","ambiguousSerial":true}
            """;
        TunerIdentitySettingsSchema.decode("{\"identityBindings\":[" + binding + "]}");
        for(String invalid: List.of("{}", "[]", "{\"identityBindings\":null}",
            "{\"identityBindings\":{}}", "{\"identityBindings\":[{}]}",
            "{\"identityBindings\":[" + binding + "," + binding + "]}",
            "{\"identityBindings\":[" + binding.replace("true", "\"true\"") + "]}",
            "{\"identityBindings\":[" + binding.replace("\"serial\":\"synthetic-serial\",", "") + "]}",
            "{\"identityBindings\":[" + binding.replace("\"family\":\"AIRSPY\"", "\"family\":\" AIRSPY\"") + "]}",
            "{\"identityBindings\":[],\"identityBindings\":[]}"))
            assertThrows(SQLException.class, () -> TunerIdentitySettingsSchema.decode(invalid), invalid);
    }
}
