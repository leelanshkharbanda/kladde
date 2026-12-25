package com.kladde.app.restore

import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal data class ReplacementPlan(
    val previous: WrappedVaultMetadata?,
    val candidate: WrappedVaultMetadata,
    val rollbackInProgress: Boolean = false,
) {
    init {
        require(previous?.generationId != candidate.generationId && candidate.setupComplete)
    }
}

internal interface GenerationSelection {
    fun selected(): WrappedVaultMetadata?

    fun plan(): ReplacementPlan?

    fun prepare(value: ReplacementPlan)

    fun recordRollback(value: ReplacementPlan)

    fun publish(value: WrappedVaultMetadata?)

    fun finish()
}

internal enum class ReplacementResult {
    NOT_APPLIED,
    SELECTED_AWAITING_COLD_OPEN,
    NEEDS_RECOVERY,
}

internal enum class GenerationRecovery {
    NO_PENDING_SWITCH,
    KEPT_PREVIOUS,
    RESTORED,
    ROLLED_BACK,
    NEEDS_RECOVERY,
}

internal enum class GenerationReadability { VERIFIED, UNREADABLE, NOT_CHECKED }

internal class GenerationSwitch(
    private val disk: GenerationSelection,
) {
    private companion object {
        // Activity recreation can create a new coordinator while the previous publication unwinds.
        val mutations = Mutex()
    }

    suspend fun install(
        plan: ReplacementPlan,
        current: () -> Boolean,
        stageAndReopen: suspend () -> Boolean,
        publishSafely: suspend (suspend () -> ReplacementResult) -> ReplacementResult?,
        discardUnselected: (WrappedVaultMetadata) -> Unit,
    ): ReplacementResult =
        mutations.withLock {
            require(!plan.rollbackInProgress)
            if (!current() || disk.plan() != null || disk.selected() != plan.previous) {
                return@withLock ReplacementResult.NOT_APPLIED
            }
            disk.prepare(plan)
            var keepPlan = false
            try {
                if (!stageAndReopen() || !current()) return@withLock ReplacementResult.NOT_APPLIED
                publishSafely pointer@{
                    if (!current() || disk.selected() != plan.previous) return@pointer ReplacementResult.NOT_APPLIED
                    currentCoroutineContext().ensureActive()
                    // After quiescing, this is a one-way intent. Cancellation waits for pointer recovery.
                    withContext(NonCancellable) {
                        keepPlan = true
                        try {
                            disk.publish(plan.candidate)
                            ReplacementResult.SELECTED_AWAITING_COLD_OPEN
                        } catch (_: Exception) {
                            // A directory sync may fail after the atomic rename. Do not delete either side.
                            ReplacementResult.NEEDS_RECOVERY
                        }
                    }
                } ?: if (keepPlan) ReplacementResult.NEEDS_RECOVERY else ReplacementResult.NOT_APPLIED
            } finally {
                if (!keepPlan) {
                    discardUnselected(plan.candidate)
                    disk.finish()
                }
            }
        }

    // Call only after a normal fresh unlock. A canceled or unavailable read is not evidence of damage.
    suspend fun recover(
        reopen: suspend (WrappedVaultMetadata) -> GenerationReadability,
        reconcileSelected: suspend (WrappedVaultMetadata) -> Boolean,
        discardUnselected: (WrappedVaultMetadata) -> Unit,
    ): GenerationRecovery =
        mutations.withLock {
            val plan = disk.plan() ?: return@withLock GenerationRecovery.NO_PENDING_SWITCH
            val selected = disk.selected()
            when {
                selected == plan.previous -> {
                    if (plan.rollbackInProgress && selected != null && !reconcileSelected(selected)) {
                        return@withLock GenerationRecovery.NEEDS_RECOVERY
                    }
                    discardUnselected(plan.candidate)
                    disk.finish()
                    GenerationRecovery.KEPT_PREVIOUS
                }

                selected == plan.candidate -> {
                    when (if (plan.rollbackInProgress) GenerationReadability.UNREADABLE else reopen(plan.candidate)) {
                        GenerationReadability.NOT_CHECKED -> {
                            GenerationRecovery.NEEDS_RECOVERY
                        }

                        GenerationReadability.VERIFIED -> {
                            if (!reconcileSelected(plan.candidate)) return@withLock GenerationRecovery.NEEDS_RECOVERY
                            plan.previous?.let(discardUnselected)
                            disk.finish()
                            GenerationRecovery.RESTORED
                        }

                        GenerationReadability.UNREADABLE -> {
                            if (plan.previous != null && reopen(plan.previous) != GenerationReadability.VERIFIED) {
                                return@withLock GenerationRecovery.NEEDS_RECOVERY
                            }
                            currentCoroutineContext().ensureActive()
                            withContext(NonCancellable) {
                                try {
                                    if (!plan.rollbackInProgress) disk.recordRollback(plan)
                                    disk.publish(plan.previous)
                                    // Reconcile may be retried idempotently on the next launch.
                                    if (plan.previous != null && !reconcileSelected(plan.previous)) {
                                        return@withContext GenerationRecovery.NEEDS_RECOVERY
                                    }
                                    discardUnselected(plan.candidate)
                                    disk.finish()
                                    GenerationRecovery.ROLLED_BACK
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    GenerationRecovery.NEEDS_RECOVERY
                                }
                            }
                        }
                    }
                }

                else -> {
                    GenerationRecovery.NEEDS_RECOVERY
                }
            }
        }
}
