/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import io.github.dsheirer.database.ConfigurationHistoryDatabase;
import io.github.dsheirer.database.ConfigurationHistorySchema;
import io.github.dsheirer.database.SqliteSchemaValidator;
import io.github.dsheirer.database.settings.TunerIdentitySettingsSchema;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/** Adds observed tuner identity associations while retaining every existing logical receiver ID. */
final class Format81To82DatabaseMigration implements DatabaseMigrationStep
{
    public String id() { return "tuner-identity-bindings-v1"; }
    public String description() { return "Preserve tuner identities across USB attachment changes"; }
    public int sourceVersion() { return 81; }
    public int targetVersion() { return 82; }

    public List<DatabaseMigrationEffect> declaredEffects()
    {
        return List.of(new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.PRESERVE,
            "tuner configuration and receiver history", 0,
            "Preserve every existing tuner ID, configuration, disabled choice, nickname, channel preference and retained row"),
            new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.DEFAULT,
                "observed tuner identity associations", 1,
                "Begin with no learned serial associations; refuse malformed critical identity metadata and do not scan Activity"));
    }

    public List<DatabaseMigrationEffect> inspectSource(Connection connection) { return declaredEffects(); }

    public void migrateSource(Connection connection) throws SQLException
    {
        ApplicationMigrationTransaction.requireActive(connection);
        boolean configurationOwner = ConfigurationHistoryDatabase.isPairedConfiguration(connection);
        if(!configurationOwner && !ConfigurationHistorySchema.HISTORY_ROLE.equals(
            ConfigurationHistorySchema.metadata(connection, ConfigurationHistorySchema.ROLE_KEY)))
            throw new SQLException("Tuner identity migration requires a recognized database role");
        String companion = configurationOwner ? "activity" : "configuration";
        String role = configurationOwner ? ConfigurationHistorySchema.HISTORY_ROLE : ConfigurationHistorySchema.CONFIGURATION_ROLE;
        ConfigurationHistoryDatabase.validateAdmittedRole(connection, role,
            SqliteSchemaValidator.fingerprint(connection, companion), companion);
        if(!"81".equals(ConfigurationHistorySchema.metadata(connection, companion, DatabaseFormatCatalog.FORMAT_VERSION_KEY)) ||
            !Objects.equals(ConfigurationHistorySchema.metadata(connection, ConfigurationHistorySchema.PAIR_ID_KEY),
                ConfigurationHistorySchema.metadata(connection, companion, ConfigurationHistorySchema.PAIR_ID_KEY)))
            throw new SQLException("Tuner identity migration requires its exact matching format-81 companion");

        TunerIdentitySettingsSchema.addIdentityBindings(connection, configurationOwner ? "main" : "configuration");
        try(var update = connection.prepareStatement("UPDATE " + companion +
            ".database_metadata SET value='82',updated_at_ms=? WHERE key=? AND value='81'"))
        {
            update.setLong(1, System.currentTimeMillis());
            update.setString(2, DatabaseFormatCatalog.FORMAT_VERSION_KEY);
            if(update.executeUpdate() != 1) throw new SQLException("The companion format marker changed during tuner identity migration");
        }
    }
}
