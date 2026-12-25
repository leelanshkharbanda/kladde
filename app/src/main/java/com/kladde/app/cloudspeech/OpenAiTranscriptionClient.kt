package com.kladde.app.cloudspeech

import com.kladde.app.consent.JournalSource
import com.kladde.app.network.GuardedMultipartRequest
import com.kladde.app.network.HttpTransportErrorKind
import com.kladde.app.network.KladdeHttpClient
import com.kladde.app.network.KladdeHttpTransport
import com.kladde.app.network.MultipartFilePart
import com.kladde.app.network.WebUrl
import com.kladde.app.speech.SpeechFailure
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal fun interface CloudSpeechTransport {
    suspend fun transcribe(
        request: CloudSpeechRequest,
        apiKey: CharArray,
    ): CloudSpeechResponse
}

@Serializable
private data class OpenAiTranscriptPayload(
    val text: String? = null,
)

internal class OpenAiTranscriptionClient(
    private val endpoint: WebUrl = WebUrl.requireParse(OPENAI_TRANSCRIPTION_ENDPOINT),
    private val http: KladdeHttpTransport = KladdeHttpClient(),
) : CloudSpeechTransport {
    init {
        require(endpoint.isHttps) { "Cloud transcription endpoint must use HTTPS" }
    }

    override suspend fun transcribe(
        request: CloudSpeechRequest,
        apiKey: CharArray,
    ): CloudSpeechResponse {
        if (apiKey.isEmpty()) return CloudSpeechResponse.Failure(SpeechFailure.RejectedKey)
        if (request.audioBytes.isEmpty()) return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)

        val fields =
            buildMap {
                put("model", request.model)
                put("response_format", "json")
                request.language
                    ?.trim()
                    ?.takeIf(String::isNotEmpty)
                    ?.let { put("language", it) }
            }

        val response =
            http.postMultipart(
                GuardedMultipartRequest(
                    source = JournalSource.CLOUD_TRANSCRIPTION,
                    url = endpoint,
                    headers =
                        mapOf(
                            "Authorization" to "Bearer ${String(apiKey)}",
                            "Accept" to "application/json",
                        ),
                    fields = fields,
                    filePart =
                        MultipartFilePart(
                            fieldName = "file",
                            filename = request.filename,
                            mimeType = request.mimeType,
                            bytes = request.audioBytes,
                        ),
                    maxBytes = MAX_CLOUD_RESPONSE_BYTES,
                    connectTimeoutSec = 10,
                    writeTimeoutSec = 30,
                    readTimeoutSec = 60,
                    callTimeoutSec = 90,
                ),
            )

        return when (response.error) {
            HttpTransportErrorKind.CANCELLED -> {
                CloudSpeechResponse.Cancelled
            }

            HttpTransportErrorKind.TIMEOUT -> {
                CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
            }

            HttpTransportErrorKind.OFFLINE, HttpTransportErrorKind.IO -> {
                CloudSpeechResponse.Failure(SpeechFailure.NetworkUnavailable)
            }

            HttpTransportErrorKind.POLICY_REJECTED -> {
                CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
            }

            null -> {
                parseResponse(response.code, response.bytes)
            }
        }
    }

    private fun parseResponse(
        code: Int,
        bytes: ByteArray?,
    ): CloudSpeechResponse {
        if (code == 401 || code == 403) return CloudSpeechResponse.Failure(SpeechFailure.RejectedKey)
        if (code == 429) return CloudSpeechResponse.Failure(SpeechFailure.RateLimited)
        if (code == 408 || code == 504) return CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
        if (code !in 200..299) return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        if (bytes == null || bytes.isEmpty() || bytes.size > MAX_CLOUD_RESPONSE_BYTES) {
            return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        }
        val decoded =
            try {
                json.decodeFromString<OpenAiTranscriptPayload>(bytes.decodeToString())
            } catch (_: SerializationException) {
                return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
            } catch (_: IllegalArgumentException) {
                return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
            }
        val text = decoded.text?.trim().orEmpty()
        return if (text.isNotEmpty()) {
            CloudSpeechResponse.Success(text)
        } else {
            CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
    }
}
