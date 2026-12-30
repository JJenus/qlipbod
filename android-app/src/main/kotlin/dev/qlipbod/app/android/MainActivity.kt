package dev.qlipbod.app.android

import android.Manifest
import android.app.AlertDialog
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Switch
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import dev.qlipbod.app.android.ui.screens.setup.SetupScreen
import dev.qlipbod.app.android.ui.state.SetupRequirementId
import dev.qlipbod.app.android.ui.state.SetupUi
import dev.qlipbod.app.android.ui.state.UiStateMapper
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.qlipbod.sync.pairing.InvalidPairingInviteException
import dev.qlipbod.sync.pairing.PairingInvite
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Android phone client for LAN clipboard sync (plan §8/§13/§14). There is no send action:
 * copying text triggers a copy-event probe, and received clips are written straight to the
 * phone clipboard by the shared core engine. The only explicit button is [Manual sync] for
 * delayed/failed copies. Setup controls (pair/connect/pause) stay visible for real-device tests.
 */
class MainActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var composeSnapshot by mutableStateOf(QlipbodRuntime.snapshot())
    private var setupUi by mutableStateOf<SetupUi?>(null)
    private val ticker = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                QlipbodRuntime.refresh { renderOnMain() }
                main.postDelayed(this, 2000)
            }
        }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        enterCorrectScreen()
    }

    private lateinit var mainView: View
    private lateinit var setupView: View
    private var showingMain = false
    private var showingSetup = false
    private var askedForNotifications = false
    private var pendingLink: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainView = ComposeView(this).apply {
            setContent {
                QlipbodTheme(darkTheme = true) {
                    QlipbodApp(
                        snapshot = composeSnapshot,
                        deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "This phone",
                        sensitiveSyncEnabled = QlipbodRuntime.syncSensitive(this@MainActivity),
                        batteryExempt = QlipbodRuntime.isBatteryExempt(this@MainActivity),
                        onStart = { startSyncService() },
                        onStop = { SyncService.stop(this@MainActivity); refresh() },
                        onRefresh = { refresh() },
                        onPauseToggle = { QlipbodRuntime.togglePause { renderOnMain() } },
                        onManualSync = {
                            QlipbodRuntime.manualSync(AndroidClipboard.readNow(this@MainActivity)) { renderOnMain() }
                            toast("Re-syncing current clipboard")
                        },
                        onScanPair = { scanToPair() },
                        onNearbyPair = { showNearbyComputers() },
                        onInviteComputer = { inviteComputer() },
                        onManageDevices = { showPairedComputers() },
                        onCopyListening = {
                            runCatching { startActivity(ClipboardCopyAccessibilityService.settingsIntent()) }
                                .onFailure { toast("Could not open accessibility settings") }
                        },
                        onBatterySettings = { openBatterySettings() },
                        onSensitiveSyncChange = { enabled -> confirmSensitiveSync(enabled) },
                        onHistoryRetentionChange = { days ->
                            QlipbodRuntime.setHistoryRetentionDays(this@MainActivity, days) { renderOnMain() }
                        },
                        onDeleteHistoryEntry = { entryId ->
                            QlipbodRuntime.deleteHistoryEntry(entryId) { renderOnMain() }
                        },
                        onClearHistory = {
                            QlipbodRuntime.clearHistory { renderOnMain() }
                        },
                        onEngineeringModeChange = { enabled ->
                            QlipbodRuntime.setEngineeringMode(this@MainActivity, enabled)
                            refresh()
                        },
                        onEngineeringConnect = ::manualConnect,
                        onEngineeringProbe = ::probeNetwork,
                        onShareDiagnostics = ::shareDiagnostics,
                    )
                }
            }
        }
        setupView = ComposeView(this).apply {
            setContent {
                val state = setupUi
                if (state != null) {
                    QlipbodTheme(darkTheme = true) {
                        SetupScreen(
                            state = state,
                            onGrant = ::grantSetupRequirement,
                            onOpenAppInfo = ::openAppInfo,
                            onExit = { finishAffinity() },
                        )
                    }
                }
            }
        }

        applyDebugBypass(intent)
        enterCorrectScreen()
        handleIntent(intent)
    }

    /** Debug builds only: `--ez skip_gate true` lets the emulator test drive the app without the system settings screens. */
    private fun applyDebugBypass(intent: Intent?) {
        if (intent?.getBooleanExtra("skip_gate", false) == true) Requirements.debugBypass = true
    }

    /**
     * Nothing runs until every requirement is allowed: the setup screen replaces the app, and the service starts only once
     * the last item is granted. Re-checked on every resume, so revoking a permission brings the screen back.
     */
    private var lastGateLog = ""

    private fun enterCorrectScreen() {
        val state = Requirements.items(this).joinToString(",") { "${it.id}=${if (it.granted) "ok" else "MISSING"}" }
        if (state != lastGateLog) {
            lastGateLog = state
            AppLog.i("gate:state", state)
        }
        if (Requirements.missing(this).isNotEmpty()) {
            updateSetupRows()
            if (!showingSetup) {
                setContentView(setupView)
                showingSetup = true
                showingMain = false
            }
            return
        }
        if (!showingMain) {
            setContentView(mainView)
            showingMain = true
            showingSetup = false
            startSyncService()
            pendingLink?.let { pendingLink = null; handlePairLink(it, confirm = true) }
        }
    }

    private fun updateSetupRows() {
        setupUi = UiStateMapper.setup(Requirements.items(this))
    }

    private fun grantSetupRequirement(id: SetupRequirementId) {
        grantRequirement(
            when (id) {
                SetupRequirementId.Notifications -> Requirements.Id.NOTIFICATIONS
                SetupRequirementId.CopyListening -> Requirements.Id.COPY_LISTENING
                SetupRequirementId.Battery -> Requirements.Id.BATTERY
            },
        )
    }

    private fun grantRequirement(id: Requirements.Id) {
        when (id) {
            Requirements.Id.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedForNotifications) {
                    askedForNotifications = true
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    // Already refused (Android stops asking) or turned off in settings: only the settings page can fix it.
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            Requirements.Id.COPY_LISTENING -> startActivity(ClipboardCopyAccessibilityService.settingsIntent())
            Requirements.Id.BATTERY -> openBatterySettings()
        }
    }

    private fun openAppInfo() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyDebugBypass(intent)
        enterCorrectScreen()
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateBatteryStatus()
        enterCorrectScreen()
        ForegroundTracker.resumedActivities++
        refresh()
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 2000)
    }

    override fun onPause() {
        main.removeCallbacks(ticker)
        ForegroundTracker.resumedActivities = (ForegroundTracker.resumedActivities - 1).coerceAtLeast(0)
        super.onPause()
    }

    private fun startSyncService() {
        if (!Requirements.allMet(this)) return
        SyncService.start(this)
        refresh()
    }

    private fun refresh() {
        QlipbodRuntime.refresh { renderOnMain() }
        renderOnMain()
    }

    private fun updateBatteryStatus() = Unit

    /** Asks Android to exempt the app from battery optimization; falls back to the settings list, then app details. */
    private fun openBatterySettings() {
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        val fallbacks = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
        )
        for (intent in listOf(request) + fallbacks) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
        toast("Open Settings > Apps > Qlipbod > Battery and allow background activity")
    }

    private fun handleIntent(intent: Intent?) {
        val view = intent ?: return
        if (view.action != Intent.ACTION_VIEW) return
        val link = view.dataString ?: return
        view.data = null
        if (!Requirements.allMet(this)) {
            pendingLink = link // handled right after setup is finished
            return
        }
        handlePairLink(link, confirm = true)
    }

    private fun scanToPair() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode -> handlePairLink(barcode.rawValue, confirm = true) }
            .addOnFailureListener { error ->
                AppLog.w("pair:scan-failed", error.javaClass.simpleName)
                toast("Scan failed: ${error.message ?: error.javaClass.simpleName}")
            }
    }

    /**
     * Every pairing asks first, scanned or opened: whoever holds the link's computer will receive everything copied on this
     * phone, and a QR shown by someone else looks exactly like yours.
     */
    private fun handlePairLink(link: String?, confirm: Boolean) {
        val invite = try {
            PairingInvite.parse(link.orEmpty())
        } catch (error: InvalidPairingInviteException) {
            AppLog.w("pair:bad-link", error.message.orEmpty())
            toast(error.message ?: "Invalid pairing link")
            return
        }
        if (invite.isExpired(System.currentTimeMillis() / 1000, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS)) {
            AppLog.w("pair:expired")
            toast("That pairing code has expired. Run qlipbod pair --listen again.")
            return
        }
        if (!confirm) {
            startPairing(invite)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Pair with this computer?")
            .setMessage(
                "${invite.label ?: invite.deviceId}\nFingerprint ${AppLog.fp(invite.fingerprintHex)}…\n${invite.addresses.joinToString()}\n\n" +
                    "Only continue if this is YOUR computer: it will receive everything you copy on this phone.",
            )
            .setPositiveButton("Pair") { _, _ -> startPairing(invite) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Lists computers with an open typed-PIN window; picking one asks only for the PIN. */
    private var inviteDialog: AlertDialog? = null

    /** The reverse of scanning a computer's QR: this phone waits, the computer joins (docs/join-install.md). */
    private fun inviteComputer() {
        QlipbodRuntime.startPhonePairing(this) { runOnUiThread { onInviteChanged() } }
    }

    private fun onInviteChanged() {
        val snapshot = QlipbodRuntime.snapshot()
        val url = snapshot.phoneInviteUrl
        if (url == null) {
            inviteDialog?.dismiss()
            inviteDialog = null
            if (snapshot.status.startsWith("a computer joined")) Toast.makeText(this, "Computer added", Toast.LENGTH_SHORT).show()
            else snapshot.error?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
            return
        }
        if (inviteDialog?.isShowing == true) return
        val dialog = AlertDialog.Builder(this)
            .setTitle("Invite a computer")
            .setMessage("On the computer, open this address in a browser (send it there first). It works for 2 minutes; keep Qlipbod open.\n\n$url")
            .setPositiveButton("Copy link", null)
            .setNeutralButton("Share", null)
            .setNegativeButton("Cancel invite", null)
            .setOnDismissListener { inviteDialog = null }
            .create()
        dialog.show()
        // Buttons that keep the dialog open, so the address stays visible while it is copied or shared.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { copyInvite(url) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                    "Send the link to your computer",
                ),
            )
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            QlipbodRuntime.cancelPhonePairing { runOnUiThread { onInviteChanged() } }
        }
        inviteDialog = dialog
    }

    /** The link contains a one-time secret, so it is marked sensitive and never synced to other computers by accident. */
    private fun copyInvite(text: String) {
        val clip = android.content.ClipData.newPlainText("Qlipbod invite", text)
        runCatching { clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) } }
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
    }

    private fun showNearbyComputers() {
        val browser = NsdPairBrowser(this)
        val labels = ArrayList<String>()
        var computers = emptyList<NsdPairBrowser.Nearby>()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        val list = ListView(this).apply { this.adapter = adapter }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Computers ready to pair")
            .setMessage("On the computer run: qlipbod pair --listen --no-qr")
            .setView(list)
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnDismissListener { browser.stop() }
        list.setOnItemClickListener { _, _, position, _ ->
            computers.getOrNull(position)?.let { chosen ->
                dialog.dismiss()
                askForPin(chosen)
            }
        }
        browser.start { found ->
            runOnUiThread {
                computers = found
                labels.clear()
                labels.addAll(found.map { "${it.label} (${it.host})" })
                adapter.notifyDataSetChanged()
            }
        }
        dialog.show()
    }

    private fun askForPin(nearby: NsdPairBrowser.Nearby) {
        val pin = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "6-digit PIN shown on the computer" }
        AlertDialog.Builder(this)
            .setTitle("Pair with ${nearby.label}")
            .setView(pin)
            .setPositiveButton("Pair") { _, _ ->
                val typed = pin.text.toString().trim()
                if (typed.isEmpty()) toast("Enter the PIN") else {
                    toast("Pairing…")
                    QlipbodRuntime.pairWithPin(this, nearby, typed) { renderOnMain() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Lists paired computers; tapping one offers to forget it (trust, remembered address, live connection). */
    private fun showPairedComputers() {
        val devices = QlipbodRuntime.snapshot().pairedDevices
        if (devices.isEmpty()) {
            toast("No paired computers yet")
            return
        }
        val names = devices.map { "${it.label} (${AppLog.fp(it.fingerprintHex)}…)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Paired computers")
            .setItems(names) { _, index ->
                val chosen = devices[index]
                AlertDialog.Builder(this)
                    .setTitle("Forget ${chosen.label}?")
                    .setMessage("It will stop syncing with this phone until you pair it again.")
                    .setPositiveButton("Forget") { _, _ -> QlipbodRuntime.unpair(chosen.fingerprintHex) { renderOnMain() } }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun startPairing(invite: PairingInvite) {
        toast("Pairing…")
        QlipbodRuntime.pairWithInvite(this, invite) { renderOnMain() }
    }

    private fun renderOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) render() else main.post { render() }
    }

    private fun render() {
        composeSnapshot = QlipbodRuntime.snapshot()
    }

    /** Dial a paired computer directly from engineering mode when discovery cannot find it. */
    private fun manualConnect(hostText: String, portText: String) {
        val host = hostText.trim()
        val port = portText.trim().toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            toast("Enter a host and a port from 1 to 65535")
            return
        }
        toast("Connecting to $host:$port")
        QlipbodRuntime.connect(host, port) { renderOnMain() }
    }

    /** Run the network probe off the main thread so each per-network connect timeout cannot stall the UI. */
    private fun probeNetwork(hostText: String, portText: String) {
        val host = hostText.trim()
        val port = portText.trim().toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            toast("Enter a host and a port from 1 to 65535")
            return
        }
        toast("Probing $host:$port…")
        Thread {
            NetDiag.probe(applicationContext, host, port)
            renderOnMain()
        }.apply { isDaemon = true }.start()
    }

    /** Share the engineering snapshot and recent payload-free app log lines through the system share sheet. */
    private fun shareDiagnostics() {
        val s = QlipbodRuntime.snapshot()
        val report = buildString {
            appendLine("Qlipbod Android diagnostics")
            appendLine("running=${s.running} status=${s.status} paused=${s.paused}")
            appendLine("port=${s.port} fingerprint=${s.fingerprint}")
            appendLine("copyListening=${s.copyListening} engineeringMode=${s.engineeringMode}")
            appendLine("paired=${s.pairedDevices.size}")
            s.pairedDevices.forEach { appendLine("- ${it.label} fp=${it.fingerprintHex}") }
            appendLine("connections=${s.connections.size}")
            s.connections.forEach { appendLine("- $it") }
            appendLine("log=${s.logLines.size} lines")
            s.logLines.forEach { appendLine(it) }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Qlipbod diagnostics")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        runCatching { startActivity(Intent.createChooser(send, "Share diagnostics")) }
            .onFailure { toast("Could not share diagnostics") }
    }

    private fun confirmSensitiveSync(enabled: Boolean) {
        if (!enabled) {
            QlipbodRuntime.setSyncSensitive(this, false)
            renderOnMain()
            toast("Secret copies stay on this phone")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Sync secret copies?")
            .setMessage("Passwords and one-time codes copied from a password manager will be sent to every paired computer and may appear in clip history there. Off by default for a reason.")
            .setPositiveButton("Sync them") { _, _ ->
                QlipbodRuntime.setSyncSensitive(this, true)
                renderOnMain()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
