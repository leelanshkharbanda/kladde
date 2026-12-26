package com.kladde.app.compat

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.exception.MissingDecryptionMethodException
import org.pgpainless.util.Passphrase
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class CompatFixture(
    private val context: Context,
) {
    private val directory = File(context.noBackupFilesDir, "k02")
    private val seed = File(directory, "seed")
    private val mediaKey = File(directory, "media-key")
    private val media = File(directory, "media.enc")
    private val archive = File(directory, "archive.pgp")

    init {
        System.loadLibrary("sqlcipher")
        StreamingAeadConfig.register()
    }

    fun runPhase(
        phase: String,
        onPending: Runnable,
    ) {
        when (phase) {
            "seed" -> {
                write()
            }

            "read" -> {
                read()
            }

            "wrongInputs" -> {
                rejectWrongInputs()
                read()
            }

            "missingMedia" -> {
                rejectMissingMedia()
                read()
            }

            "interrupt" -> {
                interruptibleWrite(onPending::run)
            }

            "cleanup" -> {
                reset()
            }

            "roundTrip" -> {
                reset()
                try {
                    write()
                    read()
                    rejectWrongInputs()
                    read()
                } finally {
                    reset()
                }
            }

            else -> {
                error("Unknown K02 fixture phase")
            }
        }
    }

    private fun reset() {
        context.deleteDatabase(DATABASE)
        check(directory.deleteRecursively()) { "Fixture directory could not be removed" }
    }

    private fun write() =
        runBlocking {
            check(directory.mkdir()) { "Start with an empty fixture" }
            val bytes = ByteArray(80).also(SecureRandom()::nextBytes)
            seed.writeBytes(bytes)
            val material = FixtureMaterial(bytes)
            withDatabase(material.databaseKey) { db ->
                check(db.dao().insert(CompatEntryEntity(content = material.sample)) == 1L)
            }
            val handle = newMediaKey()
            mediaKey.writeBytes(
                TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get(), RegistryConfiguration.get()),
            )
            stream(handle).newEncryptingStream(media.outputStream(), ASSOCIATED_DATA).use(material::write)
            writeArchive(material)
        }

    private fun read() =
        runBlocking {
            val material = material()
            withDatabase(material.databaseKey) { db ->
                val dao = db.dao()
                check(dao.count() == 1) { "Expected exactly one committed row" }
                check(dao.getById(1) == material.sample) { "Stored row did not match" }
                for (query in listOf("uber", "cafe", "station")) {
                    check(dao.search(query) == listOf(material.sample)) { "FTS did not return the committed row" }
                }
                val path = context.getDatabasePath(DATABASE)
                for (file in listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), media, archive)) {
                    if (file.isFile) {
                        check(!containsMarker(file, material.marker)) {
                            "Plaintext marker found in a fixture output"
                        }
                    }
                }
            }
            readMedia(ASSOCIATED_DATA, material)
            readArchive(material.password, material)
        }

    private fun rejectWrongInputs() =
        runBlocking {
            val material = material()
            val wrongKey = material.databaseKey.also { it[0] = it[0].inc() }
            rejects<SQLiteNotADatabaseException> {
                withDatabase(wrongKey) { it.dao().getById(1) }
            }
            rejects<IOException> { readMedia(ASSOCIATED_DATA, material, newMediaKey()) }
            rejects<IOException> { readMedia("other-fixture".encodeToByteArray(), material) }
            rejects<MissingDecryptionMethodException> { readArchive(material.password + "wrong", material) }
        }

    private fun rejectMissingMedia() {
        val absent = File(directory, "media.removed")
        check(media.renameTo(absent)) { "Could not hide fixture media" }
        try {
            rejects<java.io.FileNotFoundException> { readMedia(ASSOCIATED_DATA, material()) }
        } finally {
            check(absent.renameTo(media)) { "Could not restore fixture media" }
        }
    }

    private fun interruptibleWrite(onPending: () -> Unit): Unit =
        runBlocking {
            withDatabase(material().databaseKey) { db ->
                db.withTransaction {
                    db.dao().insert(CompatEntryEntity(content = "uncommitted fixture row"))
                    onPending()
                    awaitCancellation()
                }
            }
        }

    private fun material() = FixtureMaterial(seed.readBytes())

    private inline fun <T> withDatabase(
        key: ByteArray,
        block: (CompatDatabase) -> T,
    ): T {
        val database =
            Room
                .databaseBuilder(context, CompatDatabase::class.java, DATABASE)
                .openHelperFactory(SupportOpenHelperFactory(key))
                .build()
        try {
            return block(database)
        } finally {
            database.close()
        }
    }

    private fun stream(handle: KeysetHandle) = handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)

    private fun newMediaKey() =
        KeysetHandle.generateNew(
            PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB,
            RegistryConfiguration.get(),
        )

    private fun readMedia(
        associatedData: ByteArray,
        material: FixtureMaterial,
        handle: KeysetHandle =
            TinkProtoKeysetFormat.parseKeyset(
                mediaKey.readBytes(),
                InsecureSecretKeyAccess.get(),
                RegistryConfiguration.get(),
            ),
    ) {
        media.inputStream().use { file ->
            stream(handle).newDecryptingStream(file, associatedData).use(material::read)
        }
    }

    private fun writeArchive(material: FixtureMaterial) {
        val api = PGPainless.getInstance()
        val passphrase = Passphrase.fromPassword(material.password)
        try {
            archive.outputStream().use { file ->
                val encryption =
                    EncryptionOptions
                        .encryptCommunications(api)
                        .addMessagePassphrase(passphrase)
                        .overrideEncryptionMechanism(
                            MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithm.AES_256.algorithmId),
                        )
                val options = ProducerOptions.encrypt(encryption).setAsciiArmor(false)
                val encrypted = api.generateMessage().onOutputStream(file).withOptions(options)
                ZipOutputStream(encrypted).use { zip ->
                    zip.putNextEntry(ZipEntry("fixture.bin"))
                    material.write(zip)
                    zip.closeEntry()
                }
            }
        } finally {
            passphrase.clear()
        }
    }

    private fun readArchive(
        password: String,
        material: FixtureMaterial,
    ) {
        val api = PGPainless.getInstance()
        val passphrase = Passphrase.fromPassword(password)
        try {
            archive.inputStream().use { file ->
                val options = ConsumerOptions.get(api).addMessagePassphrase(passphrase)
                api.processMessage().onInputStream(file).withOptions(options).use { message ->
                    ZipInputStream(message).use { zip ->
                        check(zip.nextEntry?.name == "fixture.bin") { "Archive entry did not match" }
                        material.read(zip)
                        check(zip.nextEntry == null) { "Unexpected archive entry" }
                        message.transferTo(OutputStream.nullOutputStream())
                    }
                }
            }
        } finally {
            passphrase.clear()
        }
    }

    private class FixtureMaterial(
        bytes: ByteArray,
    ) {
        val databaseKey = bytes.copyOfRange(0, 32)
        val password = bytes.copyOfRange(32, 64).toHexString()
        val marker = bytes.copyOfRange(64, 80).toHexString()
        val sample = "☕😀 über café $marker station"
        private val block = sample.repeat(128).encodeToByteArray()

        fun write(output: OutputStream) {
            repeat(BLOCKS) { output.write(block) }
        }

        fun read(input: InputStream) {
            repeat(BLOCKS) {
                check(input.readNBytes(block.size).contentEquals(block)) { "Streamed bytes did not match" }
            }
            check(input.read() == -1) { "Stream contained unexpected extra bytes" }
        }
    }

    private companion object {
        const val DATABASE = "k02-compat.db"
        const val BLOCKS = 512
        val ASSOCIATED_DATA = "k02:media:fixture".encodeToByteArray()

        fun containsMarker(
            file: File,
            marker: String,
        ): Boolean =
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var tail = ""
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    val text = tail + String(buffer, 0, length, Charsets.ISO_8859_1)
                    if (marker in text) return true
                    tail = text.takeLast(marker.length - 1)
                }
                false
            }

        inline fun <reified T : Exception> rejects(operation: () -> Unit) {
            try {
                operation()
            } catch (error: Exception) {
                if (error is T) return
                throw error
            }
            error("Expected ${T::class.java.simpleName}")
        }
    }
}
