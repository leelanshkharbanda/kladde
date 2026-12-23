package com.kladde.app.export

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal sealed interface ExportDocumentResult {
    data class Written(
        val entries: Int,
    ) : ExportDocumentResult

    data object Cancelled : ExportDocumentResult

    data object Empty : ExportDocumentResult

    data object NeedsNewPreview : ExportDocumentResult

    data class Failed(
        val documentMayBeIncomplete: Boolean,
    ) : ExportDocumentResult
}

internal class ReadableExportDocuments(
    private val repository: RoomReadableExport,
    private val resolver: ContentResolver,
) {
    suspend fun preview(selection: ExportSelection): VaultExportApproval =
        withContext(Dispatchers.IO) {
            repository.preview(selection)
        }

    suspend fun displayName(destination: Uri): String? =
        withContext(Dispatchers.IO) {
            if (destination.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
            try {
                resolver.query(destination, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0)?.take(160) else null
                }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    companion object {
        val createDocument = ActivityResultContracts.CreateDocument("application/zip")

        fun suggestedName(approval: ExportApproval): String =
            with(approval.preview.selection.dates) {
                "Kladde-$first-to-$last.zip"
            }
    }

    /** Pass only the result of this route's CreateDocument request, after explicit plaintext confirmation. */
    suspend fun writeConfirmed(
        approval: VaultExportApproval,
        destination: Uri?,
    ): ExportDocumentResult {
        if (destination == null) return ExportDocumentResult.Cancelled
        if (destination.scheme != ContentResolver.SCHEME_CONTENT) return ExportDocumentResult.Failed(false)
        return withContext(Dispatchers.IO) {
            var destinationOpened = false
            try {
                when (
                    val result =
                        repository.confirm(approval) {
                            val stream =
                                resolver.openOutputStream(destination, "wt")
                                    ?: throw IOException("Unable to open the selected export document.")
                            destinationOpened = true
                            stream
                        }
                ) {
                    is ConfirmedExport.Written -> ExportDocumentResult.Written(result.entries)
                    ConfirmedExport.Empty -> ExportDocumentResult.Empty
                    ConfirmedExport.SelectionChanged -> ExportDocumentResult.NeedsNewPreview
                }
            } catch (_: IOException) {
                ExportDocumentResult.Failed(destinationOpened)
            } catch (_: SecurityException) {
                ExportDocumentResult.Failed(destinationOpened)
            } catch (_: IllegalArgumentException) {
                ExportDocumentResult.Failed(destinationOpened)
            }
        }
    }
}
