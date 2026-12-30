package dev.qlipbod.app.android

import android.content.Context
import android.os.Looper
import dev.qlipbod.sync.daemon.DaemonRuntime
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.crypto.Hex
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.discovery.DiscoveryStatus
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.settings.SyncSettings
import java.net.InetSocketAddress
import java.net.Socket
import dev.qlipbod.sync.pairing.PairingPeer
import dev.qlipbod.sync.engine.SystemMonotonicClock
import dev.qlipbod.sync.history.ClipHistory
import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.storage.FileIdentityStorage
import dev.qlipbod.sync.storage.JsonHistoryStorage
import dev.qlipbod.sync.storage.JsonTrustStorage
import dev.qlipbod.sync.storage.JsonWinnerStorage
import dev.qlipbod.sync.storage.SecureFiles
import dev.qlipbod.sync.storage.StateDirectoryLock
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * In-process Android owner for the sync daemon. Keeps the reusable JVM/Android core
 * (`SyncDaemon`/`DaemonRuntime`) alive while the foreground service is running (plan §8/§13).
 *
 * There is no send action: a copy is detected by the clipboard watcher or the accessibility
 * focus probe, then the same core [SyncDaemon.poll] path used on Linux surfaces it to the
 * engine. The only explicit control is [manualSync], a recovery re-broadcast for delayed or
 * failed copies. Received clips are written to the OS clipboard by the core engine path (§9/§14).
 */
object QlipbodRuntime {
    data class PairedDevice(val label: String, val fingerprintHex: String)

    /**
     * One owner-facing history item. [sourceLabel] is always a friendly, safe phrase resolved
     * from trust; [content] is empty for sensitive entries so a preview can never leak it.
     */
    data class HistoryClip(
        val content: String,
        val sourceLabel: String,
        val fromThisDevice: Boolean,
        val sentAtMillis: Long?,
        val sensitive: Boolean,
        /** Opaque lookup token for row actions; never encodes an origin, device ID, or sequence visibly. */
        val entryId: String = "",
    )

    data class Snapshot(
        val running: Boolean = false,
        val fingerprint: String = "not initialized",
        val port: Int = 0,
        val paused: Boolean = false,
        val copyListening: Boolean = false,
        val paired: List<String> = emptyList(),
        val pairedDevices: List<PairedDevice> = emptyList(),
        val connections: List<String> = emptyList(),
        val lastReceived: String? = null,
        val lastReceivedAt: Long? = null,
        val lastSentAt: Long? = null,
        val status: String = "stopped",
        val error: String? = null,
        val engineeringMode: Boolean = false,
        val logLines: List<String> = emptyList(),
        val history: List<HistoryClip> = emptyList(),
        val historyRetentionDays: Int? = SyncSettings.DEFAULT_HISTORY_RETENTION_DAYS,
        /** Set while this phone waits for a computer to join (see [startPhonePairing]). The link carries a one-time secret. */
        val phoneInviteUrl: String? = null,
        val phoneInviteLink: String? = null,
        val phoneInviteExpiresAt: Long = 0,
    )

    private val io = Executors.newCachedThreadPool()
    private val lock = Any()
    private var runtime: DaemonRuntime? = null
    private var daemon: SyncDaemon? = null
    private var directoryLock: StateDirectoryLock? = null
    private var dataDir: File? = null
    private var appContext: Context? = null
    @Volatile private var runtimeSettings: SyncSettings? = null
    private var androidClipboard: AndroidClipboard? = null
    private var knownAddresses: KnownAddresses? = null
    private var wifiBinder: WifiBinder? = null
    private var phoneSession: PhonePairingSession? = null
    private var closing: java.util.concurrent.Future<*>? = null
    private val snap = AtomicReference(Snapshot())

    fun snapshot(): Snapshot = snap.get()

