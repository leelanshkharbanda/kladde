package com.kladde.app.restore

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RestorePreview
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.VaultAuthenticationException
import com.kladde.app.vault.VaultDataMissingException
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException

internal class RestoreReplacement(
    private val context: Context,
    private val selection: GenerationSelection,
    private val keys: KeyWrapper,
    private val admission: ReplacementAdmission,
    private val publishPrepared:
        suspend (WrappedVaultMetadata?, ReplacementCutoff, suspend () -> ReplacementResult) -> ReplacementResult?,
    private val reconcileSelected: suspend (WrappedVaultMetadata) -> Boolean,
    private val retire: (WrappedVaultMetadata) -> Unit,
) {
    private val generations = GenerationSwitch(selection)

    suspend fun review(preview: RestoreOutcome.Preview): ReplacementReview? =
        withContext(Dispatchers.IO) {
            if (selection.plan() != null || preview.candidate() == null) return@withContext null
            val previous = selection.selected()
            val cutoff = admission.readyCutoff(previous) ?: return@withContext null
            ReplacementReview(preview, previous, cutoff)
        }

    suspend fun install(
        review: ReplacementReview,
        current: () -> Boolean,
        authenticate: suspend () -> AuthResult,
    ): ReplacementResult {
        if (!review.authorize(current, authenticate)) return ReplacementResult.NOT_APPLIED
        return withContext(Dispatchers.IO) {
            if (!current() || selection.plan() != null || selection.selected() != review.previous) {
                return@withContext ReplacementResult.NOT_APPLIED
            }
            val candidate = review.preview.candidate() ?: return@withContext ReplacementResult.NOT_APPLIED
            val wrapped = candidate.metadata(keys)
            generations.install(
                ReplacementPlan(review.previous, wrapped),
                current,
                { candidate.materializeAndVerify(context, keys, wrapped) },
                { publish -> publishPrepared(review.previous, review.cutoff, publish) },
                retire,
            )
        }
    }

    // Installed candidate evidence is held in its own encrypted store. Prior-generation reads use the normal opener.
    suspend fun afterFreshColdUnlock(
        onVerified: (RestorePreview) -> Unit = {},
        openPrevious: suspend (WrappedVaultMetadata) -> GenerationReadability,
    ): GenerationRecovery =
        withContext(Dispatchers.IO) {
            val installing = selection.plan() ?: return@withContext GenerationRecovery.NO_PENDING_SWITCH
            generations.recover(
                reopen = { metadata ->
                    if (metadata == installing.previous) {
                        openPrevious(metadata)
                    } else {
                        try {
                            if (verifyColdRestoredGeneration(context, keys, metadata, onVerified)) {
                                GenerationReadability.VERIFIED
                            } else {
                                GenerationReadability.UNREADABLE
                            }
                        } catch (_: VaultAuthenticationException) {
                            GenerationReadability.NOT_CHECKED
                        } catch (_: VaultDataMissingException) {
                            GenerationReadability.UNREADABLE
                        } catch (_: SQLiteDatabaseCorruptException) {
                            GenerationReadability.UNREADABLE
                        } catch (_: SQLiteNotADatabaseException) {
                            GenerationReadability.UNREADABLE
                        } catch (_: com.kladde.app.importer.RestoreRejected) {
                            GenerationReadability.UNREADABLE
                        }
                    }
                },
                reconcileSelected = reconcileSelected,
                discardUnselected = retire,
            )
        }
}
