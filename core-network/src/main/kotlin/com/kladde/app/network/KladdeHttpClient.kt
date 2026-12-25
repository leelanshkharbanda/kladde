package com.kladde.app.network

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.NetworkConsentPolicy
import com.kladde.app.links.PublicPreviewDns
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class GuardedGetRequest(
    val source: JournalSource,
    val url: WebUrl,
    val headers: Map<String, String> = emptyMap(),
    val allowedMime: Set<String>? = null,
    val maxBytes: Int,
    val connectTimeoutSec: Long = 4,
    val readTimeoutSec: Long = 4,
    val callTimeoutSec: Long = 6,
    val publicDnsOnly: Boolean = false,
)

data class MultipartFilePart(
    val fieldName: String,
    val filename: String,
    val mimeType: String,
    val bytes: ByteArray,
)

data class GuardedMultipartRequest(
    val source: JournalSource,
    val url: WebUrl,
    val headers: Map<String, String> = emptyMap(),
    val fields: Map<String, String> = emptyMap(),
    val filePart: MultipartFilePart,
    val maxBytes: Int,
    val connectTimeoutSec: Long = 10,
    val writeTimeoutSec: Long = 30,
    val readTimeoutSec: Long = 60,
    val callTimeoutSec: Long = 90,
)

enum class HttpTransportErrorKind {
    CANCELLED,
    OFFLINE,
    TIMEOUT,
    IO,
    POLICY_REJECTED,
}

data class GuardedHttpResponse(
    val code: Int,
    val location: String? = null,
    val mime: String? = null,
    val charset: String? = null,
    val bytes: ByteArray? = null,
    val error: HttpTransportErrorKind? = null,
)

interface KladdeHttpTransport {
    suspend fun get(request: GuardedGetRequest): GuardedHttpResponse

    suspend fun postMultipart(request: GuardedMultipartRequest): GuardedHttpResponse
}

/**
 * Single privacy-hardened HTTP boundary for Kladde.
 *
 * `okhttp3` is confined to `:core-network` (`implementation(libs.okhttp)`), so `:app` cannot
 * construct or import `OkHttpClient` directly. Every request is checked against HTTPS-only and
 * [NetworkConsentPolicy], uses zero cookies/cache/proxy/redirects/retries, and guards every
 * coroutine resume with `continuation.isActive`.
 */
class KladdeHttpClient : KladdeHttpTransport {
    private val baseClient: OkHttpClient =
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
            .build()

    private val publicDnsClient: OkHttpClient =
        baseClient
            .newBuilder()
            .dns(
                object : Dns {
                    private val publicDns = PublicPreviewDns()

                    override fun lookup(hostname: String) = publicDns.lookup(hostname)
                },
            ).build()

    fun validatePolicy(
        source: JournalSource,
        url: WebUrl,
    ): String? {
        if (!url.isHttps) return "Cleartext HTTP is forbidden"
        if (!NetworkConsentPolicy.isHostAllowed(source, url.host)) {
            return "Host '${url.host}' is not authorized for consent key '${source.setting}'"
        }
        return null
    }

    override suspend fun get(request: GuardedGetRequest): GuardedHttpResponse {
        if (validatePolicy(request.source, request.url) != null) {
            return GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.POLICY_REJECTED)
        }
        val httpRequest =
            Request
                .Builder()
                .url(request.url.delegate)
                .apply { request.headers.forEach { (k, v) -> header(k, v) } }
                .get()
                .build()
        val client =
            (if (request.publicDnsOnly) publicDnsClient else baseClient)
                .newBuilder()
                .connectTimeout(request.connectTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(request.readTimeoutSec, TimeUnit.SECONDS)
                .callTimeout(request.callTimeoutSec, TimeUnit.SECONDS)
                .build()
        return execute(client, httpRequest, request.allowedMime, request.maxBytes)
    }

    override suspend fun postMultipart(request: GuardedMultipartRequest): GuardedHttpResponse {
        if (validatePolicy(request.source, request.url) != null) {
            return GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.POLICY_REJECTED)
        }
        val bodyBuilder =
            MultipartBody
                .Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    name = request.filePart.fieldName,
                    filename = request.filePart.filename,
                    body = request.filePart.bytes.toRequestBody(request.filePart.mimeType.toMediaType()),
                )
        request.fields.forEach { (name, value) -> bodyBuilder.addFormDataPart(name, value) }

        val httpRequest =
            Request
                .Builder()
                .url(request.url.delegate)
                .apply { request.headers.forEach { (k, v) -> header(k, v) } }
                .post(bodyBuilder.build())
                .build()
        val client =
            baseClient
                .newBuilder()
                .connectTimeout(request.connectTimeoutSec, TimeUnit.SECONDS)
                .writeTimeout(request.writeTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(request.readTimeoutSec, TimeUnit.SECONDS)
                .callTimeout(request.callTimeoutSec, TimeUnit.SECONDS)
                .build()
        return execute(client, httpRequest, allowedMime = null, maxBytes = request.maxBytes)
    }

    private suspend fun execute(
        client: OkHttpClient,
        httpRequest: Request,
        allowedMime: Set<String>?,
        maxBytes: Int,
    ): GuardedHttpResponse =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(httpRequest)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (!continuation.isActive) return
                        val kind =
                            when {
                                call.isCanceled() -> {
                                    HttpTransportErrorKind.CANCELLED
                                }

                                e is SocketTimeoutException || e is InterruptedIOException -> {
                                    HttpTransportErrorKind.TIMEOUT
                                }

                                e is UnknownHostException || e is ConnectException || e is NoRouteToHostException -> {
                                    HttpTransportErrorKind.OFFLINE
                                }

                                else -> {
                                    HttpTransportErrorKind.IO
                                }
                            }
                        continuation.resume(GuardedHttpResponse(code = 0, error = kind))
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (!continuation.isActive) {
                            response.close()
                            return
                        }
                        val parsed =
                            try {
                                response.use { incoming ->
                                    val location = incoming.header("Location")
                                    if (!incoming.isSuccessful) {
                                        GuardedHttpResponse(code = incoming.code, location = location)
                                    } else {
                                        val body = incoming.body ?: return@use GuardedHttpResponse(code = incoming.code)
                                        val type = body.contentType()
                                        val mime = type?.let { "${it.type}/${it.subtype}".lowercase() }
                                        if (allowedMime != null && (mime == null || mime !in allowedMime)) {
                                            return@use GuardedHttpResponse(code = incoming.code, mime = mime)
                                        }
                                        if (body.contentLength() > maxBytes) {
                                            return@use GuardedHttpResponse(code = incoming.code, mime = mime)
                                        }
                                        val payload = body.byteStream().readNBytes(maxBytes + 1)
                                        if (payload.isEmpty() || payload.size > maxBytes) {
                                            GuardedHttpResponse(code = incoming.code, mime = mime)
                                        } else {
                                            GuardedHttpResponse(
                                                code = incoming.code,
                                                location = location,
                                                mime = mime,
                                                charset = type?.charset()?.name(),
                                                bytes = payload,
                                            )
                                        }
                                    }
                                }
                            } catch (_: SocketTimeoutException) {
                                GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.TIMEOUT)
                            } catch (_: InterruptedIOException) {
                                GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.TIMEOUT)
                            } catch (_: IOException) {
                                GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.IO)
                            } catch (_: IllegalArgumentException) {
                                GuardedHttpResponse(code = 0, error = HttpTransportErrorKind.IO)
                            }
                        if (continuation.isActive) continuation.resume(parsed)
                    }
                },
            )
        }
}
