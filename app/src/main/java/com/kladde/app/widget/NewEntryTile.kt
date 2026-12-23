package com.kladde.app.widget

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class NewEntryTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::openComposer) else openComposer()
    }

    private fun openComposer() = startActivityAndCollapse(CaptureSurface.NEW_ENTRY.pendingIntent(this))
}
