/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import io.github.dsheirer.database.ActivityDatabasePath;
import io.github.dsheirer.database.ConfigurationHistoryDatabase;
import io.github.dsheirer.database.ConfigurationHistorySchema;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConnection;
import static org.junit.jupiter.api.Assertions.*;

class Format82To83DatabaseMigrationTest
{
    @TempDir Path directory;

    @Test void preservesProvidersAndAssignmentsAcrossRollbackAndRetry() throws Exception
    {
        Path database = Format82TestDatabase.create(directory.resolve("configuration.sqlite"));
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity"))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString());
            attach.execute();
            var assignments = providersAndAssignments(connection);
            assertFalse(assignments.isEmpty());
            var writes = new ArrayList<String>();
            ((SQLiteConnection)connection).addUpdateListener((type, schema, table, row) -> writes.add(schema + "." + table));
            connection.setAutoCommit(false);
            for(int attempt = 0; attempt < 2; attempt++)
            {
                var source = DatabaseFormatCatalog.inspectForMigration(connection);
                assertEquals(82, source.version());
                assertEquals("82", ConfigurationHistorySchema.metadata(connection, "activity", DatabaseFormatCatalog.FORMAT_VERSION_KEY));
                writes.clear();
                DatabaseMigrationChain.migrate(connection, source, false, ignored -> {}, ignored -> {}, 83);
                assertEquals(List.of("activity.database_metadata", "main.database_metadata"), writes);
                assertEquals(83, DatabaseFormatCatalog.inspect(connection).version());
                assertEquals("83", ConfigurationHistorySchema.metadata(connection, "activity", DatabaseFormatCatalog.FORMAT_VERSION_KEY));
                assertEquals(assignments, providersAndAssignments(connection));
                if(attempt == 0) connection.rollback();
                else connection.commit();
            }
        }
        ConfigurationHistoryDatabase.validatePairIdentity(database);
    }

    private static List<String> providersAndAssignments(Connection connection) throws SQLException
    {
        var assignments = new ArrayList<String>();
        try(var query = connection.createStatement(); var rows = query.executeQuery("""
            SELECT a.alias_id, s.configuration_id, s.config_json
            FROM alias_broadcast_channel a
            JOIN configuration_broadcast_stream s ON s.configuration_id = a.broadcast_configuration_id
            ORDER BY a.id
            """))
        {
            while(rows.next()) assignments.add(rows.getLong(1) + "|" + rows.getString(2) + "|" + rows.getString(3));
        }
        return assignments;
    }
}
