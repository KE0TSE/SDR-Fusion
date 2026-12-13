/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.database.upgrade;

import java.util.List;

/** Versions saved reporting choices without rewriting provider payloads or retained receiver history. */
final class Format77To78DatabaseMigration extends PairedMetadataMigration
{
    public String id() { return "broadcastify-health-reporting-v1"; }
    public String description() { return "Preserve saved Broadcastify health reporting choices"; }
    public int sourceVersion() { return 77; }
    public int targetVersion() { return 78; }

    public List<DatabaseMigrationEffect> declaredEffects()
    {
        return List.of(new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.PRESERVE,
                "saved configuration and receiver history", 0,
                "Preserve every provider payload, explicit reporting choice, setting, event, index and recording"),
            new DatabaseMigrationEffect(DatabaseMigrationEffect.Kind.TRANSFORM,
                "Broadcastify health reporting preference", 1,
                "Version the saved choice for both Calls providers; an absent choice remains enabled, and explicit " +
                    "false or true remains unchanged without rewriting JSON"));
    }
}
