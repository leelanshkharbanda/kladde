package com.kladde.app.inbox

import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.MetadataReadResult
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Process-wide owner for a generation's credential-protected, no-backup inbox. Android event adapters
 * only obtain its write path. Only the authenticated vault launch binds the consume path.
 */
internal object AndroidCaptureInboxHost {
    private val lifecycle = Mutex()
    private val refs = Any()
    private var active: Pair<String, CaptureInbox>? = null

    private data class Bound(
        val vault: VaultSession,
        val session: CaptureInboxSession,
        val dormant: Boolean,
        val visits: RecordCommittedVisits?,
        val inlineReplies: RecordCommittedInlineReplies?,
    )

    private var bound: Bound? = null
    private val activeSession = MutableStateFlow<Pair<VaultSession, CaptureInboxSession>?>(null)

    fun sessionFor(vault: VaultSession): CaptureInboxSession? =
        synchronized(refs) {
            if (vault.isOpen) bound?.takeIf { it.vault === vault }?.session else null
        }

    fun observeSessionFor(vault: VaultSession): Flow<CaptureInboxSession?> =
        activeSession.map { pair ->
            pair?.takeIf { vault.isOpen && it.first === vault }?.second
        }

    suspend fun attachOnUnlock(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
        visits: RecordCommittedVisits? = null,
        inlineReplies: RecordCommittedInlineReplies? = null,
    ): CaptureInboxSession? =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext null
            lifecycle.withLock {
                if (!vault.isOpen || activeGeneration(app) != vault.generationId) return@withLock null
                val dormant = !hasFiles(app, vault.generationId)
                val existing = synchronized(refs) { bound?.takeIf { it.vault === vault } }
                val mergedVisits = visits ?: existing?.visits
                val mergedInlineReplies = inlineReplies ?: existing?.inlineReplies
                if (existing != null && existing.dormant == dormant &&
                    existing.visits === mergedVisits && existing.inlineReplies === mergedInlineReplies
                ) {
                    return@withLock existing.session
                }
                val inbox = writer(app, vault.generationId) ?: return@withLock null
                val binding =
                    VaultCaptureKeys(database, vault).openInbox(
                        inbox,
                        RoomCaptureWriter(database, vault, mergedVisits, mergedInlineReplies),
                        verifiedNeverConfigured = dormant,
                    ) ?: return@withLock null
                val registered =
                    vault.whileOpen {
                        synchronized(refs) {
                            bound = Bound(vault, binding, dormant, mergedVisits, mergedInlineReplies)
                            activeSession.value = vault to binding
                        }
                        vault.registerResource(
                            Closeable {
                                synchronized(refs) {
                                    if (bound?.session === binding) {
                                        bound = null
                                        activeSession.value = null
                                    }
                                }
                            },
                        )
                        true
                    } ?: false
                if (!registered) {
                    binding.close()
                    return@withLock null
                }
                vault.scope.launch { binding.resolvePending() }
                binding
            }
        }

    /**
     * Binds the active generation's real capture inbox for backup inspection and cutoff without
     * provisioning keys or starting background writes. Fails closed when capture files exist
     * without their vault key or storage is unreadable.
     */
    suspend fun bindForBackup(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
        visits: RecordCommittedVisits? = null,
        inlineReplies: RecordCommittedInlineReplies? = null,
    ): CaptureInboxSession? =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext null
            var reused = false
            val session =
                lifecycle.withLock {
                    if (!vault.isOpen || activeGeneration(app) != vault.generationId) return@withLock null
                    val dormant = !hasFiles(app, vault.generationId)
                    val existing = synchronized(refs) { bound?.takeIf { it.vault === vault } }
                    val mergedVisits = visits ?: existing?.visits
                    val mergedInlineReplies = inlineReplies ?: existing?.inlineReplies
                    if (existing != null && existing.dormant == dormant &&
                        existing.visits === mergedVisits && existing.inlineReplies === mergedInlineReplies
                    ) {
                        reused = true
                        return@withLock existing.session
                    }
                    val inbox = writer(app, vault.generationId) ?: return@withLock null
                    val binding =
                        VaultCaptureKeys(database, vault).openInbox(
                            inbox,
                            RoomCaptureWriter(database, vault, mergedVisits, mergedInlineReplies),
                            verifiedNeverConfigured = dormant,
                        ) ?: return@withLock null
                    val registered =
                        vault.whileOpen {
                            synchronized(refs) {
                                bound = Bound(vault, binding, dormant, mergedVisits, mergedInlineReplies)
                                activeSession.value = vault to binding
                            }
                            vault.registerResource(
                                Closeable {
                                    synchronized(refs) {
                                        if (bound?.session === binding) {
                                            bound = null
                                            activeSession.value = null
                                        }
                                    }
                                },
                            )
                            true
                        } ?: false
                    if (!registered) {
                        binding.close()
                        return@withLock null
                    }
                    binding
                } ?: return@withContext null
            if (reused) session.refreshPending()
            session
        }

    /**
     * Acquires the shared inbox cutoff token only when the active generation's real capture queue
     * is verified empty. Never holds [lifecycle] while returning the token.
     */
    suspend fun acquireEmptyBackupCutoff(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
        visits: RecordCommittedVisits? = null,
        inlineReplies: RecordCommittedInlineReplies? = null,
    ): Closeable? {
        val session = bindForBackup(context, database, vault, visits, inlineReplies) ?: return null
        val app = credentialContext(context) ?: return null
        val inbox =
            lifecycle.withLock {
                if (!vault.isOpen || activeGeneration(app) != vault.generationId) {
                    null
                } else {
                    writer(app, vault.generationId)
                }
            } ?: return null
        return inbox.acquireEmptyCutoff(session)
    }

    suspend fun prepareReplacement(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
    ): Long? {
        val binding = bindForBackup(context, database, vault) ?: return null
        val app = credentialContext(context) ?: return null
        val inbox =
            lifecycle.withLock {
                if (!vault.isOpen) null else writer(app, vault.generationId)
            } ?: return null
        return inbox.replacementEpoch(binding)
    }

    // Called under the vault controller's publication mutex. Never reenter the capture host here.
    suspend fun <T : Any> publishReplacement(
        context: Context,
        generation: String?,
        epoch: Long,
        publish: suspend () -> T,
    ): T? =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext null
            lifecycle.withLock {
                if (generation == null) {
                    val metadata = FileVaultMetadataStore(File(app.noBackupFilesDir, "vault/metadata.json"))
                    return@withLock if (epoch == 0L && metadata.read() == MetadataReadResult.Missing) publish() else null
                }
                writer(app, generation)?.publishReplacement(epoch, publish)
            }
        }

    /**
     * Called by the feature owner only during its explicit opt-in, after its native permission/consent.
     * Public publication is allowed only for the already-active, authenticated vault.
     */
    suspend fun enableVisits(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
        visits: RecordCommittedVisits,
    ): CaptureGrant? =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext null
            val enabled =
                lifecycle.withLock {
                    val generation = vault.generationId
                    if (!vault.isOpen || activeGeneration(app) != generation) return@withLock null
                    val store = keyFile(app, generation)
                    val previous = readPublic(store)
                    val captureMaterialExists = hasFiles(app, generation)
                    val public =
                        VaultCaptureKeys(database, vault).publicKeyForOptIn(previous != null || captureMaterialExists)
                            ?: return@withLock null
                    if (!vault.isOpen || activeGeneration(app) != generation) return@withLock null
                    if (previous == null) {
                        writePublic(store, public)
                    } else if (!previous.contentEquals(public)) {
                        return@withLock null
                    }
                    writer(app, generation)?.activateVisits()
                }
            if (enabled != null) attachOnUnlock(app, database, vault, visits)
            enabled
        }

    /**
     * Called by the Reminders owner only during its explicit authenticated inline reply opt-in.
     * Reuses the same canonical keypair and sealed inbox as visits without creating a second queue.
     */
    suspend fun enableInlineReplies(
        context: Context,
        database: KladdeDatabase,
        vault: VaultSession,
        visits: RecordCommittedVisits? = null,
        inlineReplies: RecordCommittedInlineReplies,
    ): CaptureGrant? =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext null
            val enabled =
                lifecycle.withLock {
                    val generation = vault.generationId
                    if (!vault.isOpen || activeGeneration(app) != generation) return@withLock null
                    val store = keyFile(app, generation)
                    val previous = readPublic(store)
                    val captureMaterialExists = hasFiles(app, generation)
                    val public =
                        VaultCaptureKeys(database, vault).publicKeyForOptIn(previous != null || captureMaterialExists)
                            ?: return@withLock null
                    if (!vault.isOpen || activeGeneration(app) != generation) return@withLock null
                    if (previous == null) {
                        writePublic(store, public)
                    } else if (!previous.contentEquals(public)) {
                        return@withLock null
                    }
                    writer(app, generation)?.activateInlineReplies()
                }
            if (enabled != null) attachOnUnlock(app, database, vault, visits, inlineReplies)
            enabled
        }

    /** Retire the exact grant and purge only its pending payloads. */
    suspend fun disable(
        context: Context,
        grant: CaptureGrant,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext false
            lifecycle.withLock { writer(app, grant.generation)?.revoke(grant) == true }
        }

    suspend fun stopVisits(
        context: Context,
        vault: VaultSession,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext false
            lifecycle.withLock {
                if (!vault.isOpen) return@withLock false
                val current = synchronized(refs) { bound?.takeIf { it.vault === vault } }
                if (current != null) {
                    if (current.inlineReplies == null) {
                        synchronized(refs) {
                            if (bound === current) {
                                bound = null
                                activeSession.value = null
                            }
                        }
                        current.session.close()
                    } else {
                        synchronized(refs) {
                            if (bound === current) bound = current.copy(visits = null)
                        }
                    }
                }
                writer(app, vault.generationId)?.stopVisits() == true
            }
        }

    suspend fun stopInlineReplies(
        context: Context,
        vault: VaultSession,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext false
            lifecycle.withLock {
                if (!vault.isOpen) return@withLock false
                val current = synchronized(refs) { bound?.takeIf { it.vault === vault } }
                if (current != null) {
                    if (current.visits == null) {
                        synchronized(refs) {
                            if (bound === current) {
                                bound = null
                                activeSession.value = null
                            }
                        }
                        current.session.close()
                    } else {
                        synchronized(refs) {
                            if (bound === current) bound = current.copy(inlineReplies = null)
                        }
                    }
                }
                writer(app, vault.generationId)?.stopInlineReplies() == true
            }
        }

    suspend fun enqueue(
        context: Context,
        grant: CaptureGrant,
        operation: java.util.UUID,
        bytes: ByteArray,
    ): CaptureAdmission =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext CaptureAdmission.Inactive
            val inbox = lifecycle.withLock { writer(app, grant.generation) } ?: return@withContext CaptureAdmission.Inactive
            inbox.enqueue(grant, operation, bytes).also { result ->
                if (result == CaptureAdmission.Queued || result == CaptureAdmission.AlreadyQueued) {
                    synchronized(refs) { bound }?.let { (vault, binding) ->
                        if (vault.isOpen && vault.generationId == grant.generation) {
                            vault.scope.launch { binding.resolvePending() }
                        }
                    }
                }
            }
        }

    suspend fun isAdmitted(
        context: Context,
        grant: CaptureGrant,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val app = credentialContext(context) ?: return@withContext false
            val inbox =
                lifecycle.withLock {
                    val current = writer(app, grant.generation) ?: return@withLock null
                    val published =
                        try {
                            readPublic(keyFile(app, grant.generation)) != null
                        } catch (_: IOException) {
                            false
                        } catch (_: IllegalStateException) {
                            false
                        }
                    current.takeIf { published }
                } ?: return@withContext false
            inbox.isAdmitted(grant)
        }

    private fun writer(
        app: Context,
        generation: String,
    ): CaptureInbox? {
        if (activeGeneration(app) != generation) return null
        active?.takeIf { it.first == generation }?.let { return it.second }
        val store = AtomicCaptureInboxStorage.credentialProtected(app, generation) ?: return null
        val seal =
            SealCapture { id, plaintext ->
                val public = checkNotNull(readPublic(keyFile(app, generation)))
                TinkCaptureKeys.sealer(public).encrypt(id, plaintext)
            }
        return CaptureInbox(generation, store, seal) { activeGeneration(app) == it }.also { active = generation to it }
    }

    private fun activeGeneration(app: Context): String? {
        val state = FileVaultMetadataStore(File(app.noBackupFilesDir, "vault/metadata.json")).read()
        return (state as? MetadataReadResult.Present)?.metadata?.takeIf { it.setupComplete }?.generationId
    }

    private fun hasFiles(
        app: Context,
        generation: String,
    ): Boolean = listOf("public", "captures").any { hasCapturePart(app, generation, it) }

    private fun hasCapturePart(
        app: Context,
        generation: String,
        suffix: String,
    ): Boolean {
        val base = keyFile(app, generation).baseFile.parentFile
        return listOf("", ".bak", ".new").any { File(base, "$generation.$suffix$it").exists() }
    }

    private fun keyFile(
        app: Context,
        generation: String,
    ) = AtomicFile(File(app.noBackupFilesDir, "sealed_captures/$generation.public"))

    private fun credentialContext(context: Context): Context? {
        val app = context.applicationContext
        if (context.isDeviceProtectedStorage || app.isDeviceProtectedStorage ||
            app.getSystemService(UserManager::class.java)?.isUserUnlocked != true
        ) {
            return null
        }
        return app
    }

    private fun readPublic(file: AtomicFile): ByteArray? =
        try {
            file.openRead().use { it.readNBytes(4097).also { bytes -> check(bytes.size in 1..4096) } }
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists() ||
                File(file.baseFile.path + ".new").exists()
            ) {
                throw missing
            }
            null
        }

    private fun writePublic(
        file: AtomicFile,
        bytes: ByteArray,
    ) {
        require(bytes.size in 1..4096)
        file.baseFile.parentFile?.mkdirs()
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        check(readPublic(file)?.contentEquals(bytes) == true)
    }
}
