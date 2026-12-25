package com.kladde.app.speech

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VoskModelImportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun onlyTheExactFileSelectedByTheOwnerIsInstalledAndASecondImportDoesNotReadItAgain() =
        runBlocking {
            val root = temporary.newFolder()
            val archive = zip(mapOf("model/fixture" to payload, "ivector/online_cmvn.conf" to ByteArray(0)))
            val audit =
                AuditedVoskArchive(
                    pack,
                    archive.size.toLong(),
                    sha(archive),
                    mapOf(
                        "model/fixture" to ApprovedModelFile(payload.size.toLong(), sha(payload)),
                        "ivector/online_cmvn.conf" to ApprovedModelFile(0L, sha(ByteArray(0))),
                    ),
                )
            val importer = VoskModelImport(root)
            val first = importer.import(audit, openSelected = archive::inputStream) as ModelImportResult.Ready
            assertArrayEquals(payload, File(first.model.directory, "model/fixture").readBytes())
            assertEquals(0L, File(first.model.directory, "ivector/online_cmvn.conf").length())
            val second = importer.import(audit) { error("An installed exact pack must not reopen the selected file.") }
            assertEquals(first.model.directory, (second as ModelImportResult.Ready).model.directory)
            assertEquals(listOf(pack.release), root.list().orEmpty().toList())
        }

    @Test
    fun wrongBytesAndUnapprovedArchiveFilesNeverActivateAPack() =
        runBlocking {
            val root = temporary.newFolder()
            val importer = VoskModelImport(root)
            val archive = zip(mapOf("model/fixture" to payload))
            val wrong = archive.copyOf().also { it[0] = 0 }
            assertEquals(ModelImportResult.UnexpectedFile, importer.import(audit(archive), wrong::inputStream))
            val extra = zip(mapOf("model/fixture" to payload, "../outside" to payload))
            assertEquals(ModelImportResult.UnexpectedFile, importer.import(audit(extra), extra::inputStream))
            assertFalse(File(root, pack.release).exists())
            assertEquals(emptyList<String>(), root.list().orEmpty().toList())
        }

    private fun audit(archive: ByteArray) =
        AuditedVoskArchive(
            pack,
            archive.size.toLong(),
            sha(archive),
            mapOf("model/fixture" to ApprovedModelFile(payload.size.toLong(), sha(payload))),
        )

    private fun zip(files: Map<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().let { raw ->
            ZipOutputStream(raw).use { stream ->
                for ((name, entry) in files) {
                    stream.putNextEntry(ZipEntry("${pack.release}/$name"))
                    stream.write(entry)
                    stream.closeEntry()
                }
            }
            raw.toByteArray()
        }

    private fun sha(bytes: ByteArray) =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        val pack = VoskPack.English
        val payload = "generated model fixture only".encodeToByteArray()
    }
}
