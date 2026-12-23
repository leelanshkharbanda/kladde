package com.kladde.app.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyWrapper {
    fun ensureKey(alias: String)

    fun hasKey(alias: String): Boolean

    fun wrap(
        alias: String,
        plaintext: ByteArray,
    ): WrappedSecret

    fun unwrap(
        alias: String,
        wrapped: WrappedSecret,
    ): ByteArray
}

class AndroidKeystoreKeyWrapper internal constructor(
    private val keyStoreProvider: () -> KeyStore,
) : KeyWrapper {
    constructor() : this(
        keyStoreProvider = { KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) } },
    )

    private val keyStore: KeyStore
        get() = keyStoreProvider()

    override fun hasKey(alias: String): Boolean = keyStore.containsAlias(alias)

    internal fun retireGeneration(generationId: String) {
        require(
            java.util.UUID
                .fromString(generationId)
                .toString() == generationId,
        )
        keyStore.deleteEntry(WrappedVaultMetadata.alias(generationId))
    }

    override fun ensureKey(alias: String) {
        if (hasKey(alias)) return
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec =
            KeyGenParameterSpec
                .Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setUnlockedDeviceRequired(true)
                .setUserAuthenticationParameters(
                    AUTH_VALIDITY_SECONDS,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                ).build()
        generator.init(spec)
        generator.generateKey()
    }

    override fun wrap(
        alias: String,
        plaintext: ByteArray,
    ): WrappedSecret =
        withKey(alias) { key, cipher ->
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val encrypted = cipher.doFinal(plaintext)
            WrappedSecret(
                ciphertextBase64 = Base64.getEncoder().encodeToString(encrypted),
                ivBase64 = Base64.getEncoder().encodeToString(cipher.iv),
            )
        }

    override fun unwrap(
        alias: String,
        wrapped: WrappedSecret,
    ): ByteArray =
        withKey(alias) { key, cipher ->
            val iv = Base64.getDecoder().decode(wrapped.ivBase64)
            val ciphertext = Base64.getDecoder().decode(wrapped.ciphertextBase64)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        }

    private inline fun <T> withKey(
        alias: String,
        block: (SecretKey, Cipher) -> T,
    ): T =
        try {
            val key = keyStore.getKey(alias, null) as? SecretKey ?: throw KeyInvalidatedException()
            block(key, Cipher.getInstance(TRANSFORMATION))
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyInvalidatedException(e)
        } catch (e: UnrecoverableKeyException) {
            throw KeyInvalidatedException(e)
        } catch (e: UserNotAuthenticatedException) {
            throw VaultAuthenticationException(e)
        }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val AUTH_VALIDITY_SECONDS = 30
    }
}
