/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import java.util.List;

/** Older builds must refuse the profile before loading an unknown streaming provider. */
final class Format82To83DatabaseMigration extends PairedMetadataMigration
{
    public String id() { return "p25-reflector-v1"; }
    public String description() { return "Support private P25 reflector streaming services"; }
    public int sourceVersion() { return 82; }
    public int targetVersion() { return 83; }

    public List<DatabaseMigrationEffect> declaredEffects()
    {
        return List.of(new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.PRESERVE,
            "streaming services, alias assignments and receiver history", 0,
            "Preserve all settings and recordings without creating a reflector or changing any assignments"));
    }
}
