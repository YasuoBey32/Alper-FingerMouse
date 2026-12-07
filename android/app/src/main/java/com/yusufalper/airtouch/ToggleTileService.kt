package com.yusufalper.airtouch

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Bildirim cekmecesi kutucugu: hizli ac/kapat. */
class ToggleTileService : TileService() {
    override fun onStartListening() { update() }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (AirBus.running) { CameraService.stop(this); update(false); return }
        // Kamera on plan servisi on plandaki bir ekrandan baslatilmali (Android 14+)
        val i = Intent(this, MainActivity::class.java).putExtra("toggle", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(PendingIntent.getActivity(this, 3, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }

    private fun update(running: Boolean = AirBus.running) {
        qsTile?.apply { state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() }
    }
}
