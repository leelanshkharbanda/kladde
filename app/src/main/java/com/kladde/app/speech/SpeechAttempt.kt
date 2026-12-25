package com.kladde.app.speech

import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import java.util.Locale

internal data class SpeechRecording(
    val entryId: String,
    val mediaId: String,
)

internal data class SpeechAttempt(
    val recording: SpeechRecording,
    val id: String,
    val locale: String,
    val engineId: String,
)

internal enum class SpeechFailure(
    val code: String,
) {
    UnsupportedInput("unsupported_input"),
    PlaybackUnavailable("audio_unavailable"),
    ModelUnavailable("model_unavailable"),
    NoSpeech("no_speech"),
    TimedOut("timeout"),
    RecognitionFailed("recognition_failed"),
    RejectedKey("rejected_key"),
    RateLimited("rate_limited"),
    NetworkUnavailable("network_error"),
    ProviderFailed("provider_error"),
    ;

    companion object {
        fun fromCode(code: String?): SpeechFailure? = entries.firstOrNull { it.code == code }
    }
}

internal const val UNSPECIFIED_TRANSCRIPT_LOCALE = ""

internal fun speechLocale(tag: String): String? =
    when (Locale.forLanguageTag(tag).toLanguageTag()) {
        "en", "en-US" -> "en-US"
        "de", "de-DE" -> "de-DE"
        else -> null
    }

internal object SpeechAttempts {
    fun isActive(row: TranscriptEntity?): Boolean =
        row != null && (row.state == TranscriptState.QUEUED.code || row.state == TranscriptState.RUNNING.code)

    fun queue(
        attempt: SpeechAttempt,
        now: Long,
    ) = TranscriptEntity(
        mediaId = attempt.recording.mediaId,
        state = TranscriptState.QUEUED.code,
        locale = attempt.locale,
        engine = attempt.engineId,
        attemptId = attempt.id,
        updatedMs = now,
    )

    fun start(
        row: TranscriptEntity?,
        attempt: SpeechAttempt,
        now: Long,
    ): TranscriptEntity? =
        row
            ?.takeIf { it.matches(attempt) && it.state == TranscriptState.QUEUED.code }
            ?.copy(state = TranscriptState.RUNNING.code, updatedMs = now)

    fun complete(
        row: TranscriptEntity?,
        attempt: SpeechAttempt,
        text: String,
        now: Long,
    ): TranscriptEntity? {
        val active = running(row, attempt) ?: return null
        val visible = text.trim()
        if (visible.isEmpty()) return fail(active, attempt, SpeechFailure.NoSpeech, now)
        if (visible.length > MAX_TRANSCRIPT_CHARS) return fail(active, attempt, SpeechFailure.RecognitionFailed, now)
        return active.copy(state = TranscriptState.COMPLETE.code, text = visible, errorCode = null, updatedMs = now)
    }

    fun fail(
        row: TranscriptEntity?,
        attempt: SpeechAttempt,
        failure: SpeechFailure,
        now: Long,
    ): TranscriptEntity? =
        running(row, attempt)?.copy(state = TranscriptState.FAILED.code, text = null, errorCode = failure.code, updatedMs = now)

    fun cancel(
        row: TranscriptEntity?,
        attempt: SpeechAttempt,
        now: Long,
    ): TranscriptEntity? =
        row
            ?.takeIf {
                it.matches(attempt) && (it.state == TranscriptState.QUEUED.code || it.state == TranscriptState.RUNNING.code)
            }?.copy(state = TranscriptState.CANCELLED.code, text = null, errorCode = null, updatedMs = now)

    private fun running(
        row: TranscriptEntity?,
        attempt: SpeechAttempt,
    ) = row?.takeIf { it.matches(attempt) && it.state == TranscriptState.RUNNING.code }

    private fun TranscriptEntity.matches(attempt: SpeechAttempt): Boolean =
        mediaId == attempt.recording.mediaId && attemptId == attempt.id &&
            locale == attempt.locale && engine == attempt.engineId

    private const val MAX_TRANSCRIPT_CHARS = 32_768
}