    fun start(context: Context, onChange: () -> Unit = {}) {
        // Key generation, file IO and the state lock are slow (the first launch makes an RSA key): never on the UI thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            io.execute { start(context, onChange) }
            return
        }
        // A restart right after stop must not race the previous close for the state-directory lock.
        val pendingClose = synchronized(lock) { closing }
        pendingClose?.let { runCatching { it.get(5, java.util.concurrent.TimeUnit.SECONDS) } }
        synchronized(lock) {
            if (runtime != null) return
            val app = context.applicationContext
            appContext = app
            val dir = File(app.filesDir, "qlipbod").also { it.mkdirs() }
            dataDir = dir
            AppLog.init(File(dir, "logs"))
            AppLog.i("service:start", "sdk=${android.os.Build.VERSION.SDK_INT} batteryExempt=${isBatteryExempt(app)}")
            try {
                val dirLock = StateDirectoryLock.acquire(dir)
                val identity = FileIdentityStorage(dir).loadOrCreate()
                val trust = TrustStore(JsonTrustStorage(File(dir, "trust.json")))
                val history = ClipHistory(capacity = 50, storage = JsonHistoryStorage(File(dir, "history.json")))
                val clock = SystemMonotonicClock(File(dir, "sequence"))
                val winner = JsonWinnerStorage(File(dir, "winner.json"))
                val settings = SyncSettings(File(dir, SyncSettings.FILE_NAME))
                runtimeSettings = settings
                val pauseFile = File(dir, "paused")
                val policyFile = File(dir, "sync-policy")
                val adapter = AndroidClipboard(app)
                val clipboard = object : dev.qlipbod.sync.clipboard.ClipboardAdapter by adapter {
                    override fun write(text: String) {
                        adapter.write(text)
                        update {
                            it.copy(
                                lastReceived = text,
                                lastReceivedAt = System.currentTimeMillis(),
                                status = "received clip",
                                history = daemon?.let(::historyClips) ?: it.history,
                            )
                        }
                        onChange()
                    }
                }
                androidClipboard = adapter
                val d = SyncDaemon(
                    identity = identity,
                    trustStore = trust,
                    clock = clock,
                    history = history,
                    clipboard = clipboard,
                    isPaused = { pauseFile.exists() },
                    policyToken = { if (policyFile.exists()) policyFile.readText() else "" },
                    winnerStorage = winner,
                    allowSensitive = { settings.syncSensitive },
                    historyRetentionDays = { settings.historyRetentionDays },
                    onNotice = { msg -> update { it.copy(status = msg) }; onChange() },
                )
                val holder = arrayOfNulls<DaemonRuntime>(1)
                wifiBinder = WifiBinder(
                    app,
                    onAvailable = { redialRemembered() },
                    onLost = { daemon?.dropConnections() },
                ).also { it.start() }
                val known = KnownAddresses(File(dir, "known-addresses"))
                knownAddresses = known
                val remembered = known.all()
                    .filter { e -> runCatching { trust.isTrusted(Fingerprint(e.fingerprintHex)) }.getOrDefault(false) }
                    .map { e -> DaemonRuntime.HostPort(e.host, e.port) }
                AppLog.i("service:remembered", "addresses=${remembered.size} paired=${trust.all().size}")
                val r = DaemonRuntime(
                    daemon = d,
                    discovery = NsdDiscovery(app),
                    port = 0,
                    initialDials = remembered,
                    dialMaxFailures = REMEMBERED_DIAL_MAX_FAILURES,
                    onDialGiveUp = { address -> AppLog.i("conn:dial-gave-up", "address=${address.host}:${address.port}") },
                    onStatus = { status ->
                        when (status) {
                            is DiscoveryStatus.Paired -> {
                                known.remember(status.peer.fingerprint.hex, status.device.address, status.device.port)
                                AppLog.i("conn:discovered-paired", "fp=${AppLog.fp(status.peer.fingerprint.hex)} address=${status.device.address}:${status.device.port}")
                            }
                            is DiscoveryStatus.Unpaired ->
                                AppLog.i("conn:discovered-unpaired", "label=${status.device.label.take(32)}")
                        }
                    },
                    onDialFailure = { address, error ->
                        AppLog.w("conn:dial-failed", "address=${address.host}:${address.port} reason=${error.javaClass.simpleName}")
                    },
                    onStart = {
                        val p = holder[0]?.boundPort ?: 0
                        AppLog.i("service:listening", "port=$p fp=${AppLog.fp(identity.fingerprint.hex)}")
                        update { it.copy(running = true, status = "listening", port = p, error = null) }
                        onChange()
                    },
                    onClose = { update { it.copy(running = false, status = "stopped") }; onChange() },
                )
                holder[0] = r
                daemon = d
                runtime = r
                directoryLock = dirLock
                update {
                    it.copy(
                        running = false,
                        fingerprint = identity.fingerprint.hex,
                        port = 0,
                        paused = pauseFile.exists(),
                        copyListening = ClipboardCopyAccessibilityService.isEnabled(app),
                        paired = trust.all().map { p -> "${p.label} (${p.fingerprint.hex.take(12)}…)" },
                        status = "starting",
                        error = null,
                        engineeringMode = settings.engineeringMode,
                        logLines = if (settings.engineeringMode) AppLog.recentLines(ENGINEERING_LOG_LINES) else emptyList(),
                        history = historyClips(d),
                        historyRetentionDays = settings.historyRetentionDays,
                    )
                }
                io.execute {
                    runCatching {
                        r.start()
                        refresh(onChange)
                    }.onFailure { e ->
                        update { it.copy(running = false, status = "start failed", error = e.message ?: e.toString()) }
                        runCatching { r.close() }
                        runCatching { dirLock.close() }
                        synchronized(lock) { if (runtime === r) { runtime = null; daemon = null; directoryLock = null; runCatching { wifiBinder?.close() }; wifiBinder = null } }
                        onChange()
                    }
                }
            } catch (e: Exception) {
                runCatching { wifiBinder?.close() }
                wifiBinder = null
                update { it.copy(running = false, status = "start failed", error = e.message ?: e.toString()) }
                onChange()
            }
        }
    }

    fun stop(onChange: () -> Unit = {}) {
        val (r, l, w) = synchronized(lock) {
            val rr = runtime; val ll = directoryLock; val ww = wifiBinder
            runtime = null; daemon = null; directoryLock = null; wifiBinder = null
            Triple(rr, ll, ww)
        }
        val pending = io.submit(Runnable {
            AppLog.i("service:stop")
            runCatching { w?.close() }
            runCatching { r?.close() }
            runCatching { l?.close() }
            update { it.copy(running = false, status = "stopped") }
            onChange()
        })
        synchronized(lock) { closing = pending }
    }

    fun refresh(onChange: () -> Unit = {}) {
        val d = daemon
        val r = runtime
        val dir = dataDir
        val paused = dir?.let { File(it, "paused").exists() } ?: false
        val copyListening = appContext?.let { ClipboardCopyAccessibilityService.isEnabled(it) } ?: false
        val paired = d?.trustStore?.all()?.map { p -> "${p.label} (${p.fingerprint.hex.take(12)}…)" } ?: emptyList()
        val connections = d?.let { daemonConnections(it) } ?: emptyList()
        val currentSettings = runtimeSettings ?: appContext?.let { SyncSettings(settingsFile(it)) }
        val engineeringEnabled = currentSettings?.engineeringMode ?: false
        val historyRetentionDays: Int? = if (currentSettings != null) {
            currentSettings.historyRetentionDays
        } else {
            SyncSettings.DEFAULT_HISTORY_RETENTION_DAYS
        }
        update {
            it.copy(
                running = r != null,
                fingerprint = d?.identity?.fingerprint?.hex ?: it.fingerprint,
                port = r?.boundPort ?: it.port,
                paused = paused,
                copyListening = copyListening,
                paired = paired,
                pairedDevices = d?.trustStore?.all()?.map { p -> PairedDevice(p.label, p.fingerprint.hex) } ?: emptyList(),
                connections = connections,
                engineeringMode = engineeringEnabled,
                logLines = if (engineeringEnabled) AppLog.recentLines(ENGINEERING_LOG_LINES) else emptyList(),
                history = if (d != null) historyClips(d) else it.history,
                historyRetentionDays = historyRetentionDays,
            )
        }
        onChange()
    }

    /**
     * A copy observed by the focus probe: feed it through the same core decision as a Linux poll.
     * [sensitive] was captured by the focused probe so the daemon does not depend on a later
     * unfocused clipboard-description read.
     */
    fun acceptObservedClipboard(text: String?, sensitive: Boolean = false, onChange: () -> Unit = {}) {
        val d = daemon ?: run { onChange(); return }
        val adapter = androidClipboard ?: run { onChange(); return }
        if (text.isNullOrEmpty()) { onChange(); return }
        adapter.observeOnce(text, sensitive)
        io.execute {
            val before = snap.get().status
            val sent = runCatching { d.poll() }.getOrDefault(false)
            val after = snap.get().status
            val status = when {
                sent -> "auto-synced copy (${text.length} chars)"
                after != before -> after
                else -> "copy observed"
            }
            update {
                it.copy(
                    status = status,
                    error = null,
                    lastSentAt = if (sent) System.currentTimeMillis() else it.lastSentAt,
                    history = historyClips(d),
                )
            }
            onChange()
        }
    }

    /** Send [text] to every paired computer (the share target): starts the service if needed, then re-broadcasts it. */
    fun sendText(context: Context, text: String, onChange: () -> Unit = {}) {
        io.execute {
            start(context)
            manualSync(text, onChange)
        }
    }

    fun noteSkippedSensitive(onChange: () -> Unit = {}) {
        update { it.copy(status = "skipped a secret copy (turn on \"Also sync passwords\" to send these)") }
        onChange()
    }

    /** A click was deferred through a system credential/biometric prompt but produced no flagged clip. */
    fun noteSkippedCredentialCopy(onChange: () -> Unit = {}) {
        update { it.copy(status = "skipped copy behind credential prompt") }
        onChange()
    }

    /** The one explicit control: force a re-broadcast when an automatic copy was delayed or lost. */
    fun manualSync(text: String?, onChange: () -> Unit = {}) {
        val d = daemon ?: run { update { it.copy(error = "not running") }; onChange(); return }
        if (text.isNullOrEmpty()) {
            update { it.copy(error = "clipboard empty or unreadable", status = "manual sync skipped") }
            onChange()
            return
        }
        io.execute {
            runCatching {
                d.publishManualClip(text)
                update {
                    it.copy(
                        lastSentAt = System.currentTimeMillis(), status = "manual sync (${text.length} chars)",
                        error = null, history = historyClips(d),
                    )
                }
            }.onFailure { e ->
                update { it.copy(error = e.message ?: e.toString(), status = "manual sync failed") }
            }
            onChange()
        }
    }

    /**
     * Scan-to-pair (docs/seamless-sync-plan.md S4): pair with the computer that issued [invite], verify it is the
     * device the link named, remember how to reach it, and dial it immediately. The link's secret is used once
     * and never logged or stored.
     */
    fun pairWithInvite(context: Context, invite: PairingInvite, onChange: () -> Unit = {}) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            io.execute { pairWithInvite(context, invite, onChange) }
            return
        }
        if (!pairingBusy.compareAndSet(false, true)) {
            AppLog.w("pair:busy", "another pairing is already running; ignoring this one")
            return
        }
        try {
            pairWithInviteNow(context, invite, onChange)
        } finally {
            pairingBusy.set(false)
        }
    }

    private fun pairWithInviteNow(context: Context, invite: PairingInvite, onChange: () -> Unit) {
        start(context)
        val d = daemon ?: run {
            update { it.copy(status = "pair failed", error = "service is not running") }
            onChange()
            return
        }
        update { it.copy(status = "pairing with ${invite.label ?: invite.deviceId}…", error = null) }
        onChange()
        run {
            AppLog.i("pair:start", "device=${invite.deviceId.take(16)} fp=${AppLog.fp(invite.fingerprintHex)} addresses=${invite.addresses.size}")
            if (invite.isExpired(System.currentTimeMillis() / 1000, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS)) {
                AppLog.w("pair:expired")
                update { it.copy(status = "pair failed", error = "the pairing code has expired") }
                refresh(onChange)
                return@run
            }
            var peer: PairingPeer? = null
            var usedAddress: String? = null
            var failure: String? = null
            // The computer's window may open a moment after the code appears, and Wi-Fi hiccups happen: keep trying to
            // *connect* for a short budget, but stop at once on an authentication failure (wrong or used secret).
            val deadline = System.currentTimeMillis() + PAIR_CONNECT_BUDGET_MS
            var round = 0
            rounds@ while (round == 0 || System.currentTimeMillis() < deadline) {
                round++
                var connectFailed = false
                // Probe every address at once (short timeout) so a black-holed address, such as a VPN's, cannot eat the
                // whole budget one 5 s timeout at a time; only reachable ones get the real exchange.
                val live = reachableAddresses(invite.addresses, invite.pairingPort)
                if (live.isEmpty()) {
                    failure = "could not connect for pairing"
                    AppLog.w("pair:attempt-failed", "round=$round reason=no address reachable")
                    connectFailed = true
                }
                for (address in live) {
                    try {
                        peer = PairingTransport.initiator(address, invite.pairingPort, d.identity, invite.secret)
                        usedAddress = address
                        break@rounds
                    } catch (e: PairingFailedException) {
                        failure = e.message
                        AppLog.w("pair:attempt-failed", "address=$address round=$round reason=${e.message}")
                        if (e.message?.startsWith("could not connect") == true) connectFailed = true else break@rounds
                    }
                }
                if (!connectFailed) break
                Thread.sleep(PAIR_RETRY_PAUSE_MS)
            }
            val paired = peer
            val address = usedAddress
            if (paired == null || address == null) {
                AppLog.w("pair:failed", failure.orEmpty())
                if (failure?.startsWith("could not connect") == true) {
                    invite.addresses.forEach { runCatching { NetDiag.probe(context, it, invite.pairingPort) } }
                }
                update { it.copy(status = "pair failed", error = friendlyPairFailure(failure)) }
                refresh(onChange)
                return@run
            }
            if (paired.fingerprint.hex != invite.fingerprintHex) {
                AppLog.e("pair:fingerprint-mismatch", "expected=${AppLog.fp(invite.fingerprintHex)} got=${AppLog.fp(paired.fingerprint.hex)}")
                update { it.copy(status = "pair failed", error = "the computer did not match its pairing code; nothing was trusted") }
                refresh(onChange)
                return@run
            }
            d.trustStore.add(TrustedPeer(paired.fingerprint, invite.label ?: paired.deviceId.value, System.currentTimeMillis(), paired.deviceId))
            knownAddresses?.remember(paired.fingerprint.hex, address, invite.syncPort)
            AppLog.i("pair:ok", "fp=${AppLog.fp(paired.fingerprint.hex)} address=$address:${invite.syncPort}")
            update { it.copy(status = "paired ${invite.label ?: paired.deviceId.value}; connecting", error = null) }
            runtime?.let { dialWhenReady(it, DaemonRuntime.HostPort(address, invite.syncPort)) }
            refresh(onChange)
        }
    }

    /**
     * Camera-less pairing (S10): pair with a computer picked from the nearby list using only the PIN it displays. The
     * advertised fingerprint is a hint; a mismatch means the advert and the device that answered disagree, so
     * nothing is trusted. After pairing, mDNS discovery connects the two on its own.
     */
    fun pairWithPin(context: Context, nearby: NsdPairBrowser.Nearby, pin: String, onChange: () -> Unit = {}) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            io.execute { pairWithPin(context, nearby, pin, onChange) }
            return
        }
        start(context)
        val d = daemon ?: run {
            update { it.copy(status = "pair failed", error = "service is not running") }
            onChange()
            return
        }
        update { it.copy(status = "pairing with ${nearby.label}…", error = null) }
        onChange()
        io.execute {
            AppLog.i("pair:pin-start", "label=${nearby.label.take(32)} fp=${AppLog.fp(nearby.fingerprintHex.orEmpty())}")
            try {
                val peer = PairingTransport.initiator(nearby.host, nearby.port, d.identity, pin)
                val advertised = nearby.fingerprintHex
                if (advertised != null && advertised != peer.fingerprint.hex) {
                    AppLog.e("pair:fingerprint-mismatch", "expected=${AppLog.fp(advertised)} got=${AppLog.fp(peer.fingerprint.hex)}")
                    update { it.copy(status = "pair failed", error = "the computer did not match its advert; nothing was trusted") }
                } else {
                    d.trustStore.add(TrustedPeer(peer.fingerprint, nearby.label, System.currentTimeMillis(), peer.deviceId))
                    AppLog.i("pair:ok", "fp=${AppLog.fp(peer.fingerprint.hex)} via=pin")
                    update { it.copy(status = "paired ${nearby.label}; connecting", error = null) }
                }
            } catch (e: PairingFailedException) {
                AppLog.w("pair:failed", e.message.orEmpty())
                update { it.copy(status = "pair failed", error = friendlyPairFailure(e.message)) }
            }
            refresh(onChange)
        }
    }

    private const val PAIR_CONNECT_BUDGET_MS = 15_000L

    /** About seven minutes of backoff, then stop knocking on an address from a network we are no longer on. */
    private const val REMEMBERED_DIAL_MAX_FAILURES = 20
    private const val PAIR_RETRY_PAUSE_MS = 700L
    private const val ENGINEERING_LOG_LINES = 80
    private const val HISTORY_LIMIT = 50
    private const val MILLIS_PER_DAY = 86_400_000L

    /** True when Android will not put the app to sleep in the background (the biggest cause of "sync just stops"). */
    fun isBatteryExempt(context: Context): Boolean = runCatching {
        val power = context.applicationContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        power.isIgnoringBatteryOptimizations(context.applicationContext.packageName)
    }.getOrDefault(false)

    /** Turns a transport-level failure into something a person can act on. */
    private fun friendlyPairFailure(failure: String?): String = when {
        failure == null -> "Pairing failed. Run qlipbod pair --listen again and retry."
        failure.startsWith("could not connect") ->
            "Couldn't reach the computer. Check that both are on the same Wi-Fi, and that the computer's firewall allows TCP 4344 (pairing) and 4343 (sync)."
        else -> "Pairing failed ($failure). The code may have been used or expired; run qlipbod pair --listen again."
    }

    private val pairingBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun reachableAddresses(addresses: List<String>, port: Int): List<String> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(addresses.size.coerceAtLeast(1))
        try {
            val probes = addresses.map { address ->
                pool.submit<Boolean> {
                    runCatching { Socket().use { it.connect(InetSocketAddress(address, port), 1_500); true } }.getOrDefault(false)
                }
            }
            return addresses.filterIndexed { index, _ ->
                runCatching { probes[index].get(2, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Re-dial remembered addresses after Wi-Fi (re)appears: a network change re-arms targets that gave up earlier. */
    private fun redialRemembered() {
        val r = runtime ?: return
        val d = daemon ?: return
        knownAddresses?.all()
            ?.filter { e -> runCatching { d.trustStore.isTrusted(Fingerprint(e.fingerprintHex)) }.getOrDefault(false) }
            ?.forEach { e -> runCatching { r.dial(DaemonRuntime.HostPort(e.host, e.port)) } }
    }

    /**
     * Invite a computer from this phone (the reverse of scanning its QR): opens a 2-minute pairing window and publishes a link the
     * computer opens in a browser or passes to `qlipbod join`. Works for a computer that has no Qlipbod yet: the page tells it how to
     * install and which command to run. Cancelled with [cancelPhonePairing] or when it ends.
     */
    fun startPhonePairing(context: Context, onChange: () -> Unit = {}) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            io.execute { startPhonePairing(context, onChange) }
            return
        }
        start(context)
        val d = daemon ?: run {
            update { it.copy(status = "invite failed", error = "service is not running") }
            onChange()
            return
        }
        synchronized(lock) { phoneSession?.close(); phoneSession = null }
        var syncPort = 0
        repeat(50) { if (syncPort == 0) { syncPort = runtime?.boundPort ?: 0; if (syncPort == 0) Thread.sleep(100) } }
        val session = PhonePairing.open(context, d, syncPort) { outcome -> onPhonePairingEnded(outcome, onChange) }
        if (session == null) {
            update { it.copy(status = "invite failed", error = "Connect this phone to Wi-Fi first, then try again.") }
            onChange()
            return
        }
        synchronized(lock) { phoneSession = session }
        AppLog.i("pair:hosting", "syncPort=$syncPort")
        update { it.copy(status = "waiting for a computer", error = null, phoneInviteUrl = session.joinUrl, phoneInviteLink = session.appLink, phoneInviteExpiresAt = session.expiresAtEpochSeconds) }
        onChange()
    }

    fun cancelPhonePairing(onChange: () -> Unit = {}) {
        synchronized(lock) { phoneSession?.close(); phoneSession = null }
        update { it.copy(phoneInviteUrl = null, phoneInviteLink = null, phoneInviteExpiresAt = 0, status = "invite cancelled") }
        onChange()
    }

    private fun onPhonePairingEnded(outcome: dev.qlipbod.sync.pairing.PairingWindow.Outcome, onChange: () -> Unit) {
        synchronized(lock) { phoneSession = null }
        val cleared = { s: Snapshot -> s.copy(phoneInviteUrl = null, phoneInviteLink = null, phoneInviteExpiresAt = 0) }
        when (outcome) {
            is dev.qlipbod.sync.pairing.PairingWindow.Outcome.Paired -> {
                AppLog.i("pair:hosted-ok", "fp=${AppLog.fp(outcome.peer.fingerprint.hex)}")
                update { cleared(it).copy(status = "a computer joined; connecting", error = null) }
            }
            is dev.qlipbod.sync.pairing.PairingWindow.Outcome.Expired -> {
                AppLog.i("pair:hosted-expired", "failedAttempts=${outcome.failedAttempts}")
                update { cleared(it).copy(status = "the invite expired", error = null) }
            }
            is dev.qlipbod.sync.pairing.PairingWindow.Outcome.Failed -> update { cleared(it).copy(status = "invite failed", error = outcome.reason) }
            dev.qlipbod.sync.pairing.PairingWindow.Outcome.Closed -> update(cleared)
        }
        refresh(onChange)
    }

    /** Forget a paired computer: trust, remembered address, and any live connection (docs/seamless-sync-plan.md). */
    fun unpair(fingerprintHex: String, onChange: () -> Unit = {}) {
        val d = daemon ?: return
        io.execute {
            val fingerprint = runCatching { Fingerprint(fingerprintHex) }.getOrNull() ?: return@execute
            val removed = d.unpair(fingerprint)
            knownAddresses?.forget(fingerprintHex)
            AppLog.i("pair:unpaired", "fp=${AppLog.fp(fingerprintHex)} removed=$removed")
            update { it.copy(status = if (removed) "forgot the computer" else "that computer was not paired") }
            refresh(onChange)
        }
    }

    private fun settingsFile(context: Context) = File(context.applicationContext.filesDir, "qlipbod/${SyncSettings.FILE_NAME}")

    /** Shared settings instance so daemon callbacks see app changes immediately (and writes update its cache). */
    private fun settingsFor(context: Context): SyncSettings = synchronized(lock) {
        runtimeSettings ?: SyncSettings(settingsFile(context)).also { runtimeSettings = it }
    }

    /** Whether copies the OS marks sensitive (passwords, one-time codes) may sync. Off unless the user turned it on. */
    fun syncSensitive(context: Context): Boolean = settingsFor(context).syncSensitive

    fun setSyncSensitive(context: Context, enabled: Boolean) {
        settingsFor(context).setSyncSensitive(enabled)
        AppLog.i("settings:sync-sensitive", if (enabled) "on" else "off")
    }

    /** Whether the engineering screen is enabled; kept in shared SyncSettings so the daemon and app agree. */
    fun engineeringMode(context: Context): Boolean = settingsFor(context).engineeringMode

    fun setEngineeringMode(context: Context, enabled: Boolean) {
        settingsFor(context).setEngineeringMode(enabled)
        AppLog.i("settings:engineering-mode", if (enabled) "on" else "off")
        update {
            it.copy(
                engineeringMode = enabled,
                logLines = if (enabled) AppLog.recentLines(ENGINEERING_LOG_LINES) else emptyList(),
            )
        }
    }

    /**
     * Delete one history row by its opaque [entryId]. The real ORIGIN/sequence lookup stays in runtime/core
     * state and never enters the UI model (ui-architecture §5.10, §12.4).
     */
    fun deleteHistoryEntry(entryId: String, onChange: () -> Unit = {}) {
        if (entryId.isBlank()) return
        val d = daemon
        io.execute {
            if (d != null) {
                val match = runCatching {
                    d.recentHistory(HISTORY_LIMIT).firstOrNull { historyEntryId(it.origin, it.sequence) == entryId }
                }.getOrNull()
                val removed = if (match != null) {
                    runCatching { d.deleteHistory(match.origin, match.sequence) }.getOrDefault(false)
                } else {
                    false
                }
                update {
                    it.copy(
                        status = if (removed) "clipboard item deleted" else "clipboard item is no longer available",
                        error = null,
                        history = historyClips(d),
                    )
                }
                onChange()
                return@execute
            }
            waitForPendingClose()
            val dir = dataDir
            val removed = if (dir != null) {
                runCatching {
                    val stored = ClipHistory(capacity = HISTORY_LIMIT, storage = JsonHistoryStorage(File(dir, "history.json")))
                    val event = stored.recent(HISTORY_LIMIT).firstOrNull { historyEntryId(it.origin, it.sequence) == entryId }
                    if (event != null) stored.delete(event.origin, event.sequence) else false
                }.getOrDefault(false)
            } else {
                false
            }
            update {
                it.copy(
                    status = if (removed) "clipboard item deleted" else "clipboard item is no longer available",
                    error = null,
                    history = if (removed) it.history.filterNot { clip -> clip.entryId == entryId } else it.history,
                )
            }
            onChange()
        }
    }

    /** Clear saved clipboard history, whether the daemon is running or stopped. */
    fun clearHistory(onChange: () -> Unit = {}) {
        val d = daemon
        io.execute {
            if (d != null) {
                val removed = runCatching { d.clearHistory() }.getOrDefault(0)
                update {
                    it.copy(
                        status = if (removed > 0) "clipboard history cleared" else "clipboard history was already empty",
                        error = null,
                        history = historyClips(d),
                    )
                }
            } else {
                waitForPendingClose()
                val dir = dataDir
                val removed = if (dir != null) {
                    runCatching {
                        ClipHistory(capacity = HISTORY_LIMIT, storage = JsonHistoryStorage(File(dir, "history.json"))).clear()
                    }.getOrDefault(0)
                } else {
                    0
                }
                update {
                    val hadEntries = it.history.isNotEmpty()
                    it.copy(
                        status = if (removed > 0 || hadEntries) "clipboard history cleared" else "clipboard history was already empty",
                        error = null,
                        history = emptyList(),
                    )
                }
            }
            onChange()
        }
    }

    /** Persist history retention days (null = forever) and prune right away when the daemon is active. */
    fun setHistoryRetentionDays(context: Context, days: Int?, onChange: () -> Unit = {}) {
        if (days != null && days <= 0) return
        io.execute {
            val settings = settingsFor(context)
            settings.setHistoryRetentionDays(days)
            val d = daemon
            if (d != null) {
                runCatching { d.pruneHistory() }
                update {
                    it.copy(
                        status = "history retention updated",
                        error = null,
                        historyRetentionDays = days,
                        history = historyClips(d),
                    )
                }
            } else {
                waitForPendingClose()
                val dir = dataDir
                if (dir != null) {
                    runCatching {
                        val stored = ClipHistory(capacity = HISTORY_LIMIT, storage = JsonHistoryStorage(File(dir, "history.json")))
                        pruneStoredHistory(stored, days)
                    }
                }
                update {
                    it.copy(
                        status = "history retention updated",
                        error = null,
                        historyRetentionDays = days,
                        history = pruneHistoryClips(it.history, days),
                    )
                }
            }
            AppLog.i("settings:history-retention", days?.let { "$it days" } ?: "forever")
            onChange()
        }
    }

    private fun waitForPendingClose() {
        val pending = synchronized(lock) { closing }
        runCatching { pending?.get(5, java.util.concurrent.TimeUnit.SECONDS) }
    }

    private fun pruneStoredHistory(history: ClipHistory, days: Int?) {
        if (days == null || days <= 0) return
        val cutoff = System.currentTimeMillis() - days.toLong() * MILLIS_PER_DAY
        history.pruneBefore(cutoff)
    }

    private fun pruneHistoryClips(clips: List<HistoryClip>, days: Int?): List<HistoryClip> {
        if (days == null || days <= 0) return clips
        val cutoff = System.currentTimeMillis() - days.toLong() * MILLIS_PER_DAY
        return clips.filter { clip -> clip.sentAtMillis?.let { it < cutoff } != true }
    }

    /** The service may still be inside `DaemonRuntime.start()`; wait briefly instead of dropping the first dial. */
    private fun dialWhenReady(target: DaemonRuntime, address: DaemonRuntime.HostPort) {
        repeat(50) {
            try {
                target.dial(address)
                AppLog.i("conn:dial", "address=${address.host}:${address.port}")
                return
            } catch (_: IllegalStateException) {
                Thread.sleep(100)
            }
        }
        AppLog.w("conn:dial-skipped", "runtime never became ready")
    }

    fun connect(host: String, port: Int, onChange: () -> Unit = {}) {
        val d = daemon ?: run { update { it.copy(error = "not running") }; onChange(); return }
        io.execute {
            runCatching {
                d.connectTo(host, port, null)
                update { it.copy(status = "connected to $host:$port", error = null) }
            }.onFailure { e ->
                update { it.copy(status = "connect failed", error = e.message ?: e.toString()) }
            }
            refresh(onChange)
        }
    }

    fun pair(host: String, port: Int, pin: String, onChange: () -> Unit = {}) {
        val dir = dataDir ?: run { update { it.copy(error = "not started") }; onChange(); return }
        val d = daemon ?: run { update { it.copy(error = "not running") }; onChange(); return }
        io.execute {
            runCatching {
                val peer = PairingTransport.initiator(host, port, d.identity, pin.trim())
                d.trustStore.add(TrustedPeer(peer.fingerprint, peer.deviceId.value, System.currentTimeMillis(), peer.deviceId))
                update { it.copy(status = "paired ${peer.deviceId.value}", error = null) }
            }.onFailure { e ->
                val msg = if (e is PairingFailedException) friendlyPairFailure(e.message) else (e.message ?: e.toString())
                update { it.copy(status = "pair failed", error = msg) }
            }
            refresh(onChange)
        }
    }

    fun togglePause(onChange: () -> Unit = {}) {
        val dir = dataDir ?: return
        val pause = File(dir, "paused")
        val next = !pause.exists()
        if (next) SecureFiles.write(pause, "paused\n") else java.nio.file.Files.deleteIfExists(pause.toPath())
        SecureFiles.write(File(dir, "sync-policy"), java.util.UUID.randomUUID().toString())
        update { it.copy(paused = next, status = if (next) "paused" else "resumed") }
        onChange()
    }

    private fun daemonConnections(d: SyncDaemon): List<String> {
        return d.connectedSessions().map { s ->
            val short = s.fingerprint.take(12)
            val last = s.lastActivityEpochMillis?.let { " last=${age(it)} ago" } ?: ""
            "$short connected ${age(s.connectedSinceEpochMillis)} ago$last"
        }
    }

    /**
     * Copies recent core history into safe UI state without exposing device IDs or fingerprints.
     * Sensitive payloads are dropped here as well as masked by the mapper (§5.10, §12.4).
     */
    private fun historyClips(d: SyncDaemon): List<HistoryClip> {
        val labelsByDevice = d.trustStore.all().mapNotNull { peer ->
            val id = peer.deviceId ?: return@mapNotNull null
            val label = peer.label.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            id to label
        }.toMap()
        return runCatching { d.recentHistory(HISTORY_LIMIT) }.getOrDefault(emptyList()).map { event ->
            val fromThisDevice = event.origin == d.identity.deviceId
            HistoryClip(
                content = if (event.sensitive) "" else event.payload,
                sourceLabel = if (fromThisDevice) "This phone" else labelsByDevice[event.origin] ?: "Paired computer",
                fromThisDevice = fromThisDevice,
                sentAtMillis = event.sentAtMillis,
                sensitive = event.sensitive,
                entryId = historyEntryId(event.origin, event.sequence),
            )
        }
    }

    /** Opaque row token; the origin and sequence cannot be read back out of the short hash. */
    private fun historyEntryId(origin: DeviceId, sequence: Long): String =
        Hex.encode(Sha256.digest("clip-history:${origin.value}:$sequence".encodeToByteArray())).take(16)

    private fun age(epochMs: Long): String = "${((System.currentTimeMillis() - epochMs).coerceAtLeast(0)) / 1000}s"

    private fun update(f: (Snapshot) -> Snapshot) {
        snap.updateAndGet(f)
    }
}
