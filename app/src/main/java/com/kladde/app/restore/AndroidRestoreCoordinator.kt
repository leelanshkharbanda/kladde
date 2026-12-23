package com.kladde.app.restore

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.AtomicFile
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RestorePreview
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.reminders.InlineReplyGrantMirror
import com.kladde.app.reminders.ReminderRepository
import com.kladde.app.reminders.ReminderScheduleMirror
import com.kladde.app.reminders.ReminderScheduler
import com.kladde.app.vault.AndroidKeystoreKeyWrapper
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultAuthenticationException
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultDataMissingException
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.visits.AndroidVisitBackgroundDelivery
import com.kladde.app.visits.PrivateVisitRegistration
import com.kladde.app.visits.RegisteredVisit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import java.io.File

// Old alarm mirrors must not fire after a durable pointer switch, including after process death.
internal fun restoreBlocksReminders(context: Context): Boolean {
    val root = File(context.applicationContext.noBackupFilesDir, "vault")
    if (!File(root, "restore-install.json").exists()) return false
    return try {
        val selection = FileGenerationSelection(root, FileVaultMetadataStore(File(root, "metadata.json")))
        val plan = selection.plan()
        plan != null && selection.selected() == plan.candidate
    } catch (_: Exception) {
        true
    }
}

internal class AndroidRestoreCoordinator(
    context: Context,
    private val keys: AndroidKeystoreKeyWrapper,
    metadata: FileVaultMetadataStore,
    private val controller: () -> VaultController,
    private val active: () -> Pair<VaultSession, KladdeDatabase>?,
) {
    private val app = context.applicationContext
    private val selection = FileGenerationSelection(File(app.noBackupFilesDir, "vault"), metadata)
    private val capture =
        object : ReplacementAdmission {
            override suspend fun readyCutoff(previous: WrappedVaultMetadata?): ReplacementCutoff? {
                if (previous == null) return ReplacementCutoff(null, 0)
                val (session, database) =
                    active()?.takeIf {
                        it.first.isOpen && it.first.generationId == previous.generationId
                    } ?: return null
                val epoch = AndroidCaptureInboxHost.prepareReplacement(app, database, session) ?: return null
                return ReplacementCutoff(previous.generationId, epoch)
            }

            override suspend fun withExact(
                cutoff: ReplacementCutoff,
                publish: suspend () -> ReplacementResult,
            ): ReplacementResult? = AndroidCaptureInboxHost.publishReplacement(app, cutoff.generationId, cutoff.captureRevision, publish)
        }
    private val protocol =
        RestoreReplacement(
            app,
            selection,
            keys,
            capture,
            publishPrepared = { previous, cutoff, publish ->
                controller().whileQuiescedForReplacement(previous, publish) { commit ->
                    capture.withExact(cutoff, commit)
                }
            },
            reconcileSelected = ::reconcile,
            retire = ::retire,
        )

    suspend fun review(preview: RestoreOutcome.Preview): ReplacementReview? =
        try {
            protocol.review(preview)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    suspend fun install(
        review: ReplacementReview,
        current: () -> Boolean,
        authenticate: suspend () -> AuthResult,
    ): ReplacementResult {
        try {
            return protocol.install(review, current, authenticate)
        } finally {
            withContext(Dispatchers.IO + NonCancellable) {
                val plan = runCatching { selection.plan() }.getOrNull()
                if (plan != null && runCatching { selection.selected() == plan.candidate }.getOrDefault(false)) {
                    // Old alarms must not fire while the new vault waits for a fresh verified open.
                    runCatching { suspendOldSurfaces() }
                }
            }
        }
    }

    /** Called only from VaultController after a normal successful device credential prompt. */
    suspend fun verifyAfterDeviceAuthentication(onVerified: (RestorePreview) -> Unit): GenerationRecovery =
        protocol.afterFreshColdUnlock(onVerified) { metadata ->
            try {
                reopenRestoredDatabase(app, keys, metadata) { db ->
                    val readable =
                        db.openHelper.readableDatabase.query("PRAGMA quick_check").use { row ->
                            row.moveToFirst() && row.getString(0) == "ok" && !row.moveToNext()
                        }
                    if (readable) GenerationReadability.VERIFIED else GenerationReadability.UNREADABLE
                }
            } catch (_: VaultAuthenticationException) {
                GenerationReadability.NOT_CHECKED
            } catch (_: VaultDataMissingException) {
                GenerationReadability.UNREADABLE
            } catch (_: SQLiteDatabaseCorruptException) {
                GenerationReadability.UNREADABLE
            } catch (_: SQLiteNotADatabaseException) {
                GenerationReadability.UNREADABLE
            }
        }

    private fun suspendOldSurfaces() {
        val previous = ReminderScheduleMirror(app).loadAll()
        ReminderScheduler.syncSchedules(app, previous, emptyList())
        ReminderScheduler.clearDeliveredNotifications(app)
    }

    private suspend fun reconcile(selected: WrappedVaultMetadata): Boolean {
        val plan = selection.plan() ?: return false
        val restoring = selected == plan.candidate
        val current =
            if (restoring) {
                emptyList()
            } else {
                reopenRestoredDatabase(app, keys, selected) { db ->
                    ReminderRepository(db.daySourceDao()).getAllReminders()
                }
            }
        ReminderScheduler.syncSchedules(app, ReminderScheduleMirror(app).loadAll(), current)
        ReminderScheduler.clearDeliveredNotifications(app)
        refreshRestoreWidgets(app)
        return true
    }

    private fun stopVisitRegistration(metadata: WrappedVaultMetadata) {
        val registration = PrivateVisitRegistration(app.noBackupFilesDir, metadata.generationId)
        when (val current = registration.read()) {
            is RegisteredVisit.Current -> {
                AndroidVisitBackgroundDelivery.unregister(app, current.registration)
                check(registration.clearExact(current.registration))
            }

            RegisteredVisit.Missing -> {
                Unit
            }

            RegisteredVisit.Unavailable -> {
                error("Cannot confirm that the retired visit registration is gone")
            }
        }
    }

    private fun retire(metadata: WrappedVaultMetadata) {
        check(selection.selected()?.generationId != metadata.generationId)
        val generation = metadata.generationId
        val inline = InlineReplyGrantMirror.credentialProtected(app)
        if (inline?.load()?.generation == generation) check(inline.clear())
        stopVisitRegistration(metadata)
        val name = KladdeDatabase.fileNameForGeneration(generation)
        app.deleteDatabase(name)
        check(!app.getDatabasePath(name).exists())
        val originals = File(app.noBackupFilesDir, "media/$generation")
        check(!originals.exists() || originals.deleteRecursively())
        for (suffix in listOf("public", "captures")) {
            val file = File(app.noBackupFilesDir, "sealed_captures/$generation.$suffix")
            AtomicFile(file).delete()
            check(listOf("", ".bak", ".new").none { File(file.path + it).exists() })
        }
        keys.retireGeneration(generation)
    }
}
