package com.kladde.app.inbox

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HybridConfig

internal object TinkCaptureKeys {
    private val configuration by lazy {
        HybridConfig.register()
        RegistryConfiguration.get()
    }
    private val parameters =
        HpkeParameters
            .builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .setVariant(HpkeParameters.Variant.TINK)
            .build()

    /**
     * Call only while provisioning a new vault capture key. Persist the secret to the open
     * encrypted vault first; call [publicFromVaultKey] to publish its write-only half.
     */
    fun newVaultKey(): ByteArray {
        val keys = KeysetHandle.generateNew(parameters, configuration)
        return TinkProtoKeysetFormat.serializeKeyset(keys, InsecureSecretKeyAccess.get(), configuration)
    }

    fun publicFromVaultKey(secretInsideVault: ByteArray): ByteArray =
        TinkProtoKeysetFormat.serializeKeysetWithoutSecret(vaultHandle(secretInsideVault).publicKeysetHandle, configuration)

    fun sealer(publicKey: ByteArray): SealCapture {
        val handle = TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicKey, configuration)
        val encrypt = handle.getPrimitive(configuration, HybridEncrypt::class.java)
        return SealCapture { id, plaintext -> encrypt.encrypt(plaintext, id.context()) }
    }

    fun opener(secretInsideVault: ByteArray): OpenCapture {
        val decrypt = vaultHandle(secretInsideVault).getPrimitive(configuration, HybridDecrypt::class.java)
        return OpenCapture { id, ciphertext -> decrypt.decrypt(ciphertext, id.context()) }
    }

    private fun vaultHandle(secretInsideVault: ByteArray) =
        TinkProtoKeysetFormat.parseKeyset(secretInsideVault, InsecureSecretKeyAccess.get(), configuration)
}
