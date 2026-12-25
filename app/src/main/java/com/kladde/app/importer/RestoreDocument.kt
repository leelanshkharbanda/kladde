package com.kladde.app.importer

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.IOException
import java.io.InputStream

internal fun restoreDocumentIntent() =
    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
        type = "*/*"
    }

internal class RestoreDocument private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
) {
    fun open(): InputStream = resolver.openInputStream(uri) ?: throw IOException("Backup document is unavailable")

    companion object {
        fun fromPicker(
            context: Context,
            uri: Uri?,
        ): RestoreDocument? {
            if (uri?.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return null
            return RestoreDocument(context.contentResolver, uri)
        }
    }
}
