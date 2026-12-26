package com.kladde.app.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.util.Passphrase
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupContractTest {
    @Test fun verifiedArchiveKeepsThePinnedTagAndStreamsAnOriginalLargerThanTheHeap() =
        runBlocking {
            fixtureFile { file ->
                val observed = mutableListOf<BackupProgress>()
                var savedAt: Long? = null
                var liveSpelling = "Coffee before backup"
                val bytes = 48L * 1024 * 1024
                val secret = fixturePassword()
                val result =
                    VerifyBackup(reader { payload(liveSpelling, bytes) }, { true }) { savedAt = it }
                        .write(document(file), secret) { stage ->
                            observed += stage
                            if (stage is BackupProgress.Writing && stage.bytes > 0) liveSpelling = "Coffee edited during backup"
                        }
                assertEquals(BackupOutcome.Verified(NOW), result)
                assertEquals(NOW, savedAt)
                assertTrue(secret.all { it == '\u0000' })
                assertEquals(BackupProgress.Preparing, observed.first())
                assertEquals(BackupProgress.Verifying, observed.last())
                assertTrue(observed.filterIsInstance<BackupProgress.Writing>().last().bytes >= bytes)
                assertEquals("Coffee edited during backup", liveSpelling)
                assertFalse(Files.readAllBytes(file).decodeToString().contains("Coffee before backup"))

                openIndependently(file) { zip ->
                    var tag: String? = null
                    var visit: String? = null
                    var originalHash: String? = null
                    var originalCount = 0L
                    var manifest: BackupManifest? = null
                    while (true) {
                        val member = zip.nextEntry ?: break
                        when (member.name) {
                            "records/tag.jsonl" -> {
                                tag = zip.readBytes().decodeToString()
                            }

                            "records/visit.jsonl" -> {
                                visit = zip.readBytes().decodeToString()
                            }

                            "media/$ID" -> {
                                val digest = MessageDigest.getInstance("SHA-256")
                                val buffer = ByteArray(10_123)
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read < 0) break
                                    digest.update(buffer, 0, read)
                                    originalCount += read
                                }
                                originalHash = digest.digest().toHexString()
                            }

                            "manifest.json" -> {
                                manifest = Json.decodeFromString(BackupManifest.serializer(), zip.readBytes().decodeToString())
                            }
                        }
                    }
                    assertEquals("{\"id\":\"stable-tag\",\"name\":\"Coffee before backup\"}\n", tag)
                    assertEquals("", visit)
                    assertEquals(bytes, originalCount)
                    assertEquals(fixtureDigest(bytes), originalHash)
                    assertEquals(BackupMemberDigest(bytes, fixtureDigest(bytes)), manifest?.members?.get("media/$ID"))
                    assertEquals(1, manifest?.collectionCounts?.get("draft"))
                    assertEquals(1, manifest?.collectionCounts?.get("tag"))
                    assertEquals(0, manifest?.collectionCounts?.get("visit"))
                }
            }
        }

    @Test fun truncatedOutputAndProviderRevocationNeverMoveTheVerifiedDate() =
        runBlocking {
            fixtureFile { file ->
                var date = 7L
                val archive = VerifyBackup(reader { payload("Tag before", 65_536) }, { true }) { date = it }
                val truncated =
                    document(file, read = {
                        val bytes = Files.readAllBytes(file)
                        bytes.copyOf(bytes.size - 35).inputStream()
                    })
                assertEquals(BackupOutcome.Failed(true), archive.write(truncated, fixturePassword()) {})
                assertEquals(7L, date)

                val blocked = document(file, read = { throw SecurityException("Disposable provider lost access") })
                assertEquals(BackupOutcome.Failed(true), archive.write(blocked, fixturePassword()) {})
                assertEquals(7L, date)
            }
        }

    @Test fun declinedNonEmptyDestinationReportsNoIncompleteOutput() =
        runBlocking {
            fixtureFile { file ->
                var date = 19L
                val declined = document(file, output = { throw IOException("Choose a new backup document") })
                val archive = VerifyBackup(reader { payload("Tag before", 1_024) }, { true }) { date = it }
                assertEquals(BackupOutcome.Failed(mayContainIncompleteOutput = false), archive.write(declined, fixturePassword()) {})
                assertEquals(19L, date)
            }
        }

    @Test fun fullDestinationAndCancellationKeepEarlierBackupAndReleaseTheSnapshot() =
        runBlocking {
            fixtureFile { file ->
                val earlier = file.resolveSibling("previous-verified.pgp")
                val marker = byteArrayOf(1, 2, 3, 4)
                Files.write(earlier, marker)
                var scopes = 0
                var date = 47L
                val pinned =
                    BackupSnapshotReader { records, media ->
                        scopes++
                        try {
                            val snapshot = payload("One", 65_536)
                            records(snapshot)
                            media(snapshot)
                        } finally {
                            scopes--
                        }
                    }
                val operation = VerifyBackup(pinned, { true }) { date = it }
                val diskFull =
                    document(file, output = {
                        object : FilterOutputStream(Files.newOutputStream(file)) {
                            override fun write(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Unit = throw IOException("Synthetic disk full")

                            override fun write(b: Int): Unit = throw IOException("Synthetic disk full")
                        }
                    })
                assertEquals(BackupOutcome.Failed(true), operation.write(diskFull, fixturePassword()) {})
                assertEquals(0, scopes)
                val cancelledSecret = fixturePassword()
                val cancelled =
                    runCatching {
                        operation.write(document(file), cancelledSecret) {
                            if (it is BackupProgress.Writing && it.bytes > 0) throw CancellationException("Fixture cancelled")
                        }
                    }
                assertTrue(cancelled.exceptionOrNull() is CancellationException)
                assertTrue(cancelledSecret.all { it == '\u0000' })
                assertEquals(0, scopes)
                assertEquals(47L, date)
                assertTrue(marker.contentEquals(Files.readAllBytes(earlier)))
                Files.delete(earlier)
            }
        }

    @Test fun wrongPassphraseAndUnencryptedZipAreRejectedOnVerify() =
        runBlocking {
            fixtureFile { file ->
                val manifest =
                    Files.newOutputStream(file).use { out ->
                        BackupArchive.write(out, fixturePassword(), reader { payload("Pinned", 1_024) }) {}
                    }
                val wrongPass = "wrong fictional backup password here".toCharArray()
                val wrongResult =
                    runCatching {
                        Files.newInputStream(file).use { BackupArchive.verify(it, wrongPass, manifest) }
                    }
                assertTrue(wrongResult.isFailure)

                val plaintextZip =
                    ByteArrayOutputStream().use { out ->
                        ZipOutputStream(out).use { zip ->
                            zip.putNextEntry(ZipEntry("manifest.json"))
                            zip.write(Json.encodeToString(BackupManifest.serializer(), manifest).encodeToByteArray())
                            zip.closeEntry()
                        }
                        out.toByteArray()
                    }
                val plainResult =
                    runCatching {
                        plaintextZip.inputStream().use { BackupArchive.verify(it, fixturePassword(), manifest) }
                    }
                assertTrue(plainResult.isFailure)
            }
        }

    @Test fun memberAfterManifestAndExtraMemberFailVerification(): Unit =
        runBlocking {
            val sampleManifest =
                BackupManifest(
                    formatVersion = 1,
                    roomSchemaVersion = 4,
                    snapshotUtcMs = NOW,
                    collectionCounts = BackupCollection.entries.associate { it.path to 0 },
                    members = BackupCollection.entries.associate { it.member to BackupMemberDigest(0, fixtureDigest(0)) },
                )
            val afterManifest =
                encryptEntries { zip ->
                    BackupCollection.entries.forEach {
                        zip.putNextEntry(ZipEntry(it.member))
                        zip.closeEntry()
                    }
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(Json.encodeToString(BackupManifest.serializer(), sampleManifest).encodeToByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("extra.txt"))
                    zip.write("unexpected".encodeToByteArray())
                    zip.closeEntry()
                }
            assertThrows(InvalidBackupException::class.java) {
                runBlocking { afterManifest.inputStream().use { BackupArchive.verify(it, fixturePassword(), sampleManifest) } }
            }

            val unknownMember =
                encryptEntries { zip ->
                    BackupCollection.entries.forEach {
                        zip.putNextEntry(ZipEntry(it.member))
                        zip.closeEntry()
                    }
                    zip.putNextEntry(ZipEntry("media/not-a-uuid"))
                    zip.write(byteArrayOf(1, 2, 3))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(Json.encodeToString(BackupManifest.serializer(), sampleManifest).encodeToByteArray())
                    zip.closeEntry()
                }
            assertThrows(InvalidBackupException::class.java) {
                runBlocking { unknownMember.inputStream().use { BackupArchive.verify(it, fixturePassword(), sampleManifest) } }
            }
            Unit
        }

    @Test fun roomBackupRecordPlansMatchSchemaAndPrivacyAllowlist() {
        val root = checkNotNull(System.getProperty("kladde.projectRoot"))
        val schemaFile = Path.of(root, "app/schemas/com.kladde.app.database.KladdeDatabase/4.json")
        val schema = Json.parseToJsonElement(Files.readString(schemaFile)).jsonObject["database"]!!.jsonObject
        val entities =
            schema["entities"]!!.jsonArray.associate { entity ->
                val obj = entity.jsonObject
                val fields = obj["fields"]!!.jsonArray.map { it.jsonObject["columnName"]!!.jsonPrimitive.content }.toSet()
                obj["tableName"]!!.jsonPrimitive.content to fields
            }
        assertEquals(18, backupRecordQueries.size)
        val forbiddenTables = setOf("capture_receipt", "media_keyset", "media_thumbnail", "search_map", "entry_fts", "vault_preference")
        backupRecordQueries.values.forEach { plan ->
            assertFalse("Device-local table ${plan.table} must stay excluded", plan.table in forbiddenTables)
            val tableCols = checkNotNull(entities[plan.table]) { "Missing table ${plan.table} in v4 schema" }
            val projected = plan.specification.split(' ').map { it.substringBefore(':') }
            projected.forEach { col -> assertTrue("Column $col missing in ${plan.table}", col in tableCols) }
        }
        val mediaCols = backupRecordQueries.getValue(BackupCollection.Media).specification
        assertFalse(mediaCols.contains("purpose"))
        assertFalse(mediaCols.contains("key_version"))
        val entryCols = backupRecordQueries.getValue(BackupCollection.Entry).specification
        assertTrue(entryCols.contains("manual_time"))
        assertTrue(entryCols.contains("manual_place"))
        val reminderCols = backupRecordQueries.getValue(BackupCollection.Reminder).specification
        assertTrue(reminderCols.contains("enabled:int:0"))
        val transcriptPlan = backupRecordQueries.getValue(BackupCollection.Transcript)
        assertTrue(transcriptPlan.specification.contains("attempt_id:text:NULL"))
        assertTrue(transcriptPlan.specification.contains("error_code:text:NULL"))
        assertTrue(transcriptPlan.filter.contains("state = ?"))
        assertTrue(transcriptPlan.filter.contains("entry_media"))
        assertEquals(
            entities.getValue("person_note_draft").size,
            backupRecordQueries
                .getValue(BackupCollection.PersonNoteDraft)
                .specification
                .split(' ')
                .size,
        )
    }

    private fun encryptEntries(write: (ZipOutputStream) -> Unit): ByteArray {
        val api = PGPainless.getInstance()
        val credential = Passphrase.fromPassword("fictional fixture password twenty-seven")
        return try {
            val out = ByteArrayOutputStream()
            val encryption =
                EncryptionOptions
                    .encryptCommunications(api)
                    .addMessagePassphrase(credential)
                    .overrideEncryptionMechanism(MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithm.AES_256.algorithmId))
            val options = ProducerOptions.encrypt(encryption).setAsciiArmor(false)
            api.generateMessage().onOutputStream(out).withOptions(options).use { encrypted ->
                ZipOutputStream(encrypted).use(write)
            }
            out.toByteArray()
        } finally {
            credential.clear()
        }
    }

    private fun reader(snapshot: () -> FixtureSnapshot) =
        BackupSnapshotReader { records, media ->
            val pinned = snapshot()
            records(pinned)
            media(pinned)
        }

    private fun payload(
        spelling: String,
        bytes: Long,
    ): FixtureSnapshot =
        object : FixtureSnapshot {
            override val schemaVersion = 4
            override val utcMillis = NOW
            override val originals = listOf(BackupOriginal(ID, bytes))

            override suspend fun records(
                collection: BackupCollection,
                emit: suspend (JsonObject) -> Unit,
            ) {
                when (collection) {
                    BackupCollection.Tag -> {
                        emit(
                            buildJsonObject {
                                put("id", "stable-tag")
                                put("name", spelling)
                            },
                        )
                    }

                    BackupCollection.Draft -> {
                        emit(
                            buildJsonObject {
                                put("id", "synthetic-draft")
                                put("body", "Saved selection and draft")
                            },
                        )
                    }

                    else -> {
                        Unit
                    }
                }
            }

            override suspend fun openOriginal(id: String): InputStream {
                check(id == ID)
                return fixtureInput(bytes)
            }
        }

    private interface FixtureSnapshot :
        BackupRecordSnapshot,
        BackupMediaSnapshot

    private fun fixtureInput(bytes: Long): InputStream =
        object : InputStream() {
            private var position = 0L

            override fun read(): Int = if (position == bytes) -1 else (position++ % 251).toInt()

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                if (position == bytes) return -1
                val n = minOf(len.toLong(), bytes - position).toInt()
                for (i in 0 until n) b[off + i] = (position++ % 251).toByte()
                return n
            }
        }

    private fun fixtureDigest(bytes: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fixtureInput(bytes).use { source ->
            val buffer = ByteArray(4_093)
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHexString()
    }

    private fun document(
        path: Path,
        output: () -> OutputStream = { Files.newOutputStream(path) },
        read: () -> InputStream = { Files.newInputStream(path) },
    ): NewBackupDocument =
        object : NewBackupDocument {
            override fun openNewOutput() = output()

            override fun reopenInput() = read()
        }

    private inline fun <T> fixtureFile(test: (Path) -> T): T {
        val directory = Files.createTempDirectory("kladde-backup-fixture")
        val file = directory.resolve("new.pgp")
        return try {
            test(file)
        } finally {
            Files.list(directory).use { paths -> paths.forEach(Files::deleteIfExists) }
            Files.deleteIfExists(directory)
        }
    }

    private fun openIndependently(
        file: Path,
        verify: (ZipInputStream) -> Unit,
    ) {
        val api = PGPainless.getInstance()
        val credential = Passphrase.fromPassword("fictional fixture password twenty-seven")
        try {
            Files.newInputStream(file).use { stream ->
                val options = ConsumerOptions.get(api).addMessagePassphrase(credential)
                api.processMessage().onInputStream(stream).withOptions(options).use { decoded ->
                    val zip = ZipInputStream(decoded)
                    verify(zip)
                    decoded.transferTo(OutputStream.nullOutputStream())
                    zip.close()
                }
            }
        } finally {
            credential.clear()
        }
    }

    private fun fixturePassword() = "fictional fixture password twenty-seven".toCharArray()

    companion object {
        private const val NOW = 1_800_000_000_000L
        private const val ID = "12345678-0000-4000-9000-0123456789ab"
    }
}
