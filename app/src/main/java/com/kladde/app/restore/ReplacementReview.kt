package com.kladde.app.restore

import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.WrappedVaultMetadata
import java.util.concurrent.atomic.AtomicBoolean

internal data class ReplacementCutoff(
    val generationId: String?,
    val captureRevision: Long,
)

internal class ReplacementReview(
    val preview: RestoreOutcome.Preview,
    val previous: WrappedVaultMetadata?,
    val cutoff: ReplacementCutoff,
) {
    private val submitted = AtomicBoolean(false)

    init {
        require(previous?.generationId == cutoff.generationId)
    }

    suspend fun authorize(
        stillCurrent: () -> Boolean,
        authenticate: suspend () -> AuthResult,
    ): Boolean {
        if (!stillCurrent() || !submitted.compareAndSet(false, true)) return false
        return authenticate() == AuthResult.Success && stillCurrent()
    }
}

internal interface ReplacementAdmission {
    // Null is unknown, unresolved, or superseded. It is never treated as an empty inbox.
    suspend fun readyCutoff(previous: WrappedVaultMetadata?): ReplacementCutoff?

    // One process-owned admission fence. It must remain held after the old VaultSession closes.
    suspend fun withExact(
        cutoff: ReplacementCutoff,
        publish: suspend () -> ReplacementResult,
    ): ReplacementResult?
}
