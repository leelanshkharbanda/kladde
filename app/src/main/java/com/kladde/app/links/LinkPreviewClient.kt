package com.kladde.app.links

import androidx.compose.ui.graphics.ImageBitmap
import com.kladde.app.consent.JournalSource
import com.kladde.app.network.GuardedGetRequest
import com.kladde.app.network.KladdeHttpClient
import com.kladde.app.network.KladdeHttpTransport
import com.kladde.app.network.WebUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup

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
        url: WebUrl,
        allowedMime: Set<String>,
        limit: Int,
    ): PreviewResponse?
}

private class AndroidPreviewTransport(
    private val http: KladdeHttpTransport = KladdeHttpClient(),
) : PreviewTransport {
    override suspend fun get(
        url: WebUrl,
        allowedMime: Set<String>,
        limit: Int,
    ): PreviewResponse? {
        val response =
            http.get(
                GuardedGetRequest(
                    source = JournalSource.LINK_PREVIEWS,
                    url = url,
                    headers =
                        mapOf(
                            "Accept" to allowedMime.joinToString(", "),
                            "Accept-Encoding" to "identity",
                            "User-Agent" to "KladdePreview/1.0",
                        ),
                    allowedMime = allowedMime,
                    maxBytes = limit,
                    connectTimeoutSec = 3,
                    readTimeoutSec = 3,
                    callTimeoutSec = 5,
                    publicDnsOnly = true,
                ),
            )
        if (response.error != null) return null
        return PreviewResponse(
            code = response.code,
            location = response.location,
            mime = response.mime,
            charset = response.charset,
            bytes = response.bytes,
        )
    }
}

internal class LinkPreviewClient(
    private val transport: PreviewTransport = AndroidPreviewTransport(),
    private val decodeImage: (ByteArray) -> ImageBitmap? = ::decodePreviewImage,
    private val budgetMs: Long = 5_000,
) {
    suspend fun fetch(url: WebUrl): LinkPreviewResult =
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
        source: WebUrl,
        types: Set<String>,
        maxBytes: Int,
    ): Pair<WebUrl, PreviewResponse>? {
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
