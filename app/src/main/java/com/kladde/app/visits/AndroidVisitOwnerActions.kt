package com.kladde.app.visits

import android.content.Context
import android.util.AtomicFile
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureKind
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

/** Explicit owner actions only. Construction, unlock, and reading Day must not start capture. */
internal class AndroidVisitOwnerActions(
    context: Context,
    private val database: KladdeDatabase,
    private val vault: VaultSession,
    private val consent: SourceConsentGate,
    private val visits: VaultVisitStore,
    private val presentingUnlockedVault: () -> Boolean,
) {
    private val app = context.applicationContext
    private val registration = PrivateVisitRegistration(app.noBackupFilesDir, vault.generationId)

    suspend fun inspect(): VisitCollectionStatus =
        withContext(Dispatchers.IO) {
            val source = consent.status(JournalSource.VISITS)
            val access = app.passiveVisitAccess(source.enabled && vault.isOpen && presentingUnlockedVault()).status
            if (access != VisitCollectionStatus.PASSIVE_ONLY) return@withContext access
            if (source.access != SourceAccess.READY) return@withContext VisitCollectionStatus.OFF
            val saved = registration.read()
            if (saved is RegisteredVisit.Unavailable) return@withContext VisitCollectionStatus.SINK_UNAVAILABLE
            val current =
                (saved as? RegisteredVisit.Current)?.registration
                    ?: return@withContext VisitCollectionStatus.OFF
            val grant = CaptureGrant(current.token.generation, CaptureKind.VISIT, current.token.admissionRevision)
            if (AndroidVisitBackgroundDelivery.isRegistered(app, current) && AndroidCaptureInboxHost.isAdmitted(app, grant)) {
                VisitCollectionStatus.PASSIVE_ONLY
            } else {
                VisitCollectionStatus.OFF
            }
        }

    suspend fun startAfterOwnerOptIn(): VisitCollectionStatus =
        mutations.withLock {
            fun privatelyPresented() = vault.isOpen && presentingUnlockedVault()

            fun access(): VisitCollectionStatus {
                val source = consent.status(JournalSource.VISITS)
                val status = app.passiveVisitAccess(source.enabled && privatelyPresented()).status
                return if (status == VisitCollectionStatus.PASSIVE_ONLY && source.access != SourceAccess.READY) {
                    VisitCollectionStatus.OFF
                } else {
                    status
                }
            }
            val before = access()
            if (before != VisitCollectionStatus.PASSIVE_ONLY) return@withLock before
            val old = registration.read()
            if (old is RegisteredVisit.Unavailable) return@withLock VisitCollectionStatus.SINK_UNAVAILABLE
            val previous = (old as? RegisteredVisit.Current)?.registration
            val grant =
                try {
                    AndroidCaptureInboxHost.enableVisits(app, database, vault, visits)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@withLock VisitCollectionStatus.SINK_UNAVAILABLE
            var prepared: PassiveVisitRegistration? = null

            suspend fun rollBack() =
                withContext(NonCancellable) {
                    // A failed OS start must stop callbacks, not discard already sealed owner-approved samples.
                    prepared?.let {
                        registration.clearExact(it)
                        AndroidVisitBackgroundDelivery.unregister(app, it)
                    }
                    if (previous != prepared) {
                        previous?.let {
                            registration.clearExact(it)
                            AndroidVisitBackgroundDelivery.unregister(app, it)
                        }
                    }
                }
            try {
                if (access() == VisitCollectionStatus.PASSIVE_ONLY &&
                    AndroidVisitBackgroundDelivery.register(app, consent, grant, ::privatelyPresented, previous) { request ->
                        registration.write(request).also { if (it) prepared = request }
                    } != null
                ) {
                    return@withLock VisitCollectionStatus.PASSIVE_ONLY
                }
                rollBack()
                access().takeUnless { it == VisitCollectionStatus.PASSIVE_ONLY } ?: VisitCollectionStatus.SINK_UNAVAILABLE
            } catch (cancelled: CancellationException) {
                rollBack()
                throw cancelled
            } catch (_: Exception) {
                rollBack()
                VisitCollectionStatus.SINK_UNAVAILABLE
            }
        }

    /** Retire durable admission before the old native callback can enqueue again; stop its exact handle. */
    suspend fun stopFromOwner(): Boolean =
        mutations.withLock {
            if (!vault.isOpen || !presentingUnlockedVault()) return@withLock false
            withContext(NonCancellable) {
                val saved = registration.read()
                val callbackRetired =
                    when (saved) {
                        is RegisteredVisit.Current -> {
                            val erased = registration.clearExact(saved.registration)
                            AndroidVisitBackgroundDelivery.unregister(app, saved.registration)
                            erased
                        }

                        RegisteredVisit.Missing -> {
                            true
                        }

                        RegisteredVisit.Unavailable -> {
                            false
                        }
                    }
                val admissionRetired = AndroidCaptureInboxHost.stopVisits(app, vault)
                callbackRetired && admissionRetired
            }
        }

    private companion object {
        val mutations = Mutex()
    }
}

internal sealed interface RegisteredVisit {
    data object Missing : RegisteredVisit

    data object Unavailable : RegisteredVisit

    data class Current(
        val registration: PassiveVisitRegistration,
    ) : RegisteredVisit
}

/** Private Android callback identity only. It is not consent and contains no location sample. */
internal class PrivateVisitRegistration(
    noBackup: File,
    private val generation: String,
) {
    init {
        require(UUID.fromString(generation).toString() == generation)
    }

    private val file = AtomicFile(File(noBackup, "visit_registration/$generation"))

    fun read(): RegisteredVisit {
        return try {
            val bytes = file.openRead().use { it.readNBytes(129) }
            val parts = bytes.decodeToString().split(':', limit = 3)
            if (bytes.size !in 1..128 || parts.size != 2) return RegisteredVisit.Unavailable
            val revision = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return RegisteredVisit.Unavailable
            val after = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return RegisteredVisit.Unavailable
            RegisteredVisit.Current(PassiveVisitRegistration(VisitRegistrationToken(generation, revision), after))
        } catch (_: FileNotFoundException) {
            if (listOf("", ".bak", ".new").any { File(file.baseFile.path + it).exists() }) {
                RegisteredVisit.Unavailable
            } else {
                RegisteredVisit.Missing
            }
        } catch (_: IOException) {
            RegisteredVisit.Unavailable
        }
    }

    fun write(candidate: PassiveVisitRegistration): Boolean {
        require(candidate.token.generation == generation)
        val stream =
            try {
                file.startWrite()
            } catch (_: IOException) {
                return false
            }
        return try {
            stream.write("${candidate.token.admissionRevision}:${candidate.afterNanos}".encodeToByteArray())
            stream.fd.sync()
            file.finishWrite(stream)
            read() == RegisteredVisit.Current(candidate)
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    fun isCurrent(expected: PassiveVisitRegistration): Boolean = read() == RegisteredVisit.Current(expected)

    fun clearExact(expected: PassiveVisitRegistration): Boolean {
        if (!isCurrent(expected)) return false
        file.delete()
        return read() == RegisteredVisit.Missing
    }
}
