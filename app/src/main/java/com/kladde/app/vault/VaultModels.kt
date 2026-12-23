package com.kladde.app.vault

import kotlinx.serialization.Serializable

enum class VaultError { AUTH_CANCELLED, AUTH_FAILED }

enum class RecoveryReason {
    DEVICE_CREDENTIAL_REQUIRED,
    DEVICE_CREDENTIAL_REMOVED,
    AUTHENTICATION_UNAVAILABLE,
    KEY_INVALIDATED,
    METADATA_CORRUPT,
    SETUP_INTERRUPTED,
    DATA_FILE_MISSING,
    DATABASE_UPDATE_REQUIRED,
    OPEN_FAILED,
}

enum class LockTimeout(
    val graceMs: Long,
) {
    IMMEDIATE(0),
    THIRTY_SECONDS(30_000),
    ONE_MINUTE(60_000),
    FIVE_MINUTES(300_000),
}

enum class DeviceCredentialStatus { AVAILABLE, NOT_CONFIGURED, UNAVAILABLE }

enum class VaultOpenMode { CREATE, EXISTING }

sealed interface VaultState {
    data object New : VaultState

    data class Locked(
        val generationId: String,
        val lastError: VaultError? = null,
    ) : VaultState

    data class Opening(
        val generationId: String,
    ) : VaultState

    data class Open(
        val session: VaultSession,
    ) : VaultState

    data class RecoveryRequired(
        val reason: RecoveryReason,
        val generationId: String?,
        val canRetry: Boolean,
    ) : VaultState
}

@Serializable
data class WrappedSecret(
    val ciphertextBase64: String,
    val ivBase64: String,
)

@Serializable
data class WrappedVaultMetadata(
    val generationId: String,
    val wrappedDbKey: WrappedSecret,
    val setupComplete: Boolean,
    val formatVersion: Int = 1,
) {
    val keystoreAlias: String get() = alias(generationId)

    companion object {
        internal fun alias(generationId: String): String = "kladde_vault_wrap_$generationId"
    }
}

sealed interface AuthResult {
    data object Success : AuthResult

    data object Cancelled : AuthResult

    data object NoCredential : AuthResult

    data object Failed : AuthResult
}

class KeyInvalidatedException(
    cause: Throwable? = null,
) : RuntimeException("Vault wrapping key invalidated", cause)

class VaultAuthenticationException(
    cause: Throwable,
) : RuntimeException("Fresh vault authentication required", cause)

class VaultSchemaTooNewException : RuntimeException("Update Kladde to open this vault")

class VaultDataMissingException : RuntimeException("Existing vault data is missing")

sealed interface MetadataReadResult {
    data object Missing : MetadataReadResult

    data class Present(
        val metadata: WrappedVaultMetadata,
    ) : MetadataReadResult

    data object Corrupt : MetadataReadResult
}
