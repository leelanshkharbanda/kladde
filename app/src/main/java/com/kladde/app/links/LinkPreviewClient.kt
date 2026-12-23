package com.kladde.app.links

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal data class PreviewCard(
    val title: String,
    val description: String?,
    val thumbnail: ImageBitmap?,
)

internal sealed interface LinkPreviewResult {
    data object Unavailable : LinkPreviewResult

    data class Ready(
        val card: PreviewCard,
    ) : LinkPreviewResult
}

internal data class PreviewResponse(
    val code: Int,
    val location: String? = null,
    val mime: String? = null,
    val charset: String? = null,
    val bytes: ByteArray? = null,
)

internal fun interface PreviewTransport {
    suspend fun get(
        url: HttpUrl,
        allowedMime: Set<String>,
        limit: Int,
    ): PreviewResponse?
}

private class AndroidPreviewTransport : PreviewTransport {
    private val client =
        OkHttpClient
            .Builder()
            .dns(PublicPreviewDns())
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

    override suspend fun get(
        url: HttpUrl,
        allowedMime: Set<String>,
        limit: Int,
    ): PreviewResponse? =
        suspendCancellableCoroutine { continuation ->
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", allowedMime.joinToString(", "))
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "KladdePreview/1.0")
                    .get()
                    .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) = continuation.resume(null)

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        val result =
                            try {
                                response.use { incoming ->
                                    if (!incoming.isSuccessful) {
                                        PreviewResponse(incoming.code, incoming.header("Location"))
                                    } else {
                                        val body = incoming.body ?: return@use null
                                        val type = body.contentType() ?: return@use null
                                        val mime = "${type.type}/${type.subtype}"
                                        if (mime !in allowedMime || body.contentLength() > limit) return@use null
                                        val bytes = body.byteStream().readNBytes(limit + 1)
                                        if (bytes.isEmpty() || bytes.size > limit) return@use null
                                        PreviewResponse(
                                            incoming.code,
                                            mime = mime,
                                            charset = type.charset()?.name(),
                                            bytes = bytes,
                                        )
                                    }
                                }
                            } catch (_: IOException) {
                                null
                            } catch (_: IllegalArgumentException) {
                                null
                            }
                        continuation.resume(result)
                    }
                },
            )
        }
}

internal class LinkPreviewClient(
    private val transport: PreviewTransport = AndroidPreviewTransport(),
    private val decodeImage: (ByteArray) -> ImageBitmap? = ::decodePreviewImage,
    private val budgetMs: Long = 5_000,
) {
    suspend fun fetch(url: HttpUrl): LinkPreviewResult =
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(budgetMs) {
                val destination = previewDestination(url) ?: return@withTimeoutOrNull LinkPreviewResult.Unavailable
                val (page, payload) =
                    download(destination, htmlTypes, MAX_HTML_BYTES)
                        ?: return@withTimeoutOrNull LinkPreviewResult.Unavailable
                val bytes = payload.bytes ?: return@withTimeoutOrNull LinkPreviewResult.Unavailable
                val doc = Jsoup.parse(bytes.inputStream(), payload.charset, page.toString())
                val title =
                    doc.selectFirst("meta[property=og:title]")?.attr("content").previewText(140)
                        ?: doc.title().previewText(140)
                        ?: return@withTimeoutOrNull LinkPreviewResult.Unavailable
                val detail =
                    doc
                        .selectFirst("meta[property=og:description], meta[name=description]")
                        ?.attr("content")
                        .previewText(240)
                val image =
                    doc
                        .selectFirst("meta[property=og:image]")
                        ?.attr("content")
                        ?.takeIf { it.isNotBlank() }
                        ?.let(page::resolve)
                        ?.let(::previewDestination)
                        ?.takeIf { samePreviewSite(page, it) }
                        ?.let { allowed ->
                            download(allowed, imageTypes, MAX_IMAGE_BYTES)?.second?.bytes?.let(decodeImage)
                        }
                LinkPreviewResult.Ready(PreviewCard(title, detail, image))
            } ?: LinkPreviewResult.Unavailable
        }

    private suspend fun download(
        source: HttpUrl,
        types: Set<String>,
        maxBytes: Int,
    ): Pair<HttpUrl, PreviewResponse>? {
        var url = source
        repeat(MAX_REDIRECTS + 1) { step ->
            currentCoroutineContext().ensureActive()
            val response = transport.get(url, types, maxBytes) ?: return null
            if (response.code in 200..299) {
                return (url to response).takeIf {
                    response.mime in types && response.bytes?.size?.let { size -> size in 1..maxBytes } == true
                }
            }
            if (step == MAX_REDIRECTS || response.code !in redirects) return null
            val next = response.location?.let(url::resolve)?.let(::previewDestination) ?: return null
            if (!samePreviewSite(source, next)) return null
            url = next
        }
        return null
    }

    private fun String?.previewText(limit: Int): String? =
        this?.let {
            it
                .filterNot { char -> char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt() }
                .trim()
                .take(limit)
                .takeIf(String::isNotBlank)
        }

    private companion object {
        const val MAX_REDIRECTS = 3
        const val MAX_HTML_BYTES = 512 * 1024
        const val MAX_IMAGE_BYTES = 256 * 1024
        val redirects = setOf(301, 302, 303, 307, 308)
        val htmlTypes = setOf("text/html", "application/xhtml+xml")
        val imageTypes = setOf("image/jpeg", "image/png", "image/webp")
    }
}
