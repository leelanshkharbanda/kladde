package com.kladde.app.maps

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal sealed interface TileResult {
    data class Ready(
        val bitmap: ImageBitmap,
    ) : TileResult

    data object Unavailable : TileResult
}

internal fun interface MapTileTransport {
    suspend fun fetch(key: TileKey): ByteArray?
}

/**
 * Tile endpoint policy for the optional Compose [Canvas] raster tile renderer.
 *
 * Architecture note: `docs/architecture.md` suggests starting with MapLibre for vector tiles.
 * This build renders raster PNG tiles with existing Android/Compose APIs (`OkHttp` +
 * `BitmapFactory` + `Canvas.drawImage`) so it adds no native SDK dependency and keeps every tile
 * request strictly consent-gated with zero ambient disk cache or prefetch.
 *
 * Provider: OpenStreetMap Standard Tile Layer (`tile.openstreetmap.org`).
 * Terms/attribution: https://operations.osmfoundation.org/policies/tiles/
 */
internal object MapTilePolicy {
    const val HOST = "tile.openstreetmap.org"
    const val ATTRIBUTION = "© OpenStreetMap contributors"
    const val POLICY_URL = "https://operations.osmfoundation.org/policies/tiles/"
    const val USER_AGENT = "Kladde/0.1 (local journal; Android)"
    const val MAX_TILE_BYTES = 512 * 1024
    private val imageTypes = setOf("image/png", "image/jpeg", "image/webp")

    fun tileUrl(key: TileKey): HttpUrl? {
        if (key.z !in 0..19) return null
        val limit = 1 shl key.z
        if (key.x !in 0 until limit || key.y !in 0 until limit) return null
        return HttpUrl
            .Builder()
            .scheme("https")
            .host(HOST)
            .addPathSegment(key.z.toString())
            .addPathSegment(key.x.toString())
            .addPathSegment("${key.y}.png")
            .build()
    }

    fun isAllowedMime(mime: String?): Boolean = mime != null && mime.lowercase() in imageTypes
}

private class AndroidMapTileTransport : MapTileTransport {
    private val client =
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
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

    override suspend fun fetch(key: TileKey): ByteArray? {
        val url = MapTilePolicy.tileUrl(key) ?: return null
        return suspendCancellableCoroutine { continuation ->
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", "image/png, image/webp, image/jpeg")
                    .header("User-Agent", MapTilePolicy.USER_AGENT)
                    .get()
                    .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        val bytes =
                            try {
                                response.use { incoming ->
                                    if (!incoming.isSuccessful) return@use null
                                    val body = incoming.body ?: return@use null
                                    val type = body.contentType() ?: return@use null
                                    val mime = "${type.type}/${type.subtype}"
                                    if (!MapTilePolicy.isAllowedMime(mime)) return@use null
                                    if (body.contentLength() > MapTilePolicy.MAX_TILE_BYTES) return@use null
                                    val payload = body.byteStream().readNBytes(MapTilePolicy.MAX_TILE_BYTES + 1)
                                    payload.takeIf { it.isNotEmpty() && it.size <= MapTilePolicy.MAX_TILE_BYTES }
                                }
                            } catch (_: IOException) {
                                null
                            }
                        if (continuation.isActive) continuation.resume(bytes)
                    }
                },
            )
        }
    }
}

internal fun decodeTileBitmap(bytes: ByteArray): ImageBitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

/**
 * Consent-gated map tile loader for [JournalSource.MAPS].
 * Clears its disposable in-memory tile cache immediately when consent is revoked or closed.
 */
internal class MapTileSession(
    private val consent: SourceConsentGate,
    private val transport: MapTileTransport = AndroidMapTileTransport(),
    private val decode: (ByteArray) -> ImageBitmap? = ::decodeTileBitmap,
    private val maxCachedTiles: Int = 64,
) : Closeable {
    private val cacheLock = Any()
    private val cache =
        object : LinkedHashMap<TileKey, ImageBitmap>(maxCachedTiles, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, ImageBitmap>?): Boolean = size > maxCachedTiles
        }
    private val _cacheGeneration = MutableStateFlow(0L)
    val cacheGeneration: StateFlow<Long> = _cacheGeneration.asStateFlow()
    val status: Flow<SourceStatus> = consent.observe(JournalSource.MAPS)

    private val invalidation =
        consent.onInvalidate(JournalSource.MAPS) {
            clearCache()
        }

    fun currentStatus(): SourceStatus = consent.status(JournalSource.MAPS)

    fun cachedTile(key: TileKey): ImageBitmap? {
        if (consent.status(JournalSource.MAPS).access != SourceAccess.READY) return null
        return synchronized(cacheLock) { cache[key] }
    }

    fun cachedTileCount(): Int = synchronized(cacheLock) { cache.size }

    suspend fun loadTile(key: TileKey): TileResult {
        if (consent.status(JournalSource.MAPS).access != SourceAccess.READY) {
            return TileResult.Unavailable
        }
        synchronized(cacheLock) { cache[key] }?.let { return TileResult.Ready(it) }

        var published: TileResult = TileResult.Unavailable
        val ok =
            consent.read(
                source = JournalSource.MAPS,
                load = {
                    try {
                        val bytes = transport.fetch(key) ?: return@read TileResult.Unavailable
                        withContext(Dispatchers.Default) { decode(bytes) }?.let { TileResult.Ready(it) } ?: TileResult.Unavailable
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        TileResult.Unavailable
                    }
                },
                publish = { result ->
                    if (result is TileResult.Ready) {
                        synchronized(cacheLock) { cache[key] = result.bitmap }
                    }
                    published = result
                },
            )
        return if (ok) published else TileResult.Unavailable
    }

    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
        _cacheGeneration.value++
    }

    override fun close() {
        invalidation.close()
        clearCache()
    }
}
