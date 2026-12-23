package com.kladde.app.inbox

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException
import java.util.Base64

internal class VaultCaptureKeys(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) {
    private val access = Mutex()

    /**
     * Provision only during the authenticated owner's opt-in. A previously written public key or
     * inbox without its vault key is not a new installation and must stay unavailable.
     */
    suspend fun publicKeyForOptIn(previousCaptureMaterial: Boolean): ByteArray? =
        access.withLock {
            if (!vault.isOpen) return null
            val entry =
                database.withTransaction {
                    if (!vault.isOpen) return@withTransaction null
                    val prefs = database.preferenceDao()
                    val existing = prefs.get(KEY)
                    if (existing != null) return@withTransaction existing
                    if (previousCaptureMaterial) return@withTransaction null
                    val created = TinkCaptureKeys.newVaultKey()
                    try {
                        Base64.getEncoder().encodeToString(created).also { prefs.put(VaultPreferenceEntity(KEY, it)) }
                    } finally {
                        created.fill(0)
                    }
                } ?: return null
            return fromVault(entry, TinkCaptureKeys::publicFromVaultKey)
        }

    suspend fun openInbox(
        inbox: CaptureInbox,
        apply: ApplyCapture,
        verifiedNeverConfigured: Boolean = false,
    ): CaptureInboxSession? =
        access.withLock {
            if (!vault.isOpen) return null
            val entry = database.preferenceDao().get(KEY)
            val open =
                when {
                    entry != null -> fromVault(entry, TinkCaptureKeys::opener) ?: return null
                    verifiedNeverConfigured -> OpenCapture { _, _ -> error("Capture keys are not configured") }
                    else -> return null
                }
            val binding =
                vault.whileOpen {
                    inbox.openSession(open, { vault.isOpen }, apply).also(vault::registerResource)
                } ?: return null
            try {
                binding.refreshPending()
                return binding
            } catch (failure: Exception) {
                binding.close()
                throw failure
            }
        }

    private fun <T : Any> fromVault(
        encoded: String,
        read: (ByteArray) -> T,
    ): T? {
        if (!vault.isOpen || encoded.length !in 1..8192) return null
        val secret =
            try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                return null
            }
        return try {
            vault.whileOpen { read(secret) }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            secret.fill(0)
        }
    }

    companion object {
        /** Local generation key material, never a portable preference or a backup record. */
        internal const val KEY = "capture.local_hpke_keyset.v1"
    }
}
