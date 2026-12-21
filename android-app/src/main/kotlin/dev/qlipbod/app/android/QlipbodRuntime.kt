package dev.qlipbod.app.android

import android.content.Context
import dev.qlipbod.sync.daemon.DaemonRuntime
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.discovery.DiscoveryStatus
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.pairing.PairingPeer
import dev.qlipbod.sync.engine.SystemMonotonicClock
import dev.qlipbod.sync.history.ClipHistory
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
    data class Snapshot(
        val running: Boolean = false,
        val fingerprint: String = "not initialized",
        val port: Int = 0,
        val paused: Boolean = false,
        val copyListening: Boolean = false,
        val paired: List<String> = emptyList(),
        val connections: List<String> = emptyList(),
        val lastReceived: String? = null,
        val lastReceivedAt: Long? = null,
        val lastSentAt: Long? = null,
        val status: String = "stopped",
        val error: String? = null,
    )

    private val io = Executors.newCachedThreadPool()
    private val lock = Any()
    private var runtime: DaemonRuntime? = null
    private var daemon: SyncDaemon? = null
    private var directoryLock: StateDirectoryLock? = null
    private var dataDir: File? = null
    private var appContext: Context? = null
    private var androidClipboard: AndroidClipboard? = null
    private var knownAddresses: KnownAddresses? = null
    private var wifiBinder: WifiBinder? = null
    private var closing: java.util.concurrent.Future<*>? = null
    private val snap = AtomicReference(Snapshot())

    fun snapshot(): Snapshot = snap.get()

    fun start(context: Context, onChange: () -> Unit = {}) {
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
            AppLog.i("service:start", "sdk=${android.os.Build.VERSION.SDK_INT}")
            try {
                val dirLock = StateDirectoryLock.acquire(dir)
                val identity = FileIdentityStorage(dir).loadOrCreate()
                val trust = TrustStore(JsonTrustStorage(File(dir, "trust.json")))
                val history = ClipHistory(capacity = 50, storage = JsonHistoryStorage(File(dir, "history.json")))
                val clock = SystemMonotonicClock(File(dir, "sequence"))
                val winner = JsonWinnerStorage(File(dir, "winner.json"))
                val pauseFile = File(dir, "paused")
                val policyFile = File(dir, "sync-policy")
                val adapter = AndroidClipboard(app)
                val clipboard = object : dev.qlipbod.sync.clipboard.ClipboardAdapter by adapter {
                    override fun write(text: String) {
                        adapter.write(text)
                        update { it.copy(lastReceived = text, lastReceivedAt = System.currentTimeMillis(), status = "received clip") }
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
                    onNotice = { msg -> update { it.copy(status = msg) }; onChange() },
                )
                val holder = arrayOfNulls<DaemonRuntime>(1)
                wifiBinder = WifiBinder(app).also { it.start() }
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
        update {
            it.copy(
                running = r != null,
                fingerprint = d?.identity?.fingerprint?.hex ?: it.fingerprint,
                port = r?.boundPort ?: it.port,
                paused = paused,
                copyListening = copyListening,
                paired = paired,
                connections = connections,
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
            update { it.copy(status = status, error = null, lastSentAt = if (sent) System.currentTimeMillis() else it.lastSentAt) }
            onChange()
        }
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
                        error = null,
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
        start(context)
        val d = daemon ?: run {
            update { it.copy(status = "pair failed", error = "service is not running") }
            onChange()
            return
        }
        update { it.copy(status = "pairing with ${invite.label ?: invite.deviceId}…", error = null) }
        onChange()
        io.execute {
            AppLog.i("pair:start", "device=${invite.deviceId.take(16)} fp=${AppLog.fp(invite.fingerprintHex)} addresses=${invite.addresses.size}")
            if (invite.isExpired(System.currentTimeMillis() / 1000)) {
                AppLog.w("pair:expired")
                update { it.copy(status = "pair failed", error = "the pairing code has expired") }
                refresh(onChange)
                return@execute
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
                for (address in invite.addresses) {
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
                update { it.copy(status = "pair failed", error = failure ?: "could not reach the computer") }
                refresh(onChange)
                return@execute
            }
            if (paired.fingerprint.hex != invite.fingerprintHex) {
                AppLog.e("pair:fingerprint-mismatch", "expected=${AppLog.fp(invite.fingerprintHex)} got=${AppLog.fp(paired.fingerprint.hex)}")
                update { it.copy(status = "pair failed", error = "the computer did not match its pairing code; nothing was trusted") }
                refresh(onChange)
                return@execute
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
                update { it.copy(status = "pair failed", error = e.message ?: "pairing failed") }
            }
            refresh(onChange)
        }
    }

    private const val PAIR_CONNECT_BUDGET_MS = 15_000L
    private const val PAIR_RETRY_PAUSE_MS = 700L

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
                val msg = if (e is PairingFailedException) e.message else (e.message ?: e.toString())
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

    private fun age(epochMs: Long): String = "${((System.currentTimeMillis() - epochMs).coerceAtLeast(0)) / 1000}s"

    private fun update(f: (Snapshot) -> Snapshot) {
        snap.updateAndGet(f)
    }
}
