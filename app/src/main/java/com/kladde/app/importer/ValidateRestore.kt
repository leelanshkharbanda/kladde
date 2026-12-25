package com.kladde.app.importer

import com.kladde.app.backup.BackupManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.io.InputStream

internal data class RestorePreview(
    val utcMillis: Long,
    val entries: Int,
    val drafts: Int,
    val people: Int,
    val notes: Int,
    val tags: Int,
    val originals: Int,
)

internal interface RestoreStage :
    Closeable,
    RestoreArchiveSink {
    suspend fun complete(manifest: BackupManifest): RestorePreview
}

internal sealed interface RestoreOutcome {
    class Preview internal constructor(
        val summary: RestorePreview,
        internal val stage: RestoreStage,
    ) : RestoreOutcome,
        Closeable {
        override fun close() = stage.close()
    }

    data class Rejected(
        val issue: RestoreIssue,
    ) : RestoreOutcome
}

internal class ValidateRestore(
    private val createStage: suspend () -> RestoreStage,
    private val supportedSchemas: IntRange,
) {
    suspend fun read(
        open: () -> InputStream,
        passphrase: CharArray,
    ): RestoreOutcome {
        var stage: RestoreStage? = null
        var preview: RestoreOutcome.Preview? = null
        var handedOff = false
        try {
            val result =
                withContext(Dispatchers.IO) {
                    withTimeout(5 * 60 * 1000L) {
                        val detached = createStage().also { stage = it }
                        val manifest = open().use { RestoreArchive.read(it, passphrase, detached, supportedSchemas) }
                        val summary = detached.complete(manifest)
                        ensureActive()
                        RestoreOutcome.Preview(summary, detached).also { preview = it }
                    }
                }
            handedOff = true
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: RestoreRejected) {
            return RestoreOutcome.Rejected(invalid.issue)
        } catch (_: Exception) {
            return RestoreOutcome.Rejected(RestoreIssue.UNREADABLE)
        } finally {
            passphrase.fill('\u0000')
            if (!handedOff) {
                withContext(Dispatchers.IO + NonCancellable) {
                    preview?.close() ?: stage?.close()
                }
            }
        }
    }
}
