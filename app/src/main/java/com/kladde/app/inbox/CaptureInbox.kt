package com.kladde.app.inbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal enum class CaptureKind(
    val key: String,
    val quota: Int,
    val maxBytes: Int,
) {
    VISIT("visit", 96, 512),
    INLINE_REPLY("inline_reply", 32, 4096),
}

internal data class CaptureGrant(
    val generation: String,
    val kind: CaptureKind,
    val revision: Long,
) {
    init {
        require(UUID.fromString(generation).toString() == generation)
        require(revision >= 0)
    }
}

internal data class CaptureIdentity(
    val grant: CaptureGrant,
    val operation: UUID,
) {
    fun context(): ByteArray =
        "kladde-inbox/v1:${grant.generation}:${grant.kind.key}:${grant.revision}:$operation"
            .encodeToByteArray()
}

internal sealed interface CaptureAdmission {
    data object Queued : CaptureAdmission

    data object AlreadyQueued : CaptureAdmission

    data object Inactive : CaptureAdmission

    data object Invalid : CaptureAdmission

    data object Full : CaptureAdmission

    data object StorageUnavailable : CaptureAdmission
}

internal class SealedCapture(
    val id: CaptureIdentity,
    val ciphertext: ByteArray,
)

internal data class InboxSnapshot(
    val grants: Map<CaptureKind, Long> = emptyMap(),
    val grantFloors: Map<CaptureKind, Long> = emptyMap(),
    val pending: List<SealedCapture> = emptyList(),
    val recentReceipts: Map<CaptureKind, List<UUID>> = emptyMap(),
    val admissionEpoch: Long = 0,
)

internal interface CaptureInboxStorage {
    /** A missing file is empty; an unreadable file throws and must never be overwritten. */
    fun load(): InboxSnapshot

    /** Replace atomically and return only after a durable write. */
    fun store(snapshot: InboxSnapshot)
}

internal fun interface SealCapture {
    fun encrypt(
        identity: CaptureIdentity,
        plaintext: ByteArray,
    ): ByteArray
}

internal fun interface OpenCapture {
    fun decrypt(
        identity: CaptureIdentity,
        ciphertext: ByteArray,
    ): ByteArray
}

internal class OpenedVisitSample(
    val id: CaptureIdentity,
    val bytes: ByteArray,
) {
    override fun toString() = "OpenedVisitSample"
}

internal class OpenedInlineReply(
    val id: CaptureIdentity,
    val bytes: ByteArray,
) {
    override fun toString() = "OpenedInlineReply"
}

internal fun interface ApplyCapture {
    /** Return only settlement IDs whose finalized records and receipts committed in the same vault. */
    suspend fun commitVisits(samples: List<OpenedVisitSample>): Set<UUID>

    /** Return only settlement IDs whose finalized inline reply entries and receipts committed in the same vault. */
    suspend fun commitInlineReplies(replies: List<OpenedInlineReply>): Set<UUID> = emptySet()
}

internal data class CaptureResolution(
    val committed: Int,
    val unresolved: Int?,
)

