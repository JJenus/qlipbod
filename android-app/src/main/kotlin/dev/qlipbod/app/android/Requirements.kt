package dev.qlipbod.app.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat

/**
 * What the app needs before it may run at all. Qlipbod is a background service that reads your clipboard; half-granted, it
 * would look active while silently missing copies or being put to sleep, which is worse than refusing. The main screen shows
 * the setup screen until every item is allowed, the service refuses to start without them, and a reboot does not start it.
 *
 * Debug builds can skip the gate with `--ez skip_gate true` so the emulator test can drive everything else.
 */
object Requirements {
    enum class Id { NOTIFICATIONS, COPY_LISTENING, BATTERY }

    data class Item(val id: Id, val title: String, val why: String, val granted: Boolean)

    @Volatile var debugBypass: Boolean = false

    fun items(context: Context): List<Item> {
        val app = context.applicationContext
        val bypass = debugBypass && isDebuggable(app)
        return listOf(
            Item(
                Id.NOTIFICATIONS,
                "Notifications",
                "Shows the sync status with Stop and Send actions. Android requires a visible notification for an app that runs in the background.",
                bypass || notificationsAllowed(app),
            ),
            Item(
                Id.COPY_LISTENING,
                "Copy listening (accessibility service)",
                "Lets Qlipbod notice when you copy in other apps. It listens for copy actions only. If the switch is greyed out, open App info, tap the three dots and choose Allow restricted settings.",
                bypass || ClipboardCopyAccessibilityService.isEnabled(app),
            ),
            Item(
                Id.BATTERY,
                "Run in the background",
                "Stops Android from putting Qlipbod to sleep while the screen is off, which would silently stop syncing.",
                bypass || QlipbodRuntime.isBatteryExempt(app),
            ),
        )
    }

    fun missing(context: Context): List<Item> = items(context).filter { !it.granted }

    fun allMet(context: Context): Boolean = missing(context).isEmpty()

    private fun notificationsAllowed(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }.getOrDefault(false)

    private fun isDebuggable(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
}
