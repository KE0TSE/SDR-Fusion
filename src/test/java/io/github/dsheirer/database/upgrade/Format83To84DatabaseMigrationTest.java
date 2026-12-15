/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import io.github.dsheirer.audio.broadcast.p25.P25ReflectorConfiguration;
import io.github.dsheirer.database.ActivityDatabasePath;
import io.github.dsheirer.database.ConfigurationHistoryDatabase;
import io.github.dsheirer.database.ConfigurationHistorySchema;
import io.github.dsheirer.database.configuration.ConfigurationDatabaseStore;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConnection;
import static org.junit.jupiter.api.Assertions.*;

class Format83To84DatabaseMigrationTest
{
    @TempDir Path directory;

    @Test void existingReflectorsStayPrivateThroughRollbackAndRetry() throws Exception
    {
        Path database = Format83TestDatabase.create(directory.resolve("configuration.sqlite"));
        String id = "83000000-0000-4000-8000-000000000001";
        String payload = """
            {"type":"p25ReflectorConfiguration","name":"County","enabled":false,"port":40999,
             "firstUdpPort":41000,"lastUdpPort":41999,"reservations":{"101":41002}}
            """;
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity");
            var insert = connection.prepareStatement("""
                INSERT INTO configuration_broadcast_stream(configuration_id,sort_order,config_json) VALUES(?,8300,?)
                """))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString());
            attach.execute();
            insert.setString(1, id);
            insert.setString(2, payload);
            insert.executeUpdate();
            var writes = new ArrayList<String>();
            ((SQLiteConnection)connection).addUpdateListener((type, schema, table, row) -> writes.add(schema + "." + table));
            connection.setAutoCommit(false);
            for(int attempt = 0; attempt < 2; attempt++)
            {
                var source = DatabaseFormatCatalog.inspectForMigration(connection);
                assertEquals(83, source.version());
                assertEquals("83", ConfigurationHistorySchema.metadata(connection, "activity", DatabaseFormatCatalog.FORMAT_VERSION_KEY));
                writes.clear();
                DatabaseMigrationChain.migrate(connection, source, false, ignored -> {}, ignored -> {}, 84);
                assertEquals(List.of("activity.database_metadata", "main.database_metadata"), writes);
                assertEquals(84, DatabaseFormatCatalog.inspect(connection).version());
                assertEquals("84", ConfigurationHistorySchema.metadata(connection, "activity", DatabaseFormatCatalog.FORMAT_VERSION_KEY));
                if(attempt == 0) connection.rollback();
                else connection.commit();
            }
            var loaded = new ConfigurationDatabaseStore(database).load(connection).broadcastConfigurations();
            var reflector = (P25ReflectorConfiguration)loaded.stream().filter(c -> id.equals(c.getConfigurationId())).findFirst().orElseThrow();
            assertFalse(reflector.isPublishAliases());
            assertEquals(Map.of(101, 41002), reflector.getReservations());
        }
        ConfigurationHistoryDatabase.validatePairIdentity(database);
    }
}