internal class CaptureInbox(
    private val generation: String,
    private val storage: CaptureInboxStorage,
    private val seal: SealCapture,
    private val isActiveGeneration: (String) -> Boolean,
) {
    private val admission = Mutex()
    private val visitCommit = Mutex()
    private val watcher = Any()
    private var session: CaptureInboxSession? = null

    fun openSession(
        open: OpenCapture,
        vaultIsOpen: () -> Boolean,
        apply: ApplyCapture,
    ): CaptureInboxSession {
        val next = CaptureInboxSession(this, open, vaultIsOpen, apply)
        val previous = synchronized(watcher) { session.also { session = next } }
        previous?.close()
        return next
    }

    suspend fun grant(value: CaptureGrant): Boolean = visitCommit.withLock { applyGrant(value) }

    /** Mint only for a visible, authenticated Visit opt-in, never for a callback. */
    suspend fun activateVisits(): CaptureGrant? = activate(CaptureKind.VISIT)

    /** Revoke from the authenticated owner's stop action, even after Android process recreation. */
    suspend fun stopVisits(): Boolean = stop(CaptureKind.VISIT)

    /** Mint only for a visible, authenticated inline reply opt-in, never for a callback. */
    suspend fun activateInlineReplies(): CaptureGrant? = activate(CaptureKind.INLINE_REPLY)

    /** Revoke inline reply admission and purge only pending inline replies. */
    suspend fun stopInlineReplies(): Boolean = stop(CaptureKind.INLINE_REPLY)

    private suspend fun activate(kind: CaptureKind): CaptureGrant? =
        visitCommit.withLock {
            admission.withLock activation@{
                if (!isActiveGeneration(generation)) return@activation null
                val current = snapshot() ?: return@activation null
                current.grants[kind]?.let { return@activation CaptureGrant(generation, kind, it) }
                val floor = current.grantFloors[kind] ?: -1L
                if (floor == Long.MAX_VALUE) return@activation null
                val next = CaptureGrant(generation, kind, floor + 1L)
                next.takeIf {
                    install(
                        current.copy(
                            grants = current.grants + (kind to next.revision),
                            grantFloors = current.grantFloors + (kind to next.revision),
                            pending = current.pending.filterNot { it.id.grant.kind == kind },
                        ),
                    )
                }
            }
        }

    private suspend fun stop(kind: CaptureKind): Boolean =
        visitCommit.withLock {
            admission.withLock retirement@{
                if (!isActiveGeneration(generation)) return@retirement false
                val current = snapshot() ?: return@retirement false
                val pending = current.pending.filterNot { it.id.grant.kind == kind }
                if (kind !in current.grants && pending.size == current.pending.size) return@retirement true
                install(current.copy(grants = current.grants - kind, pending = pending))
            }
        }

    private suspend fun applyGrant(value: CaptureGrant): Boolean =
        admission.withLock {
            if (!matches(value)) return false
            val current = snapshot() ?: return false
            val floor = current.grantFloors[value.kind] ?: -1
            if (current.grants[value.kind] == value.revision) return true
            if (value.revision <= floor) return false
            val next =
                current.copy(
                    grants = current.grants + (value.kind to value.revision),
                    grantFloors = current.grantFloors + (value.kind to value.revision),
                    pending = current.pending.filterNot { it.id.grant.kind == value.kind },
                )
            install(next)
        }

    suspend fun revoke(value: CaptureGrant): Boolean = visitCommit.withLock { applyRevoke(value) }

    private suspend fun applyRevoke(value: CaptureGrant): Boolean =
        admission.withLock {
            if (!matches(value)) return false
            val current = snapshot() ?: return false
            val floor = current.grantFloors[value.kind] ?: -1
            if (current.grants[value.kind] == null && floor == value.revision) return true
            if (current.grants[value.kind] != value.revision) return false
            val next =
                current.copy(
                    grants = current.grants - value.kind,
                    grantFloors = current.grantFloors + (value.kind to value.revision),
                    pending = current.pending.filterNot { it.id.grant.kind == value.kind },
                )
            install(next)
        }

    suspend fun enqueue(
        grant: CaptureGrant,
        operation: UUID,
        payload: ByteArray,
    ): CaptureAdmission =
        admission.withLock {
            if (!matches(grant)) return CaptureAdmission.Inactive
            if (payload.size !in 1..grant.kind.maxBytes) return CaptureAdmission.Invalid
            val current = snapshot() ?: return CaptureAdmission.StorageUnavailable
            if (current.grants[grant.kind] != grant.revision) return CaptureAdmission.Inactive
            val identity = CaptureIdentity(grant, operation)
            if (current.pending.any { it.id.operation == operation && it.id.grant.kind == grant.kind } ||
                operation in current.recentReceipts[grant.kind].orEmpty()
            ) {
                return CaptureAdmission.AlreadyQueued
            }
            if (current.pending.count { it.id.grant.kind == grant.kind } >= grant.kind.quota) return CaptureAdmission.Full
            if (current.admissionEpoch == Long.MAX_VALUE) return CaptureAdmission.StorageUnavailable
            val ciphertext =
                try {
                    seal.encrypt(identity, payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return CaptureAdmission.StorageUnavailable
                }
            if (ciphertext.size !in (payload.size + 1)..(grant.kind.maxBytes + OVERHEAD_LIMIT)) {
                return CaptureAdmission.StorageUnavailable
            }
            if (!matches(grant)) return CaptureAdmission.Inactive
            val durable =
                install(
                    current.copy(
                        pending = current.pending + SealedCapture(identity, ciphertext),
                        admissionEpoch = current.admissionEpoch + 1,
                    ),
                )
            if (durable) CaptureAdmission.Queued else CaptureAdmission.StorageUnavailable
        }

    suspend fun isAdmitted(grant: CaptureGrant): Boolean =
        admission.withLock {
            matches(grant) && snapshot()?.grants?.get(grant.kind) == grant.revision
        }

    internal suspend fun refresh(binding: CaptureInboxSession): Int? =
        admission.withLock {
            if (!active(binding)) {
                null
            } else {
                val current = snapshot()
                if (current == null) {
                    binding.update(null, null)
                    null
                } else {
                    val inlinePending = current.pending.count { it.id.grant.kind == CaptureKind.INLINE_REPLY }
                    binding.update(current.pending.size, inlinePending)
                    current.pending.size
                }
            }
        }

    internal suspend fun resolve(binding: CaptureInboxSession): CaptureResolution =
        visitCommit.withLock {
            val committed = applyVisits(binding) + applyInlineReplies(binding)
            CaptureResolution(committed, refresh(binding))
        }

    /**
     * Holds both resolution and admission locks while the inbox is verified empty so a backup can
     * anchor its committed Room snapshot atomically against capture producers. Close immediately
     * after the first committed SQL read.
     */
    internal suspend fun acquireEmptyCutoff(binding: CaptureInboxSession): Closeable? {
        val lockOwner = Any()
        visitCommit.lock(lockOwner)
        var heldAdmission = false
        var transferred = false
        return try {
            admission.lock(lockOwner)
            heldAdmission = true
            if (!active(binding)) return null
            val current = snapshot()
            if (current == null) {
                binding.update(null, null)
                return null
            }
            val inlinePending = current.pending.count { it.id.grant.kind == CaptureKind.INLINE_REPLY }
            binding.update(current.pending.size, inlinePending)
            if (current.pending.isNotEmpty()) return null
            transferred = true
            val released = AtomicBoolean(false)
            Closeable {
                if (released.compareAndSet(false, true)) {
                    try {
                        admission.unlock(lockOwner)
                    } finally {
                        visitCommit.unlock(lockOwner)
                    }
                }
            }
        } finally {
            if (!transferred) {
                if (heldAdmission) admission.unlock(lockOwner)
                visitCommit.unlock(lockOwner)
            }
        }
    }

    internal suspend fun replacementEpoch(binding: CaptureInboxSession): Long? =
        visitCommit.withLock {
            admission.withLock {
                if (!active(binding)) null else snapshot()?.takeIf { it.pending.isEmpty() }?.admissionEpoch
            }
        }

    // Process-owned: closing the authenticated session cannot release this fence.
    internal suspend fun <T : Any> publishReplacement(
        epoch: Long,
        publish: suspend () -> T,
    ): T? =
        visitCommit.withLock {
            admission.withLock inner@{
                if (!isActiveGeneration(generation)) return@inner null
                val current = snapshot() ?: return@inner null
                if (current.pending.isNotEmpty() || current.admissionEpoch != epoch) return@inner null
                publish()
            }
        }

    private suspend fun applyInlineReplies(binding: CaptureInboxSession): Int {
        val admitted =
            admission.withLock {
                val current = if (active(binding)) snapshot() else null
                val revision = current?.grants?.get(CaptureKind.INLINE_REPLY)
                current?.pending.orEmpty().filter {
                    it.id.grant.kind == CaptureKind.INLINE_REPLY && it.id.grant.revision == revision
                }
            }
        if (admitted.isEmpty()) {
            binding.updateInlineFailures(0)
            return 0
        }
        val opened = mutableListOf<OpenedInlineReply>()
        var failures = 0
        try {
            for (item in admitted) {
                if (!active(binding)) return 0
                val bytes =
                    try {
                        binding.decrypt(item) ?: run {
                            failures++
                            continue
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failures++
                        continue
                    }
                if (bytes.size in 1..CaptureKind.INLINE_REPLY.maxBytes) {
                    opened += OpenedInlineReply(item.id, bytes)
                } else {
                    bytes.fill(0)
                    failures++
                }
            }
            binding.updateInlineFailures(failures)
            if (!active(binding) || opened.isEmpty()) return 0
            val settled = binding.apply.commitInlineReplies(opened)
            val exact = opened.map { it.id }.filter { it.operation in settled }.toSet()
            if (exact.size != settled.size) return 0
            return removeCommitted(binding, exact)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return 0
        } finally {
            opened.forEach { it.bytes.fill(0) }
        }
    }

    private suspend fun applyVisits(binding: CaptureInboxSession): Int {
        val admitted =
            admission.withLock {
                val current = if (active(binding)) snapshot() else null
                val revision = current?.grants?.get(CaptureKind.VISIT)
                current?.pending.orEmpty().filter {
                    it.id.grant.kind == CaptureKind.VISIT && it.id.grant.revision == revision
                }
            }
        if (admitted.isEmpty()) return 0
        val opened = mutableListOf<OpenedVisitSample>()
        try {
            for (item in admitted) {
                if (!active(binding)) return 0
                val bytes =
                    try {
                        binding.decrypt(item) ?: continue
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        continue
                    }
                if (bytes.size in 1..CaptureKind.VISIT.maxBytes) {
                    opened += OpenedVisitSample(item.id, bytes)
                } else {
                    bytes.fill(0)
                }
            }
            if (!active(binding) || opened.isEmpty()) return 0
            val settled = binding.apply.commitVisits(opened)
            val exact = opened.map { it.id }.filter { it.operation in settled }.toSet()
            if (exact.size != settled.size) return 0
            return removeCommitted(binding, exact)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return 0
        } finally {
            opened.forEach { it.bytes.fill(0) }
        }
    }

    private suspend fun removeCommitted(
        binding: CaptureInboxSession,
        ids: Set<CaptureIdentity>,
    ): Int =
        admission.withLock {
            if (ids.isEmpty() || !active(binding)) return 0
            val current = snapshot() ?: return 0
            val exact = current.pending.map { it.id }.filter { it in ids }
            if (exact.isEmpty()) return 0
            val receipts = current.recentReceipts.toMutableMap()
            exact.groupBy { it.grant.kind }.forEach { (kind, retired) ->
                receipts[kind] = (receipts[kind].orEmpty() + retired.map { it.operation }).takeLast(RECENT_RECEIPT_LIMIT)
            }
            val durable =
                install(
                    current.copy(
                        pending = current.pending.filterNot { it.id in ids },
                        recentReceipts = receipts,
                    ),
                )
            if (durable) exact.size else 0
        }

    private fun matches(grant: CaptureGrant) = grant.generation == generation && isActiveGeneration(generation)

    private fun active(binding: CaptureInboxSession) =
        !binding.closed && binding.vaultIsOpen() && isActiveGeneration(generation) &&
            (synchronized(watcher) { session === binding })

    private fun snapshot(): InboxSnapshot? =
        try {
            storage.load()
        } catch (_: Exception) {
            null
        }

    private fun install(next: InboxSnapshot): Boolean =
        try {
            check(isActiveGeneration(generation))
            storage.store(next)
            val inlinePending = next.pending.count { it.id.grant.kind == CaptureKind.INLINE_REPLY }
            synchronized(watcher) { session }?.let { if (active(it)) it.update(next.pending.size, inlinePending) }
            true
        } catch (_: Exception) {
            synchronized(watcher) { session }?.update(null, null)
            false
        }

    internal companion object {
        const val OVERHEAD_LIMIT = 256
        const val RECENT_RECEIPT_LIMIT = 256
    }
}

internal class CaptureInboxSession internal constructor(
    private val inbox: CaptureInbox,
    open: OpenCapture,
    internal val vaultIsOpen: () -> Boolean,
    internal val apply: ApplyCapture,
) : Closeable {
    private val shutdown = AtomicBoolean(false)
    private val count = MutableStateFlow<Int?>(null)
    private val inlineCount = MutableStateFlow<Int?>(null)
    private val inlineFailures = MutableStateFlow(0)
    private val monitor = Any()
    private var decryptor: OpenCapture? = open
    private val operations = mutableSetOf<Job>()
    val pendingCount: StateFlow<Int?> = count.asStateFlow()
    val pendingInlineCount: StateFlow<Int?> = inlineCount.asStateFlow()
    val failedInlineCount: StateFlow<Int> = inlineFailures.asStateFlow()
    internal val closed: Boolean get() = shutdown.get()

    suspend fun refreshPending(): Int? = inbox.refresh(this)

    suspend fun resolvePending(): CaptureResolution =
        coroutineScope {
            val work = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { inbox.resolve(this@CaptureInboxSession) }
            val accepted =
                synchronized(monitor) {
                    if (closed || !vaultIsOpen()) false else operations.add(work)
                }
            if (!accepted) {
                work.cancel()
                return@coroutineScope CaptureResolution(0, null)
            }
            try {
                work.await()
            } finally {
                synchronized(monitor) { operations.remove(work) }
            }
        }

    internal fun decrypt(item: SealedCapture): ByteArray? {
        val key = synchronized(monitor) { decryptor.takeIf { !closed && vaultIsOpen() } } ?: return null
        return key.decrypt(item.id, item.ciphertext)
    }

    internal fun update(
        value: Int?,
        inlineValue: Int? = null,
    ) = synchronized(monitor) {
        if (!closed) {
            count.value = value
            inlineCount.value = inlineValue
        }
    }

    internal fun updateInlineFailures(value: Int) =
        synchronized(monitor) {
            if (!closed) inlineFailures.value = value.coerceAtLeast(0)
        }

    override fun close() {
        if (!shutdown.compareAndSet(false, true)) return
        val jobs =
            synchronized(monitor) {
                count.value = null
                inlineCount.value = null
                inlineFailures.value = 0
                decryptor = null
                operations.toList().also { operations.clear() }
            }
        jobs.forEach { it.cancel() }
    }
}
