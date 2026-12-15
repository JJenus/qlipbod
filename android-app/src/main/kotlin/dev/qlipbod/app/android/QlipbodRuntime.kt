package dev.qlipbod.app.android

import android.content.Context
import dev.qlipbod.sync.daemon.DaemonRuntime
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.discovery.DiscoveryService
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
 * In-process Android MVP owner for the sync daemon. Keeps the reusable JVM/Android core
 * (`SyncDaemon`/`DaemonRuntime`) alive while the app/service is running.
 *
 * Background clipboard read is restricted on Android 10+ (plan §8), so measurable proof is
 * explicit/manual send + receive over a paired LAN connection, not silent background capture.
 */
object QlipbodRuntime {
    data class Snapshot(
        val running: Boolean = false,
        val fingerprint: String = "not initialized",
        val port: Int = 0,
        val paused: Boolean = false,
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
    private val snap = AtomicReference(Snapshot())

    fun snapshot(): Snapshot = snap.get()

    fun start(context: Context, onChange: () -> Unit = {}) {
        synchronized(lock) {
            if (runtime != null) return
            val app = context.applicationContext
            val dir = File(app.filesDir, "qlipbod").also { it.mkdirs() }
            dataDir = dir
            try {
                val dirLock = StateDirectoryLock.acquire(dir)
                val identity = FileIdentityStorage(dir).loadOrCreate()
                val trust = TrustStore(JsonTrustStorage(File(dir, "trust.json")))
                val history = ClipHistory(capacity = 50, storage = JsonHistoryStorage(File(dir, "history.json")))
                val clock = SystemMonotonicClock(File(dir, "sequence"))
                val winner = JsonWinnerStorage(File(dir, "winner.json"))
                val pauseFile = File(dir, "paused")
                val policyFile = File(dir, "sync-policy")
                val clipboard = object : dev.qlipbod.sync.clipboard.ClipboardAdapter {
                    private val delegate = AndroidClipboard(app)
                    override fun read(): String? = runCatching { delegate.read() }.getOrNull()
                    override fun write(text: String) {
                        delegate.write(text)
                        update { it.copy(lastReceived = text, lastReceivedAt = System.currentTimeMillis(), status = "received clip") }
                        onChange()
                    }
                }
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
                val noopDiscovery = object : DiscoveryService {
                    override fun advertise(identity: dev.qlipbod.sync.identity.LocalIdentity, port: Int) {}
                    override fun browse(listener: dev.qlipbod.sync.discovery.DiscoveryListener) {}
                    override fun close() {}
                }
                val r = DaemonRuntime(
                    daemon = d,
                    discovery = noopDiscovery,
                    port = 0,
                    initialDials = emptyList(),
                    onStart = {
                        val p = holder[0]?.boundPort ?: 0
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
                        synchronized(lock) { if (runtime === r) { runtime = null; daemon = null; directoryLock = null } }
                        onChange()
                    }
                }
            } catch (e: Exception) {
                update { it.copy(running = false, status = "start failed", error = e.message ?: e.toString()) }
                onChange()
            }
        }
    }

    fun stop(onChange: () -> Unit = {}) {
        val (r, l) = synchronized(lock) {
            val rr = runtime; val ll = directoryLock
            runtime = null; daemon = null; directoryLock = null
            rr to ll
        }
        io.execute {
            runCatching { r?.close() }
            runCatching { l?.close() }
            update { it.copy(running = false, status = "stopped") }
            onChange()
        }
    }

    fun refresh(onChange: () -> Unit = {}) {
        val d = daemon
        val r = runtime
        val dir = dataDir
        val paused = dir?.let { File(it, "paused").exists() } ?: false
        val paired = d?.trustStore?.all()?.map { p -> "${p.label} (${p.fingerprint.hex.take(12)}…)" } ?: emptyList()
        val connections = d?.let { daemonConnections(it) } ?: emptyList()
        update {
            it.copy(
                running = r != null,
                fingerprint = d?.identity?.fingerprint?.hex ?: it.fingerprint,
                port = r?.boundPort ?: it.port,
                paused = paused,
                paired = paired,
                connections = connections,
            )
        }
        onChange()
    }

    fun sendText(text: String, onChange: () -> Unit = {}) {
        val d = daemon ?: run {
            update { it.copy(error = "not running") }; onChange(); return
        }
        io.execute {
            runCatching {
                d.publishManualClip(text)
                update { it.copy(lastSentAt = System.currentTimeMillis(), status = "sent ${text.toByteArray().size} bytes", error = null) }
            }.onFailure { e ->
                update { it.copy(error = e.message ?: e.toString(), status = "send failed") }
            }
            onChange()
        }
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
