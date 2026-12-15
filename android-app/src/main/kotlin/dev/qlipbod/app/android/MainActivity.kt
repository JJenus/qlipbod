package dev.qlipbod.app.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Android MVP for real-device LAN testing (plan §8/§13).
 *
 * Measurable proof: pair with desktop, connect by host:port, manual send/receive text, and
 * visible connection/activity timestamps. Background clipboard capture is intentionally not
 * relied on because Android 10+ restricts background reads.
 */
class MainActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var statusView: TextView
    private lateinit var fingerprintView: TextView
    private lateinit var peersView: TextView
    private lateinit var connectionsView: TextView
    private lateinit var receivedView: TextView
    private lateinit var hostInput: EditText
    private lateinit var portInput: EditText
    private lateinit var pinInput: EditText
    private lateinit var sendInput: EditText
    private val ticker = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                QlipbodRuntime.refresh { renderOnMain() }
                main.postDelayed(this, 2000)
            }
        }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        SyncService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, dp(24), pad, pad)
        }
        fun label(text: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = size
            setTypeface(typeface, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        fun field(hint: String, inputType: Int = InputType.TYPE_CLASS_TEXT): EditText = EditText(this).apply {
            this.hint = hint
            this.inputType = inputType
        }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
        }
        fun gap(h: Int = 8) = View(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(h)) }

        root.addView(label("Qlipbod Android MVP", 22f, true))
        root.addView(label("Manual LAN sync proof (pair/connect/send/receive)."))
        root.addView(gap(12))

        statusView = label("Status: stopped")
        fingerprintView = label("Fingerprint: -")
        peersView = label("Paired: -")
        connectionsView = label("Connections: -")
        receivedView = label("Last received: -")
        root.addView(statusView)
        root.addView(fingerprintView)
        root.addView(peersView)
        root.addView(connectionsView)
        root.addView(receivedView)
        root.addView(gap(8))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(button("Start service") { startSyncService() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(button("Stop") { SyncService.stop(this); refresh() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(button("Refresh") { refresh() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(controls)
        root.addView(button("Pause / Resume sync") { QlipbodRuntime.togglePause { renderOnMain() } })
        root.addView(gap(12))

        root.addView(label("Connect / Pair", 16f, true))
        hostInput = field("Desktop host/IP (e.g. 192.168.0.4)")
        portInput = field("Port (sync 4343 / pairing 4344)", InputType.TYPE_CLASS_NUMBER)
        pinInput = field("PIN (for pairing)", InputType.TYPE_CLASS_NUMBER)
        sendInput = field("Text to send manually")
        portInput.setText("4343")
        root.addView(hostInput)
        root.addView(portInput)
        root.addView(button("Connect to host:port") {
            val host = hostInput.text.toString().trim()
            val port = portInput.text.toString().trim().toIntOrNull() ?: 0
            if (host.isEmpty() || port <= 0) { toast("Enter host and port"); return@button }
            QlipbodRuntime.connect(host, port) { renderOnMain() }
            toast("Connecting…")
        })
        root.addView(gap(4))
        root.addView(pinInput)
        root.addView(button("Pair with host:pair-port + PIN") {
            val host = hostInput.text.toString().trim()
            val port = portInput.text.toString().trim().toIntOrNull() ?: 0
            val pin = pinInput.text.toString().trim()
            if (host.isEmpty() || port <= 0 || pin.isEmpty()) { toast("Enter host, pairing port, PIN"); return@button }
            QlipbodRuntime.pair(host, port, pin) { renderOnMain() }
            toast("Pairing…")
        })
        root.addView(gap(12))

        root.addView(label("Manual send / receive proof", 16f, true))
        root.addView(sendInput)
        root.addView(button("Send typed text") {
            val text = sendInput.text.toString()
            if (text.isEmpty()) { toast("Type text to send"); return@button }
            QlipbodRuntime.sendText(text) { renderOnMain() }
        })
        root.addView(button("Send current clipboard text") {
            val text = readLocalClipboard()
            if (text.isNullOrEmpty()) { toast("Clipboard is empty/unreadable"); return@button }
            QlipbodRuntime.sendText(text) { renderOnMain() }
        })
        root.addView(button("Copy last received to clipboard") {
            val text = QlipbodRuntime.snapshot().lastReceived
            if (text.isNullOrEmpty()) { toast("Nothing received yet"); return@button }
            writeLocalClipboard(text)
            toast("Copied received text")
        })
        root.addView(gap(8))
        root.addView(label("Tip: start desktop daemon, pair (or pair-listen), then connect. Timestamps shown are device-local."))

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        startSyncService()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 2000)
    }

    override fun onPause() {
        main.removeCallbacks(ticker)
        super.onPause()
    }

    private fun startSyncService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                // Still start; notification may be suppressed by OS but service can run foreground.
                SyncService.start(this)
                return
            }
        }
        SyncService.start(this)
        refresh()
    }

    private fun refresh() {
        QlipbodRuntime.refresh { renderOnMain() }
        renderOnMain()
    }

    private fun renderOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) render() else main.post { render() }
    }

    private fun render() {
        val s = QlipbodRuntime.snapshot()
        val time = { ms: Long? -> ms?.let { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(it)) } ?: "-" }
        statusView.text = "Status: ${s.status}${if (s.running) " (port ${s.port})" else ""}${if (s.paused) " [PAUSED]" else ""}" +
            (s.error?.let { "\nError: $it" } ?: "")
        fingerprintView.text = "Fingerprint: ${s.fingerprint}"
        peersView.text = "Paired (${s.paired.size}):\n" + s.paired.ifEmpty { listOf("(none)") }.joinToString("\n")
        connectionsView.text = "Connections (${s.connections.size}):\n" + s.connections.ifEmpty { listOf("(none)") }.joinToString("\n")
        receivedView.text = "Last received: ${time(s.lastReceivedAt)}\nLast sent: ${time(s.lastSentAt)}\n" +
            "Received text: ${s.lastReceived?.take(200) ?: "-"}"
    }

    private fun readLocalClipboard(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    private fun writeLocalClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("qlipbod", text))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
