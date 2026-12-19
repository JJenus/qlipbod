package dev.qlipbod.app.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.qlipbod.sync.pairing.InvalidPairingInviteException
import dev.qlipbod.sync.pairing.PairingInvite

/**
 * Debug-only hooks for testing over wireless adb without touching the phone (docs/seamless-sync-plan.md S6).
 * Not part of release builds: it lives in `src/debug`.
 *
 *   adb shell am broadcast -n dev.qlipbod.app.android/.DebugReceiver -a dev.qlipbod.debug.DUMP
 *   adb shell am broadcast -n dev.qlipbod.app.android/.DebugReceiver -a dev.qlipbod.debug.PAIR --es link '<qlipbod://pair?...>'
 *
 * Results are written to the app log (`Qlipbod` logcat tag and files/qlipbod/logs/qlipbod.log). The link's secret is
 * never logged.
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_DUMP -> {
                QlipbodRuntime.start(context)
                QlipbodRuntime.refresh()
                val s = QlipbodRuntime.snapshot()
                AppLog.i(
                    "debug:dump",
                    "running=${s.running} port=${s.port} paired=${s.paired.size} connections=${s.connections.size} " +
                        "copyListening=${s.copyListening} paused=${s.paused} status=${s.status} error=${s.error ?: "-"}",
                )
                s.connections.forEach { AppLog.i("debug:connection", it) }
                s.paired.forEach { AppLog.i("debug:paired", it) }
            }
            ACTION_PAIR -> {
                QlipbodRuntime.start(context)
                val link = intent.getStringExtra("link").orEmpty()
                try {
                    val invite = PairingInvite.parse(link)
                    AppLog.i("debug:pair", "fp=${AppLog.fp(invite.fingerprintHex)} addresses=${invite.addresses.size}")
                    QlipbodRuntime.pairWithInvite(context, invite)
                } catch (error: InvalidPairingInviteException) {
                    AppLog.w("debug:pair-bad-link", error.message.orEmpty())
                }
            }
        }
    }

    private companion object {
        const val ACTION_DUMP = "dev.qlipbod.debug.DUMP"
        const val ACTION_PAIR = "dev.qlipbod.debug.PAIR"
    }
}
