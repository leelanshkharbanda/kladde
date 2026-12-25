package com.kladde.app.backup

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Debug-androidTest-only synthetic SAF DocumentsProvider for exercising real
 * [AndroidBackupDocument] checks (`isDocumentUri`, empty check, write, reopen,
 * post-write revocation, and explicit deleteDocument cleanup).
 */
class SyntheticBackupDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols =
            projection ?: arrayOf(
                DocumentsContract.Root.COLUMN_ROOT_ID,
                DocumentsContract.Root.COLUMN_DOCUMENT_ID,
                DocumentsContract.Root.COLUMN_TITLE,
                DocumentsContract.Root.COLUMN_FLAGS,
            )
        return MatrixCursor(cols).apply {
            newRow().apply {
                add(DocumentsContract.Root.COLUMN_ROOT_ID, ROOT_ID)
                add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
                add(DocumentsContract.Root.COLUMN_TITLE, "Synthetic Backup")
                add(DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.FLAG_SUPPORTS_CREATE)
            }
        }
    }

    override fun queryDocument(
        documentId: String,
        projection: Array<out String>?,
    ): Cursor {
        val file = docFile(documentId)
        val cols =
            projection ?: arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_FLAGS,
            )
        return MatrixCursor(cols).apply {
            newRow().apply {
                cols.forEach { col ->
                    when (col) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> {
                            add(col, documentId)
                        }

                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> {
                            add(col, file.name)
                        }

                        DocumentsContract.Document.COLUMN_MIME_TYPE -> {
                            add(
                                col,
                                if (documentId == ROOT_DOC_ID) {
                                    DocumentsContract.Document.MIME_TYPE_DIR
                                } else {
                                    "application/pgp-encrypted"
                                },
                            )
                        }

                        DocumentsContract.Document.COLUMN_SIZE -> {
                            add(col, file.length())
                        }

                        DocumentsContract.Document.COLUMN_FLAGS -> {
                            add(
                                col,
                                DocumentsContract.Document.FLAG_SUPPORTS_WRITE or DocumentsContract.Document.FLAG_SUPPORTS_DELETE,
                            )
                        }

                        else -> {
                            add(col, null)
                        }
                    }
                }
            }
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (documentId in revokedOnRead && "r" in mode && "w" !in mode) {
            throw SecurityException("Synthetic SAF access revoked after write")
        }
        val file = docFile(documentId)
        val parsed = ParcelFileDescriptor.parseMode(mode)
        if ("w" in mode) file.parentFile?.mkdirs()
        return ParcelFileDescriptor.open(file, parsed)
    }

    override fun deleteDocument(documentId: String) {
        deletedIds += documentId
        val file = docFile(documentId)
        if (!file.delete() && file.exists()) throw FileNotFoundException("Unable to delete $documentId")
    }

    private fun docFile(documentId: String): File {
        require(documentId.isNotBlank() && '/' !in documentId && ".." !in documentId)
        val ctx = checkNotNull(context)
        val dir = File(ctx.noBackupFilesDir, "k42-saf-provider").apply { mkdirs() }
        return File(dir, documentId)
    }

    companion object {
        const val AUTHORITY = "com.kladde.app.backup.testprovider"
        private const val ROOT_ID = "k42-root"
        private const val ROOT_DOC_ID = "root"
        private val revokedOnRead = mutableSetOf<String>()
        private val deletedIds = mutableSetOf<String>()

        fun uriFor(docId: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, docId)

        fun fileFor(
            context: android.content.Context,
            docId: String,
        ): File {
            val dir = File(context.noBackupFilesDir, "k42-saf-provider").apply { mkdirs() }
            return File(dir, docId)
        }

        fun revokeRead(docId: String) {
            revokedOnRead += docId
        }

        fun clearState() {
            revokedOnRead.clear()
            deletedIds.clear()
        }

        fun wasDeleted(docId: String): Boolean = docId in deletedIds

        /** Wraps [base] so in-process tests exercise real [DocumentsContract] calls without system picker grants. */
        fun wrappedContext(base: Context): Context {
            val provider = SyntheticBackupDocumentsProvider()
            val info =
                ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
                }
            provider.attachInfo(base, info)
            val resolver = ContentResolver.wrap(provider)
            return object : ContextWrapper(base) {
                override fun getContentResolver(): ContentResolver = resolver
            }
        }
    }
}
