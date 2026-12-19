package com.shanchi.assistant.service

import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.shanchi.assistant.core.permissions.PermissionHelper

class AssistantTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            PermissionHelper.openOverlaySettings(this)
            return
        }
        if (FloatingOverlayService.isRunning.value) {
            FloatingOverlayService.stop(this)
        } else {
            FloatingOverlayService.start(this)
        }
        updateTileState()
    }

    private fun updateTileState() {
        qsTile?.apply {
            state = if (FloatingOverlayService.isRunning.value) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
            label = "Shanchi"
            updateTile()
        }
    }
}
