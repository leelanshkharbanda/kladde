package com.kladde.app.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

internal interface NewBackupDocument {
    fun openNewOutput(): OutputStream

    fun reopenInput(): InputStream
}

internal sealed interface BackupProgress {
    data object Preparing : BackupProgress

    data class Writing(
        val bytes: Long,
    ) : BackupProgress

    data object Verifying : BackupProgress
}

internal sealed interface BackupOutcome {
    data class Verified(
        val snapshotUtcMs: Long,
    ) : BackupOutcome

    data class Failed(
        val mayContainIncompleteOutput: Boolean,
    ) : BackupOutcome
}

internal class VerifyBackup(
    private val snapshot: BackupSnapshotReader,
    private val ensureCurrent: () -> Boolean,
    private val saveVerifiedAt: suspend (Long) -> Unit,
) {
    suspend fun write(
        target: NewBackupDocument,
        secret: CharArray,
        report: (BackupProgress) -> Unit,
    ): BackupOutcome {
        var outputAttempted = false
        try {
            return withContext(Dispatchers.IO) {
                checkCurrent()
                report(BackupProgress.Preparing)
                // The user explicitly chose this new destination; never reuse or rewrite a previous result.
                val output = target.openNewOutput()
                outputAttempted = true
                report(BackupProgress.Writing(0))
                val written =
                    output.use {
                        BackupArchive.write(it, secret, snapshot) { size ->
                            if (!ensureCurrent()) throw CancellationException("Backup no longer current")
                            report(BackupProgress.Writing(size))
                        }
                    }
                checkCurrent()
                report(BackupProgress.Verifying)
                target.reopenInput().use { BackupArchive.verify(it, secret, written) }
                checkCurrent()
                saveVerifiedAt(written.snapshotUtcMs)
                BackupOutcome.Verified(written.snapshotUtcMs)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return BackupOutcome.Failed(outputAttempted)
        } finally {
            secret.fill('\u0000')
        }
    }

    private suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        if (!ensureCurrent()) throw CancellationException("Backup no longer current")
    }
}
