package com.kladde.app.cloudspeech

import com.kladde.app.speech.SpeechFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

internal const val OPENAI_TRANSCRIPTION_ENDPOINT = "https://api.openai.com/v1/audio/transcriptions"
internal const val OPENAI_TRANSCRIPTION_MODEL = "whisper-1"
internal const val OPENAI_TRANSCRIPTION_ENGINE = "openai:whisper-1"
internal const val GENERIC_UPLOAD_FILENAME = "recording.wav"
internal const val MAX_CLOUD_RESPONSE_BYTES = 512 * 1024

internal class CloudSpeechRequest(
    val audioBytes: ByteArray,
    val mimeType: String,
    val model: String = OPENAI_TRANSCRIPTION_MODEL,
    val language: String? = null,
    val filename: String = GENERIC_UPLOAD_FILENAME,
) {
    override fun toString(): String = "CloudSpeechRequest(model=$model, mimeType=$mimeType, filename=$filename, bytes=${audioBytes.size})"
}

internal sealed interface CloudSpeechResponse {
    class Success(
        val text: String,
    ) : CloudSpeechResponse {
        override fun toString(): String = "CloudSpeechResponse.Success(redacted)"
    }

    data class Failure(
        val error: SpeechFailure,
    ) : CloudSpeechResponse

    data object Cancelled : CloudSpeechResponse
}

internal sealed interface CloudSpeechOutcome {
    data class Completed(
        val attemptId: String,
    ) : CloudSpeechOutcome

    data class Failed(
        val error: SpeechFailure,
    ) : CloudSpeechOutcome

    data object Cancelled : CloudSpeechOutcome

    data object MissingKey : CloudSpeechOutcome

    data object NotAuthorized : CloudSpeechOutcome

    data object AlreadyRunning : CloudSpeechOutcome
}

internal class CloudSpeechSessionKey : Closeable {
    private val lock = Any()
    private var key: CharArray? = null
    private var closed = false
    private val present = MutableStateFlow(false)

    val hasKeyFlow: StateFlow<Boolean> = present.asStateFlow()
    val hasKey: Boolean get() = present.value

    fun set(raw: CharArray): Boolean {
        val trimmed = trimChars(raw)
        if (trimmed.isEmpty()) {
            trimmed.fill('\u0000')
            return false
        }
        synchronized(lock) {
            if (closed) {
                trimmed.fill('\u0000')
                return false
            }
            key?.fill('\u0000')
            key = trimmed
            present.value = true
            return true
        }
    }

    fun set(raw: String): Boolean {
        val chars = raw.toCharArray()
        return try {
            set(chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    inline fun <R> useKey(block: (CharArray) -> R): R? {
        val copy = copyKey() ?: return null
        return try {
            block(copy)
        } finally {
            copy.fill('\u0000')
        }
    }

    @PublishedApi
    internal fun copyKey(): CharArray? =
        synchronized(lock) {
            if (closed) null else key?.copyOf()
        }

    fun clear() {
        synchronized(lock) {
            key?.fill('\u0000')
            key = null
            present.value = false
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            key?.fill('\u0000')
            key = null
            present.value = false
        }
    }

    override fun toString(): String = "CloudSpeechSessionKey(present=${present.value})"

    private fun trimChars(chars: CharArray): CharArray {
        var start = 0
        var end = chars.size
        while (start < end && chars[start].isWhitespace()) start++
        while (end > start && chars[end - 1].isWhitespace()) end--
        return chars.copyOfRange(start, end)
    }
}
