package dev.qlipbod.app.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps the sync daemon alive (plan §8/§13). Copies drive the daemon automatically: a native
 * clipboard listener while the app is focused, and [ClipboardCopyAccessibilityService]'s focus
 * probe for copies in other apps. Received clips are applied by the core engine; no send action.
 */
class SyncService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                QlipbodRuntime.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        ensureChannel()
        // connectedDevice, not dataSync: Android 15 force-stops dataSync services after about six hours, while a LAN
        // peer link is exactly what connectedDevice is for. CHANGE_WIFI_MULTICAST_STATE (manifest) is its prerequisite.
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Starting sync…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (!Requirements.allMet(this)) {
            // Half-granted, the app would look active while missing copies or being put to sleep: refuse instead.
            AppLog.w("service:refused", "required permissions are missing; open the app to finish setup")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        QlipbodRuntime.start(this) {
            val n = notification(statusLine())
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, n)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        QlipbodRuntime.stop()
        super.onDestroy()
    }

    private fun statusLine(): String {
        val s = QlipbodRuntime.snapshot()
        return when {
            !s.running && s.error != null -> "Error: ${s.error}"
            s.running -> "Listening :${s.port} • peers ${s.connections.size} • ${if (s.paused) "paused" else "active"}"
            else -> s.status
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val sendNow = PendingIntent.getActivity(
            this, 2, ClipboardProbeActivity.sendNowIntent(this, "notification"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Qlipbod sync")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_send, "Send clipboard", sendNow)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Qlipbod sync", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    companion object {
        private const val CHANNEL = "qlipbod-sync"
        private const val NOTIF_ID = 4343
        private const val ACTION_STOP = "dev.qlipbod.app.android.STOP"

        fun start(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SyncService::class.java).setAction(ACTION_STOP))
        }
    }
}
