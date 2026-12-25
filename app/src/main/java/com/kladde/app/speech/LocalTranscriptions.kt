package com.kladde.app.speech

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.MediaKind
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.media.MediaReadResult
import com.kladde.app.search.SearchIndex
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.util.UUID

internal sealed interface SpeechStart {
    data class Started(
        val attempt: SpeechAttempt,
    ) : SpeechStart

    data class NeedsModel(
        val locale: String,
        val approximateDownloadMb: Int?,
    ) : SpeechStart

    data object UnsupportedLanguage : SpeechStart

    data object UnsupportedRecording : SpeechStart

    data object ModelUnavailable : SpeechStart

    data object AlreadyComplete : SpeechStart

    data object Busy : SpeechStart

    data object Locked : SpeechStart
}

internal sealed interface SpeechStatus {
    data object NoRecording : SpeechStatus

    data object NotStarted : SpeechStatus

    data object Interrupted : SpeechStatus

    data class Recorded(
        val transcript: TranscriptEntity,
    ) : SpeechStatus
}

/** One instance per open vault, and one recognition job at a time. */
internal class LocalTranscriptions(
    private val vault: VaultSession,
    private val database: KladdeDatabase,
    private val engine: OfflineSpeechEngine,
    private val clock: () -> Long = System::currentTimeMillis,
    private val isExternalAttemptActive: (mediaId: String, attemptId: String?) -> Boolean = { _, _ -> false },
) {
    private data class Active(
        val attempt: SpeechAttempt,
        val job: Job,
    )

    private val media = database.mediaDao()
    private val index = SearchIndex(database)
    private val requests = Mutex()

    @Volatile
    private var active: Active? = null

    fun hasActiveAttempt(mediaId: String): Boolean =
        active
            ?.takeUnless { it.job.isCompleted }
            ?.attempt
            ?.recording
            ?.mediaId == mediaId

    fun observe(recording: SpeechRecording): Flow<SpeechStatus> =
        database.invalidationTracker
            .createFlow("transcript", "entry_media", "media")
            .map { status(recording) }
            .distinctUntilChanged()

    private suspend fun status(recording: SpeechRecording): SpeechStatus =
        database.withTransaction {
            checkOpen()
            if (linkedAudio(recording) == null) return@withTransaction SpeechStatus.NoRecording
            val row = media.getTranscript(recording.mediaId) ?: return@withTransaction SpeechStatus.NotStarted
            checkOpen()
            val unfinished = SpeechAttempts.isActive(row)
            val ownedLocally = row.attemptId != null && active?.takeUnless { it.job.isCompleted }?.attempt?.id == row.attemptId
            val ownedExternally = row.attemptId != null && isExternalAttemptActive(recording.mediaId, row.attemptId)
            if (unfinished && !ownedLocally && !ownedExternally) {
                SpeechStatus.Interrupted
            } else {
                SpeechStatus.Recorded(row)
            }
        }

    suspend fun start(
        recording: SpeechRecording,
        languageTag: String,
    ): SpeechStart =
        requests.withLock {
            if (!vault.isOpen) return@withLock SpeechStart.Locked
            if (active?.job?.isCompleted == false) return@withLock SpeechStart.Busy
            if (isExternalAttemptActive(recording.mediaId, null)) return@withLock SpeechStart.Busy
            val locale = speechLocale(languageTag) ?: return@withLock SpeechStart.UnsupportedLanguage
            val already =
                database.withTransaction {
                    checkOpen()
                    if (linkedAudio(recording) == null) return@withTransaction SpeechStart.UnsupportedRecording
                    if (media.getTranscript(recording.mediaId)?.state == TranscriptState.COMPLETE.code) {
                        SpeechStart.AlreadyComplete
                    } else {
                        null
                    }
                }
            if (already != null) return@withLock already
            val model =
                try {
                    withTimeoutOrNull(MODEL_PROBE_MS) { engine.modelStatus(locale) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            when (model) {
                LocalModelStatus.Ready -> Unit
                is LocalModelStatus.NotInstalled -> return@withLock SpeechStart.NeedsModel(locale, model.approximateDownloadMb)
                else -> return@withLock SpeechStart.ModelUnavailable
            }
            val attempt = SpeechAttempt(recording, UUID.randomUUID().toString(), locale, engine.id)
            val job = vault.scope.launch(start = CoroutineStart.LAZY) { run(attempt) }
            active = Active(attempt, job)
            var launched = false
            try {
                val beforeQueue =
                    database.withTransaction {
                        checkOpen()
                        if (linkedAudio(recording) == null) return@withTransaction SpeechStart.UnsupportedRecording
                        if (media.getTranscript(recording.mediaId)?.state == TranscriptState.COMPLETE.code) {
                            return@withTransaction SpeechStart.AlreadyComplete
                        }
                        media.upsertTranscript(SpeechAttempts.queue(attempt, clock()))
                        checkOpen()
                        null
                    }
                if (beforeQueue != null) return@withLock beforeQueue
                launched = job.start()
                if (launched) SpeechStart.Started(attempt) else SpeechStart.Locked
            } finally {
                if (!launched) {
                    job.cancel()
                    active = null
                }
            }
        }

    suspend fun cancel(attempt: SpeechAttempt): Boolean =
        requests.withLock {
            val running = active?.takeIf { it.attempt == attempt } ?: return@withLock false
            val changed = change(attempt) { SpeechAttempts.cancel(it, attempt, clock()) }
            if (changed) running.job.cancel()
            changed
        }

    private suspend fun run(attempt: SpeechAttempt) {
        if (!change(attempt) { SpeechAttempts.start(it, attempt, clock()) }) return
        val outcome =
            try {
                withTimeoutOrNull(RECOGNITION_MS) { recognize(attempt) } ?: Failed(SpeechFailure.TimedOut)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: EOFException) {
                Failed(SpeechFailure.UnsupportedInput)
            } catch (_: Exception) {
                Failed(SpeechFailure.RecognitionFailed)
            }
        currentCoroutineContext().ensureActive()
        when (outcome) {
            is Complete -> change(attempt) { SpeechAttempts.complete(it, attempt, outcome.text, clock()) }
            is Failed -> change(attempt) { SpeechAttempts.fail(it, attempt, outcome.reason, clock()) }
        }
    }

    private sealed interface Outcome

    private data class Complete(
        val text: String,
    ) : Outcome

    private data class Failed(
        val reason: SpeechFailure,
    ) : Outcome

    private suspend fun recognize(attempt: SpeechAttempt): Outcome {
        checkOpen()
        val source = database.media.openMedia(attempt.recording.mediaId)
        if (source !is MediaReadResult.Ready) return Failed(SpeechFailure.PlaybackUnavailable)
        return source.stream.use { reader ->
            val pcm = RecordingPcm.open(reader, source.byteCount) ?: return@use Failed(SpeechFailure.UnsupportedInput)
            val text = engine.recognize(attempt.locale, pcm)
            checkOpen()
            when {
                !pcm.fullyRead -> Failed(SpeechFailure.RecognitionFailed)
                text.isNullOrBlank() -> Failed(SpeechFailure.NoSpeech)
                else -> Complete(text)
            }
        }
    }

    private suspend fun change(
        attempt: SpeechAttempt,
        transform: (TranscriptEntity?) -> TranscriptEntity?,
    ): Boolean =
        database.withTransaction {
            checkOpen()
            if (linkedAudio(attempt.recording) == null) return@withTransaction false
            val next = transform(media.getTranscript(attempt.recording.mediaId)) ?: return@withTransaction false
            media.upsertTranscript(next)
            if (next.state == TranscriptState.COMPLETE.code) index.refreshForMedia(attempt.recording.mediaId)
            checkOpen()
            true
        }

    private suspend fun linkedAudio(recording: SpeechRecording): MediaEntity? {
        val row = media.getById(recording.mediaId) ?: return null
        return row.takeIf {
            it.kind == MediaKind.AUDIO.code && it.mime == RecordingPcm.WAV_MIME &&
                media.getEntryMedia(recording.entryId).any { link -> link.mediaId == recording.mediaId }
        }
    }

    private suspend fun checkOpen() {
        currentCoroutineContext().ensureActive()
        if (!vault.isOpen) throw CancellationException("Vault closed")
    }

    private companion object {
        const val MODEL_PROBE_MS = 5_000L
        const val RECOGNITION_MS = 120_000L
    }
}
