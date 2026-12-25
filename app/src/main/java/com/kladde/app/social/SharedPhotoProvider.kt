package com.kladde.app.social

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.UUID

internal fun entryPhotoChooser(
    uri: Uri,
    mime: String,
): Intent {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

internal class SharedPhotoGrantRegistry {
    class Grant internal constructor(
        val token: String,
        private val bytes: ByteArray,
        val mime: String,
        val displayName: String,
    ) {
        val size: Long get() = bytes.size.toLong()

        fun copyBytes(): ByteArray = bytes.copyOf()

        internal fun clear() {
            bytes.fill(0)
        }
    }

    private var active: Grant? = null

    @Synchronized
    fun stage(
        bytes: ByteArray,
        mime: String,
    ): Grant? {
        val displayName = displayNameFor(mime) ?: return null
        if (bytes.isEmpty()) return null
        active?.clear()
        val grant = Grant(UUID.randomUUID().toString(), bytes.copyOf(), mime, displayName)
        active = grant
        return grant
    }

    @Synchronized
    fun find(token: String?): Grant? {
        val current = active ?: return null
        if (token == null || current.token != token) return null
        return current
    }

    @Synchronized
    fun revoke(token: String?): Boolean {
        val current = active ?: return false
        if (token == null || current.token != token) return false
        current.clear()
        active = null
        return true
    }

    @Synchronized
    fun clear(): Grant? {
        val previous = active ?: return null
        previous.clear()
        active = null
        return previous
    }

    companion object {
        private val tokenPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun displayNameFor(mime: String): String? =
            when (mime) {
                "image/jpeg" -> "photo.jpg"
                "image/png" -> "photo.png"
                else -> null
            }

        fun extractToken(pathSegments: List<String>?): String? {
            if (pathSegments == null || pathSegments.size != 2 || pathSegments[0] != "photo") return null
            return pathSegments[1].takeIf(tokenPattern::matches)
        }
    }
}

class SharedPhotoProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = resolve(uri)?.mime

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val grant = resolve(uri) ?: return null
        val requested = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val columns = requested.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        val cursor = MatrixCursor(columns.toTypedArray(), 1)
        val row =
            columns.map { column ->
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> grant.displayName
                    OpenableColumns.SIZE -> grant.size
                    else -> null
                }
            }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Only read access is permitted")
        val grant = resolve(uri) ?: throw FileNotFoundException("Shared photo is no longer available")
        val bytes = grant.copyBytes()
        return openPipeHelper(uri, grant.mime, null, bytes) { output, _, _, _, data ->
            val payload = checkNotNull(data)
            try {
                FileOutputStream(output.fileDescriptor).use { it.write(payload) }
            } finally {
                payload.fill(0)
            }
        }
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = throw UnsupportedOperationException("Shared photos are read-only")

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Shared photos are read-only")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Shared photos are read-only")

    private fun resolve(uri: Uri): SharedPhotoGrantRegistry.Grant? {
        val expectedAuthority = context?.let(::authority) ?: return null
        if (uri.scheme != "content" || uri.authority != expectedAuthority) return null
        return registry.find(SharedPhotoGrantRegistry.extractToken(uri.pathSegments))
    }

    internal companion object {
        internal val registry = SharedPhotoGrantRegistry()

        internal fun authority(context: Context): String = "${context.packageName}.share"

        internal fun uriFor(
            context: Context,
            token: String,
        ): Uri =
            Uri
                .Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath("photo")
                .appendPath(token)
                .build()

        internal fun stage(
            context: Context,
            bytes: ByteArray,
            mime: String,
        ): Uri? {
            val previous = registry.clear()
            if (previous != null) {
                context.revokeUriPermission(uriFor(context, previous.token), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val grant = registry.stage(bytes, mime) ?: return null
            return uriFor(context, grant.token)
        }

        internal fun revoke(
            context: Context,
            uri: Uri?,
        ) {
            if (uri == null) return
            val token = SharedPhotoGrantRegistry.extractToken(uri.pathSegments)
            registry.revoke(token)
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        internal fun revokeAll(context: Context) {
            val previous = registry.clear() ?: return
            context.revokeUriPermission(uriFor(context, previous.token), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
