package com.kladde.app.media

import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Bounded, thread-safe in-memory LRU cache for decrypted UI bitmaps.
 * Scoped to an open [MediaRepository] / [com.kladde.app.vault.VaultSession] and cleared
 * immediately on lock/close so decrypted bitmaps never outlive the vault session.
 */
@Stable
internal class VaultBitmapCache(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private class Entry(
        val bitmap: ImageBitmap,
        val bytes: Int,
    )

    private val entries = LinkedHashMap<String, Entry>(32, 0.75f, true)
    private var currentBytes = 0
    private var closed = false

    @Synchronized
    fun get(key: String): ImageBitmap? = if (closed) null else entries[key]?.bitmap

    @Synchronized
    fun put(
        key: String,
        bitmap: ImageBitmap,
    ) {
        if (closed) return
        val bytes = estimateBytes(bitmap)
        if (bytes <= 0 || bytes > maxBytes) return
        entries.remove(key)?.let { currentBytes -= it.bytes }
        entries[key] = Entry(bitmap, bytes)
        currentBytes += bytes
        trimToBudget()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        currentBytes = 0
    }

    @Synchronized
    fun close() {
        closed = true
        entries.clear()
        currentBytes = 0
    }

    @Synchronized
    fun sizeBytes(): Int = currentBytes

    @Synchronized
    fun count(): Int = entries.size

    private fun trimToBudget() {
        val iterator = entries.entries.iterator()
        while (currentBytes > maxBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            currentBytes -= eldest.value.bytes
            iterator.remove()
        }
    }

    private fun estimateBytes(bitmap: ImageBitmap): Int {
        val pixels = bitmap.width.toLong() * bitmap.height.toLong()
        val bytes = pixels * 4L
        return bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 12 * 1024 * 1024
    }
}
