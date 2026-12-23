package com.kladde.app.importer

import com.kladde.app.backup.BackupArchive
import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupManifest
import com.kladde.app.backup.BackupMediaSnapshot
import com.kladde.app.backup.BackupOriginal
import com.kladde.app.backup.BackupRecordSnapshot
import com.kladde.app.backup.BackupSnapshotReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream

class ImporterContractTest {
    @Test fun opensARealBackupAndReturnsOnlyDetachedCountsUntilDiscard() =
        runBlocking {
            val archive = writeFixture()
            val detached = FixtureStage()
            val activeSentinel = listOf("unchanged active journal")
            val supplied = password()
            val result = ValidateRestore({ detached }, 3..4).read({ archive.inputStream() }, supplied) as RestoreOutcome.Preview
            assertEquals(RestorePreview(NOW, 1, 1, 0, 0, 0, 1), result.summary)
            assertEquals(listOf("unchanged active journal"), activeSentinel)
            assertArrayEquals(ORIGINAL, detached.original)
            assertFalse(detached.closed)
            result.close()
            assertTrue(detached.closed)
            assertTrue(supplied.all { it == '\u0000' })
        }

    @Test fun incorrectPassphraseAndInterruptedFileBothWithholdPreviewAndDiscardStage() =
        runBlocking {
            val archive = writeFixture()
            val wrongStage = FixtureStage()
            val wrong = "a different synthetic archive passphrase".toCharArray()
            assertTrue(ValidateRestore({ wrongStage }, 3..4).read({ archive.inputStream() }, wrong) is RestoreOutcome.Rejected)
            assertTrue(wrongStage.closed)
            assertFalse(wrongStage.completed)
            assertTrue(wrong.all { it == '\u0000' })

            val incomplete = FixtureStage()
            val incompleteSource = archive.copyOf(archive.size - 18)
            assertTrue(
                ValidateRestore({ incomplete }, 3..4).read({ incompleteSource.inputStream() }, password())
                    is RestoreOutcome.Rejected,
            )
            assertTrue(incomplete.closed)
            assertFalse(incomplete.completed)
        }

    @Test fun providerCancellationIsNotSuccessAndAlwaysDiscardsTheStage() =
        runBlocking {
            val detached = FixtureStage()
            val supplied = password()
            val cancelled =
                runCatching {
                    ValidateRestore({ detached }, 3..4)
                        .read({ throw CancellationException("Fixture provider canceled") }, supplied)
                }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
            assertTrue(detached.closed)
            assertFalse(detached.completed)
            assertTrue(supplied.all { it == '\u0000' })
        }

    @Test fun futureSchemaWithholdsPreviewAndClosesDetachedStage() =
        runBlocking {
            val control = FixtureStage()
            val supported = writeFixture(withRecords = false)
            val preview =
                ValidateRestore({ control }, 3..4).read({ supported.inputStream() }, password())
                    as RestoreOutcome.Preview
            preview.use { assertEquals(RestorePreview(NOW, 0, 0, 0, 0, 0, 0), it.summary) }
            assertTrue(control.completed)
            assertTrue(control.closed)

            val future = writeFixture(schema = 5, withRecords = false)
            val detached = FixtureStage()
            val result = ValidateRestore({ detached }, 3..4).read({ future.inputStream() }, password())

            assertEquals(RestoreOutcome.Rejected(RestoreIssue.UNSUPPORTED_VERSION), result)
            assertFalse(detached.completed)
            assertTrue(detached.closed)
        }

    private suspend fun writeFixture(
        schema: Int = 4,
        withRecords: Boolean = true,
    ): ByteArray =
        ByteArrayOutputStream().use { output ->
            val secret = password()
            try {
                BackupArchive.write(
                    output,
                    secret,
                    BackupSnapshotReader { records, originals ->
                        records(
                            object : BackupRecordSnapshot {
                                override val schemaVersion = schema
                                override val utcMillis = NOW

                                override suspend fun records(
                                    collection: BackupCollection,
                                    emit: suspend (JsonObject) -> Unit,
                                ) {
                                    if (!withRecords) return
                                    if (
                                        collection == BackupCollection.Entry ||
                                        collection == BackupCollection.Draft ||
                                        collection == BackupCollection.Media
                                    ) {
                                        emit(buildJsonObject { put("id", ID) })
                                    }
                                }
                            },
                        )
                        originals(
                            object : BackupMediaSnapshot {
                                override val originals =
                                    if (withRecords) listOf(BackupOriginal(ID, ORIGINAL.size.toLong())) else emptyList()

                                override suspend fun openOriginal(id: String): InputStream = ORIGINAL.inputStream()
                            },
                        )
                    },
                ) {}
                output.toByteArray()
            } finally {
                secret.fill('\u0000')
            }
        }

    private class FixtureStage : RestoreStage {
        private val counts = linkedMapOf<BackupCollection, Int>()
        var original = byteArrayOf()
        var completed = false
        var closed = false

        override suspend fun addRecord(
            collection: BackupCollection,
            value: JsonObject,
        ) {
            counts[collection] = (counts[collection] ?: 0) + 1
        }

        override suspend fun stageOriginal(
            id: String,
            source: InputStream,
        ) {
            check(id == ID)
            original = source.readBytes() // The fake stage consumes one tiny fixture member.
        }

        override suspend fun complete(manifest: BackupManifest): RestorePreview {
            completed = true
            return RestorePreview(
                manifest.snapshotUtcMs,
                counts[BackupCollection.Entry] ?: 0,
                counts[BackupCollection.Draft] ?: 0,
                0,
                0,
                0,
                if (original.isNotEmpty()) 1 else 0,
            )
        }

        override fun close() {
            original.fill(0)
            closed = true
        }
    }

    private fun password() = "synthetic restore fixture only password".toCharArray()

    companion object {
        private const val NOW = 1_800_000_000_000L
        private const val ID = "2ca1b487-5373-4c96-9743-22971640d861"
        private val ORIGINAL = byteArrayOf(13, 5, 7, 29, 126)
    }
}
