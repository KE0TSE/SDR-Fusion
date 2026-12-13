/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import io.github.dsheirer.database.ConfigurationHistoryDatabase;
import io.github.dsheirer.database.ConfigurationHistorySchema;
import io.github.dsheirer.database.SqliteSchemaValidator;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/** Semantic changes with unchanged schemas and data. The chain stamps the main file in the same transaction. */
abstract class PairedMetadataMigration implements DatabaseMigrationStep
{
    public final List<DatabaseMigrationEffect> inspectSource(Connection connection) { return declaredEffects(); }

    public final void migrateSource(Connection connection) throws SQLException
    {
        ApplicationMigrationTransaction.requireActive(connection);
        boolean configurationOwner = ConfigurationHistoryDatabase.isPairedConfiguration(connection);
        if(!configurationOwner && !ConfigurationHistorySchema.HISTORY_ROLE.equals(
            ConfigurationHistorySchema.metadata(connection, ConfigurationHistorySchema.ROLE_KEY)))
            throw new SQLException("Format update requires a recognized database role");

        String companion = configurationOwner ? "activity" : "configuration";
        String role = configurationOwner ? ConfigurationHistorySchema.HISTORY_ROLE :
            ConfigurationHistorySchema.CONFIGURATION_ROLE;
        String fingerprint = SqliteSchemaValidator.fingerprint(connection, companion);
        ConfigurationHistoryDatabase.validateAdmittedRole(connection, role, fingerprint, companion);
        String source = Integer.toString(sourceVersion());
        if(!source.equals(ConfigurationHistorySchema.metadata(connection, companion, DatabaseFormatCatalog.FORMAT_VERSION_KEY)) ||
            !Objects.equals(ConfigurationHistorySchema.metadata(connection, ConfigurationHistorySchema.PAIR_ID_KEY),
                ConfigurationHistorySchema.metadata(connection, companion, ConfigurationHistorySchema.PAIR_ID_KEY)))
            throw new SQLException("Format update requires a matching format-" + source + " companion");

        try(var update = connection.prepareStatement("UPDATE " + companion +
            ".database_metadata SET value=?,updated_at_ms=? WHERE key=? AND value=?"))
        {
            update.setString(1, Integer.toString(targetVersion()));
            update.setLong(2, System.currentTimeMillis());
            update.setString(3, DatabaseFormatCatalog.FORMAT_VERSION_KEY);
            update.setString(4, source);
            if(update.executeUpdate() != 1)
                throw new SQLException("The companion format marker changed during migration");
        }
        ConfigurationHistoryDatabase.validateAdmittedRole(connection, role, fingerprint, companion);
    }
}
