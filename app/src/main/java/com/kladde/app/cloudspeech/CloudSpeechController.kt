package com.kladde.app.cloudspeech

import com.kladde.app.audio.VOICE_MIME
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceStatus
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.speech.SpeechAttempt
import com.kladde.app.speech.SpeechFailure
import com.kladde.app.speech.SpeechRecording
import com.kladde.app.speech.UNSPECIFIED_TRANSCRIPT_LOCALE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.UUID

internal class CloudSpeechController(
    private val consent: SourceConsentGate,
    private val store: TranscriptAttemptStore,
    private val scope: CoroutineScope,
    private val isVaultOpen: () -> Boolean,
    private val transport: CloudSpeechTransport = OpenAiTranscriptionClient(),
    private val sessionKey: CloudSpeechSessionKey = CloudSpeechSessionKey(),
    private val attemptIds: () -> String = { UUID.randomUUID().toString() },
    private val isExternalAttemptActive: (mediaId: String) -> Boolean = { false },
) : Closeable {
    private data class ActiveAttempt(
        val attemptId: String,
        val job: Job,
    )

    private val monitor = Any()
    private val activeJobs = mutableMapOf<String, ActiveAttempt>()
    private var closed = false

    val sourceStatus: StateFlow<SourceStatus> =
        consent
            .observe(JournalSource.CLOUD_TRANSCRIPTION)
            .stateIn(scope, SharingStarted.Eagerly, consent.status(JournalSource.CLOUD_TRANSCRIPTION))

    val hasSessionKey: StateFlow<Boolean> = sessionKey.hasKeyFlow

    private val invalidation =
        consent.onInvalidate(JournalSource.CLOUD_TRANSCRIPTION) {
            val jobs =
                synchronized(monitor) {
                    activeJobs.values.toList().also { activeJobs.clear() }
                }
            jobs.forEach { it.job.cancel() }
            if (!consent.status(JournalSource.CLOUD_TRANSCRIPTION).enabled) {
                sessionKey.clear()
            }
        }

    fun observeTranscript(mediaId: String): Flow<TranscriptEntity?> = store.observeTranscript(mediaId)

    fun isAttemptActive(
        mediaId: String,
        attemptId: String? = null,
    ): Boolean =
        synchronized(monitor) {
            val active = activeJobs[mediaId]?.takeUnless { it.job.isCompleted } ?: return false
            attemptId == null || active.attemptId == attemptId
        }

    fun clearSessionKey() = sessionKey.clear()

    fun cancelAttempt(mediaId: String) {
        val active = synchronized(monitor) { activeJobs.remove(mediaId) }
        active?.job?.cancel()
    }

    suspend fun confirmAndTranscribe(
        mediaId: String,
        suppliedKey: CharArray? = null,
        language: String? = null,
        entryId: String = "",
    ): CloudSpeechOutcome {
        try {
            if (suppliedKey != null && !sessionKey.set(suppliedKey)) {
                return CloudSpeechOutcome.MissingKey
            }
        } finally {
            suppliedKey?.fill('\u0000')
        }
        if (!isVaultOpen() || synchronized(monitor) { closed }) return CloudSpeechOutcome.Cancelled
        if (!sessionKey.hasKey) return CloudSpeechOutcome.MissingKey
        if (isExternalAttemptActive(mediaId)) return CloudSpeechOutcome.AlreadyRunning

        val attemptId = attemptIds()
        val requestLanguage = language?.trim()?.takeIf(String::isNotEmpty)
        val attempt =
            SpeechAttempt(
                recording = SpeechRecording(entryId = entryId, mediaId = mediaId),
                id = attemptId,
                locale = requestLanguage ?: UNSPECIFIED_TRANSCRIPT_LOCALE,
                engineId = OPENAI_TRANSCRIPTION_ENGINE,
            )
        val expectedRevision = consent.status(JournalSource.CLOUD_TRANSCRIPTION).revision
        val confirmation =
            consent.confirm(JournalSource.CLOUD_TRANSCRIPTION, attemptId)
                ?: return CloudSpeechOutcome.NotAuthorized

        val deferred =
            synchronized(monitor) {
                if (closed || mediaId in activeJobs || isExternalAttemptActive(mediaId)) {
                    return CloudSpeechOutcome.AlreadyRunning
                }
                scope
                    .async {
                        runAttempt(attempt, confirmation, expectedRevision, requestLanguage)
                    }.also { activeJobs[mediaId] = ActiveAttempt(attemptId, it) }
            }

        return try {
            deferred.await()
        } catch (_: CancellationException) {
            CloudSpeechOutcome.Cancelled
        } finally {
            synchronized(monitor) {
                if (activeJobs[mediaId]?.job === deferred) activeJobs.remove(mediaId)
            }
        }
    }

    private suspend fun runAttempt(
        attempt: SpeechAttempt,
        confirmation: SourceConsentGate.Confirmation,
        expectedRevision: Long,
        requestLanguage: String?,
    ): CloudSpeechOutcome {
        val mediaId = attempt.recording.mediaId
        var attemptStarted = false
        var published: CloudSpeechResponse? = null
        try {
            val committed =
                consent.read(
                    source = JournalSource.CLOUD_TRANSCRIPTION,
                    confirmation = confirmation,
                    requestId = attempt.id,
                    load = {
                        if (!isVaultOpen()) return@read CloudSpeechResponse.Cancelled
                        if (!store.beginAttempt(attempt)) {
                            return@read CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
                        }
                        attemptStarted = true
                        val audioBytes =
                            store.readAudioBytes(mediaId)
                                ?: return@read CloudSpeechResponse.Failure(SpeechFailure.PlaybackUnavailable)
                        try {
                            sessionKey.useKey { key ->
                                transport.transcribe(
                                    CloudSpeechRequest(
                                        audioBytes = audioBytes,
                                        mimeType = VOICE_MIME,
                                        model = OPENAI_TRANSCRIPTION_MODEL,
                                        language = requestLanguage,
                                        filename = GENERIC_UPLOAD_FILENAME,
                                    ),
                                    apiKey = key,
                                )
                            } ?: CloudSpeechResponse.Cancelled
                        } finally {
                            audioBytes.fill(0)
                        }
                    },
                    publish = { response -> published = response },
                )

            if (!committed) {
                markCancelledIfOpen(attempt, attemptStarted)
                return CloudSpeechOutcome.Cancelled
            }

            return when (val response = published) {
                is CloudSpeechResponse.Success -> {
                    val saved =
                        store.completeAttempt(
                            attempt = attempt,
                            text = response.text,
                            stillAuthorized = {
                                isVaultOpen() &&
                                    consent.status(JournalSource.CLOUD_TRANSCRIPTION).let {
                                        it.access == SourceAccess.READY && it.revision == expectedRevision
                                    }
                            },
                        )
                    if (saved) {
                        CloudSpeechOutcome.Completed(attempt.id)
                    } else {
                        markCancelledIfOpen(attempt, attemptStarted)
                        CloudSpeechOutcome.Cancelled
                    }
                }

                is CloudSpeechResponse.Failure -> {
                    if (attemptStarted && isVaultOpen()) {
                        runCatching { store.failAttempt(attempt, response.error) }
                    }
                    CloudSpeechOutcome.Failed(response.error)
                }

                CloudSpeechResponse.Cancelled, null -> {
                    markCancelledIfOpen(attempt, attemptStarted)
                    CloudSpeechOutcome.Cancelled
                }
            }
        } catch (_: CancellationException) {
            markCancelledIfOpen(attempt, attemptStarted)
            return CloudSpeechOutcome.Cancelled
        }
    }

    private suspend fun markCancelledIfOpen(
        attempt: SpeechAttempt,
        attemptStarted: Boolean,
    ) {
        if (!attemptStarted || !isVaultOpen()) return
        withContext(NonCancellable) {
            if (isVaultOpen()) {
                runCatching { store.cancelAttempt(attempt) }
            }
        }
    }

    override fun close() {
        val jobs =
            synchronized(monitor) {
                if (closed) return
                closed = true
                activeJobs.values.toList().also { activeJobs.clear() }
            }
        invalidation.close()
        sessionKey.close()
        jobs.forEach { it.job.cancel() }
    }
}
