/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import java.nio.file.Path;

/** Populated format-83 pair with the frozen provider settings and assignments from format 82. */
public final class Format83TestDatabase
{
    private Format83TestDatabase() {}

    public static Path create(Path database) throws Exception
    {
        Format82TestDatabase.create(database);
        CurrentFormatTestDatabase.migratePairToVersion(database, 83);
        return database;
    }
}
