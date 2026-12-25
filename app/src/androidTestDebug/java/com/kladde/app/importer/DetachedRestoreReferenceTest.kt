package com.kladde.app.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupManifest
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DetachedRestoreReferenceTest {
    @Test fun aNoteRequiresItsSavedPersonBeforeDetachedRestoreCanPreview() =
        runBlocking {
            withTimeout(25_000) {
                val app = ApplicationProvider.getApplicationContext<Context>()
                val stageRoot = File(app.noBackupFilesDir, "restore-staging-v1")
                val existingStages = stageRoot.list().orEmpty().toSet()
                val personId = "00000000-0000-0000-0000-000000000001"
                val note =
                    buildJsonObject {
                        put("id", "00000000-0000-0000-0000-000000000002")
                        put("person_id", personId)
                        put("body", "Fictional note about a walk")
                        put("created_ms", 1L)
                        put("updated_ms", 1L)
                    }
                val manifest =
                    BackupManifest(
                        formatVersion = 1,
                        roomSchemaVersion = KladdeDatabase.CURRENT_VERSION,
                        snapshotUtcMs = 1L,
                        collectionCounts = mapOf(BackupCollection.PersonNote.path to 1),
                        members = emptyMap(),
                    )
                RoomRestoreStage.open(app).use { stage ->
                    stage.addRecord(BackupCollection.PersonNote, note)
                    val failure = runCatching { stage.complete(manifest) }.exceptionOrNull()
                    assertEquals(RestoreIssue.INVALID_CONTENT, (failure as? RestoreRejected)?.issue)
                }
                assertEquals(existingStages, stageRoot.list().orEmpty().toSet())

                RoomRestoreStage.open(app).use { stage ->
                    stage.addRecord(
                        BackupCollection.Person,
                        buildJsonObject {
                            put("id", personId)
                            put("handle", "mira")
                            put("handle_key", "mira")
                            put("display_name", "Mira")
                            put("created_ms", 1L)
                            put("updated_ms", 1L)
                        },
                    )
                    stage.addRecord(BackupCollection.PersonNote, note)
                    val completeManifest =
                        manifest.copy(
                            collectionCounts = manifest.collectionCounts + (BackupCollection.Person.path to 1),
                        )
                    assertEquals(1, stage.complete(completeManifest).notes)
                }
                assertEquals(existingStages, stageRoot.list().orEmpty().toSet())
            }
        }
}
