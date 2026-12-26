package com.kladde.app.compat

import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.exception.MissingDecryptionMethodException
import org.pgpainless.exception.UnacceptableAlgorithmException
import org.pgpainless.util.Passphrase
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class CompatContractTest {
    @Test
    fun tinkStreamingAeadRoundTripsAndRejectsWrongAssociatedData() {
        StreamingAeadConfig.register()
        val handle =
            KeysetHandle.generateNew(
                PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB,
                RegistryConfiguration.get(),
            )
        val streaming = handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)

        val associatedData = "gen-1:media-uuid-1:image".encodeToByteArray()
        val wrongData = "gen-1:media-uuid-2:image".encodeToByteArray()
        val encrypted = ByteArrayOutputStream()
        streaming.newEncryptingStream(encrypted, associatedData).use { it.write(PAYLOAD) }
        val ciphertext = encrypted.toByteArray()
        assertFalse(String(ciphertext, Charsets.ISO_8859_1).contains(MARKER))

        assertThrows(IOException::class.java) {
            streaming.newDecryptingStream(ciphertext.inputStream(), wrongData).use { it.readBytes() }
        }
        val clear = streaming.newDecryptingStream(ciphertext.inputStream(), associatedData).use { it.readBytes() }
        assertArrayEquals(PAYLOAD, clear)
    }

    @Test
    fun binaryOpenPgpZipRoundTripsAndRejectsWrongPassphraseOnJvm() {
        val api = PGPainless.getInstance()
        val passphrase = Passphrase.fromPassword("synthetic-jvm-fixture")
        val wrongPassphrase = Passphrase.fromPassword("different-jvm-fixture")
        try {
            val encrypted = ByteArrayOutputStream()
            val encryption =
                EncryptionOptions
                    .encryptCommunications(api)
                    .addMessagePassphrase(passphrase)
                    .overrideEncryptionMechanism(MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithm.AES_256.algorithmId))
            val options = ProducerOptions.encrypt(encryption).setAsciiArmor(false)
            val message = api.generateMessage().onOutputStream(encrypted).withOptions(options)
            ZipOutputStream(message).use {
                it.putNextEntry(ZipEntry("fixture.bin"))
                it.write(PAYLOAD)
                it.closeEntry()
            }

            val archive = encrypted.toByteArray()
            assertFalse(String(archive, Charsets.ISO_8859_1).contains(MARKER))
            val wrong = ConsumerOptions.get(api).addMessagePassphrase(wrongPassphrase)
            val wrongPlaintext = ByteArrayOutputStream()
            val rejection =
                try {
                    api.processMessage().onInputStream(archive.inputStream()).withOptions(wrong).use {
                        it.copyTo(wrongPlaintext)
                    }
                    null
                } catch (failure: MissingDecryptionMethodException) {
                    failure
                } catch (failure: UnacceptableAlgorithmException) {
                    failure
                }
            assertNotNull("Wrong passphrase must be rejected", rejection)
            assertEquals("Wrong passphrase must yield no plaintext", 0, wrongPlaintext.size())

            val correct = ConsumerOptions.get(api).addMessagePassphrase(passphrase)
            api.processMessage().onInputStream(archive.inputStream()).withOptions(correct).use { clear ->
                ZipInputStream(clear).use { zip ->
                    assertEquals("fixture.bin", zip.nextEntry.name)
                    assertArrayEquals(PAYLOAD, zip.readBytes())
                    assertNull(zip.nextEntry)
                    clear.transferTo(OutputStream.nullOutputStream())
                }
            }
        } finally {
            passphrase.clear()
            wrongPassphrase.clear()
        }
    }

    private companion object {
        const val MARKER = "jvm-private-fixture-marker"
        val PAYLOAD = "☕😀 über café $MARKER station".repeat(400).encodeToByteArray()
    }
}
