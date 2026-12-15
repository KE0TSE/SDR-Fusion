/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import java.util.List;

/** Older readers must refuse the profile before they can discard the reflector's publication choice. */
final class Format83To84DatabaseMigration extends PairedMetadataMigration
{
    public String id() { return "p25-reflector-radio-aliases-v1"; }
    public String description() { return "Allow optional radio alias publication on P25 reflectors"; }
    public int sourceVersion() { return 83; }
    public int targetVersion() { return 84; }

    public List<DatabaseMigrationEffect> declaredEffects()
    {
        return List.of(new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.PRESERVE,
            "streaming services, alias assignments and receiver history", 0,
            "Keep radio alias publication off for existing reflectors without changing any settings or assignments"));
    }
}
