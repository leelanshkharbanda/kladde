package com.kladde.app.cloudspeech

import com.kladde.app.speech.SpeechFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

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
    private val endpoint: HttpUrl = OPENAI_TRANSCRIPTION_ENDPOINT.toHttpUrl(),
    private val client: OkHttpClient = defaultClient(),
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

        val bodyBuilder =
            MultipartBody
                .Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    name = "file",
                    filename = request.filename,
                    body = request.audioBytes.toRequestBody(request.mimeType.toMediaType()),
                ).addFormDataPart("model", request.model)
                .addFormDataPart("response_format", "json")
        request.language?.trim()?.takeIf(String::isNotEmpty)?.let { lang ->
            bodyBuilder.addFormDataPart("language", lang)
        }

        val httpRequest =
            Request
                .Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${String(apiKey)}")
                .header("Accept", "application/json")
                .post(bodyBuilder.build())
                .build()

        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(httpRequest)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (!continuation.isActive) return
                        val response =
                            when {
                                call.isCanceled() -> {
                                    CloudSpeechResponse.Cancelled
                                }

                                e is SocketTimeoutException || e is InterruptedIOException -> {
                                    CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
                                }

                                else -> {
                                    CloudSpeechResponse.Failure(SpeechFailure.NetworkUnavailable)
                                }
                            }
                        continuation.resume(response)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (!continuation.isActive) {
                            response.close()
                            return
                        }
                        val parsed = response.use(::parseResponse)
                        continuation.resume(parsed)
                    }
                },
            )
        }
    }

    private fun parseResponse(response: Response): CloudSpeechResponse {
        val code = response.code
        if (code == 401 || code == 403) return CloudSpeechResponse.Failure(SpeechFailure.RejectedKey)
        if (code == 429) return CloudSpeechResponse.Failure(SpeechFailure.RateLimited)
        if (code == 408 || code == 504) return CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
        if (code !in 200..299) return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)

        val body = response.body ?: return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        if (body.contentLength() > MAX_CLOUD_RESPONSE_BYTES) {
            return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        }
        val bytes =
            try {
                body.byteStream().readNBytes(MAX_CLOUD_RESPONSE_BYTES + 1)
            } catch (_: SocketTimeoutException) {
                return CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
            } catch (_: InterruptedIOException) {
                return CloudSpeechResponse.Failure(SpeechFailure.TimedOut)
            } catch (_: IOException) {
                return CloudSpeechResponse.Failure(SpeechFailure.NetworkUnavailable)
            }
        if (bytes.isEmpty() || bytes.size > MAX_CLOUD_RESPONSE_BYTES) {
            return CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed)
        }
        val decoded =
            try {
                json.decodeFromString<OpenAiTranscriptPayload>(bytes.decodeToString())
            } catch (_: Exception) {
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

        internal fun defaultClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                .proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES)
                .cache(null)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(90, TimeUnit.SECONDS)
                .build()
    }
}
