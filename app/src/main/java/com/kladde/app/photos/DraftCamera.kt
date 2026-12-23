package com.kladde.app.photos

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** Separately registered so the camera cannot reach the share provider or the vault. */
class CameraCaptureProvider : FileProvider()

internal class DraftCameraOutput private constructor(
    private val context: Context,
    private val file: File,
    private val uri: Uri,
) {
    fun intent(): Intent =
        Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            clipData = ClipData.newRawUri("camera output", uri)
            addFlags(GRANT_FLAGS)
        }

    fun takeImage(accepted: Boolean): InputStream? {
        context.revokeUriPermission(uri, GRANT_FLAGS)
        return takeCameraOutput(file, accepted)
    }

    fun discard() {
        takeImage(accepted = false)
    }

    companion object {
        private const val FOLDER = "camera-capture"
        private const val PREFIX = "capture-"
        private const val SUFFIX = ".jpg"
        private const val GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        @Throws(IOException::class)
        fun create(context: Context): DraftCameraOutput {
            val app = context.applicationContext
            val folder = File(app.cacheDir, FOLDER)
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Camera output folder unavailable")
            val file = File.createTempFile(PREFIX, SUFFIX, folder)
            return DraftCameraOutput(app, file, uri(app, file))
        }

        fun cleanAbandoned(context: Context) {
            File(context.cacheDir, FOLDER)
                .listFiles { file ->
                    file.isFile && file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)
                }?.forEach { file ->
                    DraftCameraOutput(context, file, uri(context, file)).discard()
                }
        }

        private fun uri(
            context: Context,
            file: File,
        ): Uri = FileProvider.getUriForFile(context, "${context.packageName}.camera-capture", file)
    }
}

/** Only the read-only descriptor survives normal return while waiting for re-authentication. */
internal fun takeCameraOutput(
    file: File,
    accepted: Boolean,
): InputStream? {
    val input =
        if (accepted) {
            try {
                FileInputStream(file)
            } catch (_: IOException) {
                null
            }
        } else {
            null
        }
    if (file.delete() || !file.exists()) return input
    input?.let(::closeCameraInput)
    return null
}

internal fun closeCameraInput(input: InputStream) {
    try {
        input.close()
    } catch (_: IOException) {
        // Nothing remains addressable through the revoked URI.
    }
}
