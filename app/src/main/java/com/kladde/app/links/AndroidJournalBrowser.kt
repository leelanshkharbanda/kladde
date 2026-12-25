package com.kladde.app.links

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

internal fun openJournalBrowser(
    context: Context,
    link: JournalLink,
): Boolean {
    val validated = linkDestination(link.url.toString()) ?: return false
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validated.toString())).addCategory(Intent.CATEGORY_BROWSABLE)
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
