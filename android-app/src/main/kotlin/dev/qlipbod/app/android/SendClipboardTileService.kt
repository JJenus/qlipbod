package dev.qlipbod.app.android

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile "Send clipboard": one tap from anywhere sends what is on the clipboard now. The tile click gives the
 * app a moment of focus through the focus probe, which is the one situation where Android 10+ lets it read the clipboard,
 * so unlike automatic detection it works for every app and every copy method.
 */
class SendClipboardTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "Send clipboard"
            updateTile()
        }
    }

    // The Intent overload is the only one before Android 14; the PendingIntent overload is used from 14 on.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val target = if (Requirements.allMet(this)) {
            ClipboardProbeActivity.sendNowIntent(this, "tile")
        } else {
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 3, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(target)
        }
    }
}
