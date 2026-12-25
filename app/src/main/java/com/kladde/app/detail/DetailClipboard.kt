package com.kladde.app.detail

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.TransactionTooLargeException
import com.kladde.app.R

internal fun sensitiveEntryClip(
    label: String,
    text: String,
): ClipData =
    ClipData.newPlainText(label, text).apply {
        description.extras =
            PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
    }

internal fun copyEntryText(
    context: Context,
    text: String,
): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val label = context.getString(R.string.detail_clipboard_label)
    return tryClipboardWrite { clipboard.setPrimaryClip(sensitiveEntryClip(label, text)) }
}

internal fun tryClipboardWrite(write: () -> Unit): Boolean =
    try {
        write()
        true
    } catch (_: TransactionTooLargeException) {
        false
    } catch (_: RuntimeException) {
        false
    }
