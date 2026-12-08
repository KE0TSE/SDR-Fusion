/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import io.github.dsheirer.database.ActivityDatabasePath;
import java.nio.file.Path;
import java.sql.DriverManager;

/** Populated prior-format fixture passed through the one identity-metadata conversion. */
public final class Format82TestDatabase
{
    private Format82TestDatabase() {}
    public static Path create(Path database) throws Exception
    {
        Format81TestDatabase.create(database);
        try(var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
            var attach = connection.prepareStatement("ATTACH DATABASE ? AS activity"))
        {
            attach.setString(1, ActivityDatabasePath.forConfiguration(database).toString()); attach.execute();
            connection.setAutoCommit(false);
            new Format81To82DatabaseMigration().migrate(connection);
            DatabaseFormatCatalog.stampForMigration(connection, 82);
            DatabaseFormatCatalog.inspect(connection); connection.commit();
        }
        return database;
    }
}
