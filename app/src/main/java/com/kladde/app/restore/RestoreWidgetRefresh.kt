package com.kladde.app.restore

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import androidx.glance.appwidget.updateAll
import com.kladde.app.widget.NewEntryTile
import com.kladde.app.widget.RecentEntriesWidget

// K40 publishes protected placeholders only. Do not import old RemoteViews or pending navigation.
internal suspend fun refreshRestoreWidgets(context: Context) {
    RecentEntriesWidget().updateAll(context)
    TileService.requestListeningState(context, ComponentName(context, NewEntryTile::class.java))
}
