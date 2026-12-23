package com.kladde.app.notes

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.TextSelection
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotesMigrationV3Test {
    @Test
    fun k15RoomV3PreservesExistingPersonNotesAndManualJournalPlacement() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val id = UUID.randomUUID().toString()
            val name = KladdeDatabase.fileNameForGeneration(id)
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val helperKey = key.copyOf()
            val vault = VaultSession(id, key)
            try {
                KladdeDatabaseFactory.ensureNativeLoaded()
                val helper =
                    MigrationTestHelper(
                        InstrumentationRegistry.getInstrumentation(),
                        KladdeDatabase::class.java,
                        emptyList(),
                        SupportOpenHelperFactory(helperKey),
                    )
                helper.createDatabase(name, 3).use { old ->
                    old.execSQL("INSERT INTO person(id,handle,handle_key,created_ms,updated_ms) VALUES ('p','iris','iris',1,1)")
                    old.execSQL("INSERT INTO note_category(id,name,name_key,position) VALUES ('c','Orchard','orchard',0)")
                    old.execSQL(
                        """INSERT INTO person_note(id,person_id,category_id,body,created_ms,updated_ms)
                        VALUES ('n','p','c','Preexisting private line',1,1)""",
                    )
                    old.execSQL(
                        """INSERT INTO entry(id,body,occurred_ms,zone_id,offset_sec,local_day,minute,revision,created_ms,updated_ms,manual_time,manual_place)
                        VALUES ('j','JournalSentinel',0,'Z',0,'1970-01-01',0,1,1,1,1,1)""",
                    )
                    old.execSQL(
                        """INSERT INTO entry_place(entry_id,lat_e7,lon_e7,label,source)
                        VALUES ('j',NULL,NULL,'Manual label','manual')""",
                    )
                }
                val db = KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.EXISTING)
                val notes = db.notes
                val note = checkNotNull(notes.observe("p").first()).notes.single()
                assertEquals("n", note.id)
                assertEquals("Preexisting private line", note.body)
                val editor = (notes.begin("p", "n") as OpenNoteEditor.Ready).draft
                assertEquals(NoteEditorText(note.body, TextSelection(note.body.length, note.body.length), "c"), editor.text)
                val legacyEntry = checkNotNull(db.entryDao().getById("j"))
                assertTrue(legacyEntry.manualTime)
                assertTrue(legacyEntry.manualPlace)
                assertEquals("JournalSentinel", legacyEntry.body)
                val place = checkNotNull(db.entryPlaceDao().getByEntryId("j"))
                assertEquals("Manual label", place.label)
                assertEquals(null, place.latE7)
                assertEquals(null, place.lonE7)
            } finally {
                vault.close()
                context.deleteDatabase(name)
                File(context.noBackupFilesDir, "media/$id").deleteRecursively()
                helperKey.fill(0)
                key.fill(0)
            }
        }
}
