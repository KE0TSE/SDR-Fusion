/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import java.nio.file.Path;

/** Populated pair with the unchanged provider payloads and assignments from format 83. */
public final class Format84TestDatabase
{
    private Format84TestDatabase() {}

    public static Path create(Path database) throws Exception
    {
        Format83TestDatabase.create(database);
        CurrentFormatTestDatabase.migratePairToVersion(database, 84);
        return database;
    }
}
