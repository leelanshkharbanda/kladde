package com.kladde.app.vault

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.UUID

class VaultController(
    private val metadataStore: VaultMetadataStore,
    private val keyWrapper: KeyWrapper,
    private val credentialStatusProvider: () -> DeviceCredentialStatus,
    private val openGeneration: suspend (VaultSession, VaultOpenMode) -> Unit,
    private val elapsedRealtimeMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val random: SecureRandom = SecureRandom(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val afterAuthenticatedExistingSelection: suspend () -> Boolean = { true },
) {
    private val operations = Mutex()
    private val visibility = Any()
    private val closeScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _state = MutableStateFlow<VaultState>(VaultState.New)
    val state = _state.asStateFlow()
    private val _curtainVisible = MutableStateFlow(true)
    val curtainVisible = _curtainVisible.asStateFlow()

    private var lockTimeout = LockTimeout.IMMEDIATE
    private var activeGraceMs = 0L
    private var backgroundedAt: Long? = null
    private var lockEpoch = 0L
    private var graceJob: Job? = null
    private var openingSession: VaultSession? = null
    private var closeJob: Job? = null

    fun setLockTimeout(timeout: LockTimeout) {
        synchronized(visibility) { lockTimeout = timeout }
    }

    suspend fun initialize(): VaultState =
        withContext(ioDispatcher) {
            operations.withLock {
                if (_state.value is VaultState.Open) _state.value else show(diskState())
            }
        }

    suspend fun createVault(authenticate: suspend () -> AuthResult): VaultState =
        withContext(ioDispatcher) {
            start(VaultOpenMode.CREATE, authenticate)
        }

    suspend fun unlock(authenticate: suspend () -> AuthResult): VaultState =
        withContext(ioDispatcher) {
            start(VaultOpenMode.EXISTING, authenticate)
        }

    private suspend fun start(
        mode: VaultOpenMode,
        authenticate: suspend () -> AuthResult,
    ): VaultState =
        operations.withLock {
            if (_state.value is VaultState.Open) return@withLock _state.value
            awaitClose()
            val epoch = synchronized(visibility) { lockEpoch }
            val read = metadataStore.read()
            val current = diskState(read)
            val existing = (read as? MetadataReadResult.Present)?.metadata
            val expected =
                when (mode) {
                    VaultOpenMode.CREATE -> current == VaultState.New
                    VaultOpenMode.EXISTING -> current is VaultState.Locked && existing != null
                }
            if (!expected) {
                val last = _state.value as? VaultState.RecoveryRequired
                return@withLock show(
                    if (current is VaultState.Locked && last != null && last.generationId == current.generationId) last else current,
                )
            }

            val existingId = existing?.generationId
            val denied =
                when (credentialStatusProvider()) {
                    DeviceCredentialStatus.NOT_CONFIGURED -> {
                        missingCredential(existingId)
                    }

                    DeviceCredentialStatus.UNAVAILABLE -> {
                        recovery(RecoveryReason.AUTHENTICATION_UNAVAILABLE, existingId, true)
                    }

                    DeviceCredentialStatus.AVAILABLE -> {
                        when (authenticate()) {
                            AuthResult.Success -> null
                            AuthResult.NoCredential -> missingCredential(existingId)
                            AuthResult.Cancelled -> existingId?.let { VaultState.Locked(it, VaultError.AUTH_CANCELLED) } ?: VaultState.New
                            AuthResult.Failed -> existingId?.let { VaultState.Locked(it, VaultError.AUTH_FAILED) } ?: VaultState.New
                        }
                    }
                }
            if (denied != null) return@withLock show(denied)
            currentCoroutineContext().ensureActive()
            if (!canOpen(epoch)) return@withLock show(diskState())

            val selected =
                if (mode == VaultOpenMode.EXISTING) {
                    val ready =
                        try {
                            afterAuthenticatedExistingSelection()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    currentCoroutineContext().ensureActive()
                    if (!canOpen(epoch)) return@withLock show(diskState())
                    val after = metadataStore.read()
                    if (!ready) {
                        val currentId = (after as? MetadataReadResult.Present)?.metadata?.generationId
                        return@withLock show(recovery(RecoveryReason.OPEN_FAILED, currentId, true))
                    }
                    if (after !is MetadataReadResult.Present || !after.metadata.setupComplete) {
                        return@withLock show(diskState(after))
                    }
                    after.metadata
                } else {
                    null
                }
            val selectedId = selected?.generationId
            val generation = selectedId ?: UUID.randomUUID().toString()
            show(VaultState.Opening(generation))
            var key: ByteArray? = null
            var session: VaultSession? = null
            try {
                val metadata =
                    if (selected == null) {
                        val generated = ByteArray(32).also(random::nextBytes)
                        key = generated
                        val alias = WrappedVaultMetadata.alias(generation)
                        keyWrapper.ensureKey(alias)
                        WrappedVaultMetadata(generation, keyWrapper.wrap(alias, generated), setupComplete = false)
                            .also(metadataStore::writeAtomic)
                    } else {
                        if (!keyWrapper.hasKey(selected.keystoreAlias)) throw KeyInvalidatedException()
                        key = keyWrapper.unwrap(selected.keystoreAlias, selected.wrappedDbKey)
                        selected
                    }
                val secret = checkNotNull(key)
                require(secret.size == 32)
                val opened = VaultSession(generation, secret)
                session = opened
                synchronized(visibility) {
                    if (!canOpen(epoch)) return@withLock show(diskState())
                    openingSession = opened
                }
                openGeneration(opened, mode)
                currentCoroutineContext().ensureActive()
                if (!canOpen(epoch)) return@withLock show(diskState())
                if (!metadata.setupComplete) metadataStore.writeAtomic(metadata.copy(setupComplete = true))
                synchronized(visibility) {
                    if (!canOpen(epoch)) return@withLock show(diskState())
                    val result = VaultState.Open(opened)
                    openingSession = null
                    _state.value = result
                    _curtainVisible.value = false
                    session = null
                    result
                }
            } catch (cancelled: CancellationException) {
                show(diskState())
                throw cancelled
            } catch (_: VaultAuthenticationException) {
                show(selectedId?.let { VaultState.Locked(it, VaultError.AUTH_FAILED) } ?: VaultState.New)
            } catch (_: KeyInvalidatedException) {
                show(recovery(RecoveryReason.KEY_INVALIDATED, generation, false))
            } catch (_: VaultSchemaTooNewException) {
                show(recovery(RecoveryReason.DATABASE_UPDATE_REQUIRED, generation, false))
            } catch (_: VaultDataMissingException) {
                show(recovery(RecoveryReason.DATA_FILE_MISSING, generation, false))
            } catch (_: Exception) {
                val after = diskState()
                if (existing == null && after is VaultState.RecoveryRequired) {
                    show(after)
                } else {
                    show(recovery(RecoveryReason.OPEN_FAILED, selectedId, true))
                }
            } finally {
                synchronized(visibility) { openingSession = null }
                try {
                    withContext(NonCancellable) { scheduleClose(session)?.join() }
                } finally {
                    key?.fill(0)
                }
            }
        }

    // The vault mutex comes first, then capture admission, then old-session close and publication.
    internal suspend fun <T : Any> whileQuiescedForReplacement(
        expected: WrappedVaultMetadata?,
        publish: suspend () -> T,
        fence: suspend (suspend () -> T) -> T?,
    ): T? =
        withContext(ioDispatcher) {
            operations.withLock {
                val current = metadataStore.read()
                if (current == MetadataReadResult.Corrupt ||
                    (current as? MetadataReadResult.Present)?.metadata != expected
                ) {
                    return@withLock null
                }
                try {
                    fence {
                        val session = synchronized(visibility) { invalidateOpen() }
                        withContext(NonCancellable) {
                            awaitClose()
                            session?.close()
                        }
                        currentCoroutineContext().ensureActive()
                        publish()
                    }
                } finally {
                    if (_state.value !is VaultState.Open) show(diskState())
                }
            }
        }

    fun lock() {
        val session = synchronized(visibility) { invalidateOpen() }
        scheduleClose(session)
    }

    fun onScreenLocked() = lock()

    fun onAppBackgrounded(minimumGraceMs: Long = 0L) {
        val session =
            synchronized(visibility) {
                _curtainVisible.value = true
                if (backgroundedAt != null) return
                backgroundedAt = elapsedRealtimeMs()
                val open = _state.value as? VaultState.Open
                val grace = maxOf(lockTimeout.graceMs, minimumGraceMs.coerceAtLeast(0L))
                activeGraceMs = grace
                if (openingSession != null || (open != null && grace == 0L)) {
                    invalidateOpen()
                } else if (open != null) {
                    graceJob =
                        open.session.scope.launch {
                            delay(grace)
                            val expired =
                                synchronized(visibility) {
                                    if (backgroundedAt == null || _state.value !== open) null else invalidateOpen()
                                }
                            scheduleClose(expired)
                        }
                    null
                } else {
                    null
                }
            }
        scheduleClose(session)
    }

    fun onAppForegrounded(deviceIsKeyguardLocked: Boolean = false): VaultState {
        val session =
            synchronized(visibility) {
                val elapsed = backgroundedAt?.let { elapsedRealtimeMs() - it }
                val grace = activeGraceMs
                backgroundedAt = null
                activeGraceMs = 0L
                graceJob?.cancel()
                graceJob = null
                if (deviceIsKeyguardLocked || (elapsed != null && elapsed >= grace && _state.value is VaultState.Open)) {
                    invalidateOpen()
                } else {
                    _curtainVisible.value = _state.value !is VaultState.Open
                    null
                }
            }
        scheduleClose(session)
        return _state.value
    }

    internal suspend fun awaitClose() {
        while (true) {
            val pending = synchronized(visibility) { closeJob } ?: return
            pending.join()
        }
    }

    private fun invalidateOpen(): VaultSession? {
        lockEpoch++
        activeGraceMs = 0L
        graceJob?.cancel()
        graceJob = null
        _curtainVisible.value = true
        val open = _state.value as? VaultState.Open
        if (open != null) _state.value = VaultState.Locked(open.session.generationId)
        val session = open?.session ?: openingSession
        return session?.also { it.invalidate() }
    }

    private fun scheduleClose(session: VaultSession?): Job? {
        if (session == null) return null
        session.invalidate()
        val job =
            synchronized(visibility) {
                val previous = closeJob
                closeScope
                    .launch(start = CoroutineStart.LAZY) {
                        try {
                            previous?.join()
                            session.close()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }.also { created ->
                        closeJob = created
                        created.invokeOnCompletion {
                            synchronized(visibility) {
                                if (closeJob === created) closeJob = null
                            }
                        }
                    }
            }
        job.start()
        return job
    }

    private fun canOpen(epoch: Long): Boolean =
        synchronized(visibility) {
            lockEpoch == epoch && backgroundedAt == null
        }

    private fun diskState(read: MetadataReadResult = metadataStore.read()): VaultState =
        when (read) {
            MetadataReadResult.Missing -> {
                VaultState.New
            }

            MetadataReadResult.Corrupt -> {
                recovery(RecoveryReason.METADATA_CORRUPT, null, false)
            }

            is MetadataReadResult.Present -> {
                if (read.metadata.setupComplete) {
                    VaultState.Locked(read.metadata.generationId)
                } else {
                    recovery(RecoveryReason.SETUP_INTERRUPTED, read.metadata.generationId, false)
                }
            }
        }

    private fun show(state: VaultState): VaultState =
        synchronized(visibility) {
            _curtainVisible.value = true
            _state.value = state
            state
        }

    private fun recovery(
        reason: RecoveryReason,
        generation: String?,
        canRetry: Boolean,
    ) = VaultState.RecoveryRequired(reason, generation, canRetry)

    private fun missingCredential(generation: String?) =
        recovery(
            if (generation == null) RecoveryReason.DEVICE_CREDENTIAL_REQUIRED else RecoveryReason.DEVICE_CREDENTIAL_REMOVED,
            generation,
            true,
        )
}
