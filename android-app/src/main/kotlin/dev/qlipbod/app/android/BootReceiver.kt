package dev.qlipbod.app.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.qlipbod.sync.storage.JsonTrustStorage
import dev.qlipbod.sync.trust.TrustStore
import java.io.File

/**
 * Brings sync back after a reboot or an app update, but only for a phone that has paired with at least one computer, so an
 * app that was merely installed never starts a service on its own. The `connectedDevice` foreground type is not among the
 * types Android 15 refuses to start from a boot receiver.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val paired = runCatching {
            TrustStore(JsonTrustStorage(File(context.filesDir, "qlipbod/trust.json"))).all().isNotEmpty()
        }.getOrDefault(false)
        if (!paired || !Requirements.allMet(context)) return
        runCatching { SyncService.start(context) }
            .onFailure { AppLog.w("boot:start-failed", it.javaClass.simpleName) }
    }
}
