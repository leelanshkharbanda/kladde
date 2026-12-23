package com.kladde.app.notes

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val noteDraftMigration =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_person_note_person_id_id ON person_note(person_id, id)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS person_note_draft (
                    id TEXT NOT NULL PRIMARY KEY,
                    person_id TEXT NOT NULL,
                    target_id TEXT,
                    category_id TEXT,
                    base_updated_ms INTEGER,
                    body TEXT NOT NULL,
                    anchor INTEGER NOT NULL,
                    focus INTEGER NOT NULL,
                    revision INTEGER NOT NULL,
                    FOREIGN KEY(person_id) REFERENCES person(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(person_id, target_id) REFERENCES person_note(person_id, id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(category_id) REFERENCES note_category(id) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_person_note_draft_person_id ON person_note_draft(person_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_person_note_draft_person_id_target_id ON person_note_draft(person_id, target_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_person_note_draft_category_id ON person_note_draft(category_id)")
        }
    }
