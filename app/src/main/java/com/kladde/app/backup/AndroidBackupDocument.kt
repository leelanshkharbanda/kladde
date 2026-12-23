package com.kladde.app.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

internal fun newBackupDocumentIntent(day: LocalDate): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
        type = "application/pgp-encrypted"
        putExtra(Intent.EXTRA_TITLE, "Kladde-backup-$day.pgp")
    }

internal class AndroidBackupDocument private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : NewBackupDocument {
    private val consumed = AtomicBoolean(false)
    private var confirmedNew = false

    override fun openNewOutput(): OutputStream {
        check(consumed.compareAndSet(false, true))
        // ACTION_CREATE_DOCUMENT names a fresh file; decline unexpectedly non-empty provider results.
        reopenInput().use { if (it.read() != -1) throw IOException("Choose a new backup document") }
        confirmedNew = true
        return resolver.openOutputStream(uri, "w") ?: throw IOException("Document is not writable")
    }

    override fun reopenInput(): InputStream = resolver.openInputStream(uri) ?: throw IOException("Document is not readable")

    fun displayName(): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) {
                null
            } else {
                cursor
                    .getString(0)
                    .take(180)
                    .map { if (it.isISOControl()) ' ' else it }
                    .joinToString("")
                    .trim()
                    .ifEmpty { null }
            }
        }

    fun removeIncomplete(): Boolean = confirmedNew && DocumentsContract.deleteDocument(resolver, uri)

    companion object {
        fun fromCreatedDocument(
            context: Context,
            uri: Uri?,
        ): AndroidBackupDocument? {
            if (uri?.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isDocumentUri(context, uri)) return null
            return AndroidBackupDocument(context.contentResolver, uri)
        }
    }
}
