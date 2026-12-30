package dev.qlipbod.app.android

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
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
 *   ... -a dev.qlipbod.debug.COPY --es text 'hello'                 (as if the user copied text on the phone)
 *   ... -a dev.qlipbod.debug.HOSTPAIR                              (phone issues an invite; link written to files/qlipbod/debug-invite.txt)
 *   ... -a dev.qlipbod.debug.UNPAIR                                (forget every paired computer)
 *   ... -a dev.qlipbod.debug.NETDIAG --es host 10.0.2.2 --ei port 4344   (why can this phone not reach that address?)
 *   ... -a dev.qlipbod.debug.PAIRPIN --es host 10.0.2.2 --ei port 4344 --es pin 123456   (typed-PIN pairing)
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
            ACTION_COPY -> {
                QlipbodRuntime.start(context)
                val text = intent.getStringExtra("text").orEmpty()
                AppLog.i("debug:copy", "chars=${text.length}")
                // A real copy puts the text on the system clipboard first. Without this, a later clipboard-changed event
                // reads the previous content and re-sends it as a new copy (seen on Android 15: it overwrote the desktop).
                runCatching {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("e2e", text))
                }
                QlipbodRuntime.acceptObservedClipboard(text)
            }
            ACTION_HOSTPAIR -> {
                QlipbodRuntime.start(context)
                QlipbodRuntime.startPhonePairing(context) {
                    // Debug builds only: hand the invite to the emulator test through a file (the link holds a one-time secret).
                    QlipbodRuntime.snapshot().phoneInviteLink?.let { link ->
                        runCatching { java.io.File(context.filesDir, "qlipbod/debug-invite.txt").writeText(link) }
                    }
                }
            }
            ACTION_UNPAIR -> {
                QlipbodRuntime.start(context)
                Thread {
                    // Give the async start a moment, then forget every paired computer (what the app's Forget button does).
                    Thread.sleep(500)
                    QlipbodRuntime.refresh()
                    QlipbodRuntime.snapshot().pairedDevices.forEach { QlipbodRuntime.unpair(it.fingerprintHex) }
                }.start()
            }
            ACTION_NETDIAG -> {
                QlipbodRuntime.start(context)
                val host = intent.getStringExtra("host").orEmpty()
                val port = intent.getIntExtra("port", 0)
                if (host.isNotEmpty() && port > 0) Thread { NetDiag.probe(context, host, port) }.start()
            }
            ACTION_PAIRPIN -> {
                QlipbodRuntime.start(context)
                val host = intent.getStringExtra("host").orEmpty()
                val port = intent.getIntExtra("port", 0)
                val pin = intent.getStringExtra("pin").orEmpty()
                AppLog.i("debug:pair-pin", "host=$host port=$port")
                if (host.isNotEmpty() && port > 0 && pin.isNotEmpty()) QlipbodRuntime.pair(host, port, pin)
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
        const val ACTION_COPY = "dev.qlipbod.debug.COPY"
        const val ACTION_PAIRPIN = "dev.qlipbod.debug.PAIRPIN"
        const val ACTION_NETDIAG = "dev.qlipbod.debug.NETDIAG"
        const val ACTION_UNPAIR = "dev.qlipbod.debug.UNPAIR"
        const val ACTION_HOSTPAIR = "dev.qlipbod.debug.HOSTPAIR"
    }
}
