package com.kladde.app.widget

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.service.quicksettings.TileService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.MainActivity
import com.kladde.app.navigation.ExternalJournalAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun widgetAndTileActionsTargetTheirOwnAppWithoutPrivatePayloads() {
        val capture = CaptureSurface.NEW_ENTRY.intent(context)
        val recent = CaptureSurface.RECENT_ENTRIES.intent(context)
        assertEquals(ExternalJournalAction.NEW_ENTRY, capture.action)
        assertEquals(ExternalJournalAction.RECENT_ENTRIES, recent.action)
        assertFalse(capture.filterEquals(recent))
        for (intent in listOf(capture, recent)) {
            assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertNull(intent.extras)
            assertNull(intent.clipData)
            assertNull(intent.data)
        }
        assertTrue(CaptureSurface.NEW_ENTRY.pendingIntent(context).isImmutable)
    }

    @Test fun installedShortcutTargetsThisVariantAndOnlyTheSystemCanBindTheTile() {
        val shortcut =
            checkNotNull(context.getSystemService(ShortcutManager::class.java))
                .manifestShortcuts
                .single { it.id == "new_entry" }
        assertTrue(shortcut.isEnabled)
        val action = checkNotNull(shortcut.intent)
        assertEquals(ExternalJournalAction.NEW_ENTRY, action.action)
        assertEquals(ComponentName(context, MainActivity::class.java), action.component)
        assertTrue(action.extras?.isEmpty != false)

        val packages = context.packageManager
        val widget =
            packages.getReceiverInfo(
                ComponentName(context, RecentEntriesWidgetReceiver::class.java),
                PackageManager.ComponentInfoFlags.of(0),
            )
        assertFalse(widget.exported)
        val tile =
            packages.getServiceInfo(
                ComponentName(context, NewEntryTile::class.java),
                PackageManager.ComponentInfoFlags.of(0),
            )
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.permission)
        val quickTile = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        assertEquals(
            NewEntryTile::class.java.name,
            packages.resolveService(quickTile, PackageManager.ResolveInfoFlags.of(0))?.serviceInfo?.name,
        )
    }
}
