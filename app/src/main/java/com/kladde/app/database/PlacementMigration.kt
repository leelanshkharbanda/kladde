package com.kladde.app.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object PlacementMigration : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE entry ADD COLUMN manual_time INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE entry ADD COLUMN manual_place INTEGER NOT NULL DEFAULT 0")
        // Older entries have a confirmed time but no stored provenance.
        db.execSQL("UPDATE entry SET manual_time = 1")
        db.execSQL(
            """UPDATE entry SET manual_place = 1 WHERE id IN
                (SELECT entry_id FROM entry_place WHERE source = 'manual')""",
        )
        db.execSQL(
            """CREATE TABLE entry_place_v3 (
                entry_id TEXT NOT NULL PRIMARY KEY,
                lat_e7 INTEGER,
                lon_e7 INTEGER,
                label TEXT,
                source TEXT NOT NULL,
                accuracy_m REAL,
                FOREIGN KEY(entry_id) REFERENCES entry(id) ON DELETE CASCADE
            )""",
        )
        db.execSQL(
            """INSERT INTO entry_place_v3 (entry_id, lat_e7, lon_e7, label, source, accuracy_m)
                SELECT entry_id, lat_e7, lon_e7, label, source, accuracy_m FROM entry_place""",
        )
        db.execSQL("DROP TABLE entry_place")
        db.execSQL("ALTER TABLE entry_place_v3 RENAME TO entry_place")
    }
}
