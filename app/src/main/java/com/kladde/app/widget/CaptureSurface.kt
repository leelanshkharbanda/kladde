package com.kladde.app.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.kladde.app.MainActivity
import com.kladde.app.navigation.ExternalJournalAction

internal enum class CaptureSurface(
    private val action: String,
) {
    NEW_ENTRY(ExternalJournalAction.NEW_ENTRY),
    RECENT_ENTRIES(ExternalJournalAction.RECENT_ENTRIES),
    ;

    fun intent(context: Context) =
        Intent(context, MainActivity::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, intent(context), PendingIntent.FLAG_IMMUTABLE)
}
