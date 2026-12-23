package com.kladde.app.social

import java.io.Closeable

internal class TextShareConfirmation(
    private val isUnlocked: () -> Boolean,
) : Closeable {
    class Request

    private var closed = false
    private var reading: Request? = null
    private var pending: EntrySharePreview.TextOnly? = null

    @Synchronized
    fun request(): Request? {
        if (closed || !isUnlocked()) return null
        clearPending()
        return Request().also { reading = it }
    }

    @Synchronized
    fun present(
        request: Request,
        text: String?,
    ): EntrySharePreview.TextOnly? {
        if (reading !== request) return null
        reading = null
        if (closed || !isUnlocked()) return null
        return text
            ?.takeIf { it.length <= MAX_TEXT_UNITS && it.isNotBlank() }
            ?.let { EntrySharePreview.TextOnly(it) }
            .also { pending = it }
    }

    @Synchronized
    fun cancel(preview: EntrySharePreview) {
        if (pending === preview) clearPending()
    }

    @Synchronized
    fun consume(preview: EntrySharePreview): String? {
        val current = pending?.takeIf { it === preview } ?: return null
        val body = current.text
        clearPending()
        return body.takeIf { !closed && isUnlocked() }
    }

    @Synchronized
    override fun close() {
        closed = true
        reading = null
        clearPending()
    }

    private fun clearPending() {
        pending?.clear()
        pending = null
    }

    private companion object {
        const val MAX_TEXT_UNITS = 64 * 1024
    }
}
