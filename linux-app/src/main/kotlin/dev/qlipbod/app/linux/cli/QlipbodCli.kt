package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.daemon.DaemonRuntime
import dev.qlipbod.sync.daemon.LiveStatus
import dev.qlipbod.sync.daemon.LiveStatusStore
import dev.qlipbod.sync.daemon.LiveStatusWriter
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.discovery.DiscoveryStatus
import dev.qlipbod.sync.engine.SystemMonotonicClock
import dev.qlipbod.sync.history.ClipHistory
import dev.qlipbod.sync.identity.GeneratedIdentity
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.storage.FileIdentityStorage
import dev.qlipbod.sync.storage.JsonHistoryStorage
import dev.qlipbod.sync.storage.JsonTrustStorage
import dev.qlipbod.sync.storage.JsonWinnerStorage
import dev.qlipbod.sync.storage.QuarantinedState
import dev.qlipbod.sync.storage.SecureFiles
import dev.qlipbod.sync.storage.StateDirectoryLock
import dev.qlipbod.sync.storage.StateQuarantine
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.io.File
import java.net.ServerSocket
import dev.qlipbod.app.linux.web.BrowserCompanion
import dev.qlipbod.app.linux.web.BrowserTls
import dev.qlipbod.sync.crypto.Fingerprint

/**
 * The platform halves the CLI cannot mock on its own: the clipboard and discovery
 * bindings. Tests inject fakes; the real [main] wires `xclip` + JmDNS.
 */
interface QlipbodPlatform {
    fun newClipboard(): ClipboardAdapter
    fun newDiscovery(): DiscoveryService

    /** Release platform resources (e.g. the shared JmDNS instance); called at shutdown. */
    fun close() = Unit

    fun diagnostics(): List<String> = listOf("clipboard: platform adapter", "discovery: platform adapter")
}

/**
 * The daemon's persistent state in a data directory (plan §8): a long-lived identity
 * whose fingerprint survives restarts, the fingerprint-pinned trust store, and the
 * bounded history. Reconstructed unchanged on every boot.
 */
class QlipbodState private constructor(
    val identity: GeneratedIdentity,
    val trust: TrustStore,
    val history: ClipHistory,
) {
    companion object {
        fun at(dataDir: File, onQuarantine: (QuarantinedState) -> Unit = {}): QlipbodState {
            val identity = FileIdentityStorage(dataDir).loadOrCreate()
            val trust = TrustStore(JsonTrustStorage(File(dataDir, "trust.json"), onQuarantine))
            val history = ClipHistory(capacity = 50,
                storage = JsonHistoryStorage(File(dataDir, "history.json"), onQuarantine))
            return QlipbodState(identity, trust, history)
        }
    }
}

/** The `qlipbod` command surface: parse, dispatch, and interpret each command. */
object QlipbodCli {
    const val EXIT_OK = 0
    const val EXIT_FAILURE = 1

    fun run(
        args: Array<String>,
        platform: QlipbodPlatform,
        out: (String) -> Unit = ::println,
        readPin: () -> String? = defaultPinPrompt,
    ): Int = try {
        when (val command = parseCli(args)) {
            is CliCommand.Help -> {
                out(CliUsage)
                EXIT_OK
            }

            is CliCommand.Error -> {
                out("qlipbod: ${command.message}")
                out(CliUsage)
                EXIT_FAILURE
            }

            is CliCommand.Start -> runStart(command, platform, out)
            is CliCommand.Pair -> runPair(command, out, readPin)
            is CliCommand.PairListen -> runListen(command, out)
            is CliCommand.Control -> runControl(command, platform, out)
            is CliCommand.BrowserInit -> StateDirectoryLock.acquire(command.dataDir).use {
                val directory = File(command.dataDir, "web")
                BrowserTls.initialize(directory, command.hosts)
                out("qlipbod: browser CA: ${File(directory, "browser-ca.crt").absolutePath}")
                out("qlipbod: verify CA SHA-256: ${Fingerprint.of(File(directory, "browser-ca.crt").readBytes()).hex}")
                out("qlipbod: transfer this public CA securely and explicitly trust it on your phone; never share the .p12/password files")
                out("qlipbod: then start --web --web-bind 0.0.0.0 --web-host ${command.hosts.first()}")
                EXIT_OK
            }
        }
    } catch (error: Exception) {
        out("qlipbod: ${error.message ?: "operation failed"}")
        EXIT_FAILURE
    }

    /**
     * Wire up a running [DaemonRuntime] for the `start` command. Exposed for tests so a
     * runtime built exactly like the CLI's can be closed deterministically.
     */
    internal fun buildRuntime(
        command: CliCommand.Start,
        platform: QlipbodPlatform,
        out: (String) -> Unit,
    ): DaemonRuntime {
        val lock = StateDirectoryLock.acquire(command.dataDir)
        var browser: BrowserCompanion? = null
        var ownedDaemon: SyncDaemon? = null
        var runtime: DaemonRuntime? = null
        var liveStatus: LiveStatusWriter? = null
        try {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            val daemon = SyncDaemon(
                identity = state.identity,
                trustStore = state.trust,
                clock = SystemMonotonicClock(File(command.dataDir, "sequence")),
                history = state.history,
                clipboard = platform.newClipboard(),
                isPaused = { File(command.dataDir, "paused").exists() },
                policyToken = { runCatching { File(command.dataDir, "sync-policy").readText().take(128) }.getOrDefault("") },
                onNotice = { out("qlipbod: $it") },
                winnerStorage = JsonWinnerStorage(File(command.dataDir, "winner.json")),
            )
            ownedDaemon = daemon
            command.webPort?.let { port ->
                val bind = java.net.InetAddress.getByName(command.webBind)
                val tls = if (!bind.isLoopbackAddress || command.webHost != null)
                    BrowserTls.load(File(command.dataDir, "web")) else null
                browser = BrowserCompanion(daemon, File(command.dataDir, "web"), port, bind, tls, command.webHost)
            }
            return DaemonRuntime(
                daemon = daemon,
                discovery = platform.newDiscovery(),
                port = command.syncPort,
                pollIntervalMs = command.pollIntervalMs,
                initialDials = command.connect?.let { listOf(DaemonRuntime.HostPort(it.host, it.port)) } ?: emptyList(),
                onStatus = { status -> out("qlipbod: ${status.describe()}") },
                onDialFailure = { address, error ->
                    out("qlipbod: could not connect ${address.host}:${address.port} (${error.message}); " +
                        "will retry while the device remains paired.")
                },
                onClose = {
                    try { liveStatus?.close() } finally { try { browser?.close() } finally { lock.close() } }
                },
                onClipboardMode = { native ->
                    out("qlipbod: clipboard mode: ${if (native) "native events" else "polling fallback"}")
                },
                onStart = {
                    // A separate `status` process has no control channel; it reads this
                    // heartbeat instead of guessing (plan §13). Bound port is known here.
                    val started = checkNotNull(runtime) { "runtime must exist before start()" }
                    liveStatus = LiveStatusWriter(
                        store = LiveStatusStore(File(command.dataDir, "runtime-status.json")),
                        sample = {
                            LiveStatus(
                                daemonFingerprint = started.daemon.identity.fingerprint.hex,
                                syncPort = started.boundPort,
                                paused = File(command.dataDir, "paused").exists(),
                                connections = started.daemon.connectedSessions(),
                                heartbeatEpochMillis = System.currentTimeMillis(),
                            )
                        },
                    ).start()
                    browser?.let { companion ->
                        companion.start()
                        out("qlipbod: private browser controls (do not share this owner link): ${companion.ownerUrl}")
                        out("qlipbod: browser mode is foreground/manual; create phone invites from the local controls")
                    }
                },
            ).also { runtime = it }
        } catch (error: Exception) {
            liveStatus?.close()
            browser?.close()
            ownedDaemon?.close()
            lock.close()
            throw error
        }
    }

    private fun runStart(command: CliCommand.Start, platform: QlipbodPlatform, out: (String) -> Unit): Int {
        val runtime = try {
            buildRuntime(command, platform, out)
        } catch (e: Exception) {
            out("qlipbod: could not start the daemon (${e.message})")
            platform.close()
            return EXIT_FAILURE
        }
        val shutdown = Thread {
            try { runtime.close() } finally { platform.close() }
        }
        Runtime.getRuntime().addShutdownHook(shutdown)
        try {
            runtime.start()
            out("qlipbod: listening for sync on 0.0.0.0:${runtime.boundPort} as " +
                "${safeLabel(runtime.daemon.identity.deviceId.value)} (${runtime.daemon.identity.fingerprint.hex})")
            runtime.awaitTermination()
            return EXIT_OK
        } finally {
            runtime.close()
            platform.close()
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
        }
    }

    private fun runPair(command: CliCommand.Pair, out: (String) -> Unit, readPin: () -> String?): Int {
        val pin = command.pin ?: readPin()
        if (pin.isNullOrEmpty()) {
            out("qlipbod: no PIN given — pass --pin <pin> or provide it at the prompt")
            return EXIT_FAILURE
        }
        return StateDirectoryLock.acquire(command.dataDir).use {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            try {
                val peer = PairingTransport.initiator(command.host, command.pairingPort, state.identity, pin)
                state.trust.add(TrustedPeer(peer.fingerprint, peer.deviceId.value, System.currentTimeMillis(), peer.deviceId))
                out("qlipbod: paired with ${safeLabel(peer.deviceId.value)} (${peer.fingerprint.hex}). " +
                    "The fingerprint is pinned in the trust store; start the daemon to sync.")
                EXIT_OK
            } catch (e: PairingFailedException) {
                out("qlipbod: pairing with ${command.host}:${command.pairingPort} failed: ${e.message}")
                EXIT_FAILURE
            }
        }
    }

    /** One explicit consent window, one attempt, then the pairing port is closed (§4/§10). */
    internal fun runListen(command: CliCommand.PairListen, out: (String) -> Unit): Int =
        StateDirectoryLock.acquire(command.dataDir).use {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            val pin = command.pin ?: java.security.SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
            ServerSocket(command.pairingPort).use { server ->
                server.soTimeout = 120_000
                out("qlipbod: pairing port ${server.localPort}; PIN $pin; one attempt, expires in 120 seconds")
                try {
                    val peer = PairingTransport.responder(server, state.identity, pin)
                    state.trust.add(TrustedPeer(peer.fingerprint, peer.deviceId.value, System.currentTimeMillis(), peer.deviceId))
                    out("qlipbod: paired with ${safeLabel(peer.deviceId.value)} (${peer.fingerprint.hex})")
                    EXIT_OK
                } catch (error: Exception) {
                    out("qlipbod: pairing failed (${error.message}); listener closed")
                    EXIT_FAILURE
                }
            }
        }

    private fun runControl(command: CliCommand.Control, platform: QlipbodPlatform, out: (String) -> Unit): Int {
        val paused = File(command.dataDir, "paused")
        val quarantineNotice = quarantineNotice(out)
        // Copies kept by an earlier run: the load-time notice is gone from the terminal by now.
        val recoveredEarlier = quarantinedState(command.dataDir)
        when (command.action) {
            "pause" -> {
                SecureFiles.write(paused, "paused\n")
                SecureFiles.write(File(command.dataDir, "sync-policy"), java.util.UUID.randomUUID().toString())
                out("qlipbod: sync paused")
            }
            "resume" -> {
                SecureFiles.write(File(command.dataDir, "sync-policy"), java.util.UUID.randomUUID().toString())
                java.nio.file.Files.deleteIfExists(paused.toPath())
                out("qlipbod: sync resumed; clipboard baseline will be reset before sending new copies")
            }
            "status" -> {
                val identity = FileIdentityStorage(command.dataDir).load()
                out("qlipbod: ${if (paused.exists()) "sync paused" else "sync enabled"}; state: ${command.dataDir.absolutePath}")
                out("identity: ${identity?.fingerprint?.hex ?: "not initialized or corrupt"}")
                val peers = JsonTrustStorage(File(command.dataDir, "trust.json"), quarantineNotice).load()
                out("paired devices: ${peers.size}")
                describeLiveStatus(command.dataDir, peers, out)
                recoveredEarlier.forEach { out("qlipbod: recovered state file kept as ${it.name}; nothing was deleted") }
            }
            "devices" -> {
                val peers = JsonTrustStorage(File(command.dataDir, "trust.json"), quarantineNotice).load()
                if (peers.isEmpty()) out("qlipbod: no paired devices")
                peers.forEach { out("${it.fingerprint.hex}  ${safeLabel(it.label)}") }
                recoveredEarlier.forEach { out("qlipbod: recovered state file kept as ${it.name}; nothing was deleted") }
            }
            "unpair" -> StateDirectoryLock.acquire(command.dataDir).use {
                val trust = TrustStore(JsonTrustStorage(File(command.dataDir, "trust.json"), quarantineNotice))
                out(if (trust.remove(checkNotNull(command.fingerprint))) "qlipbod: peer removed" else "qlipbod: peer not found")
            }
            "doctor" -> {
                platform.diagnostics().forEach(out)
                out("state dir: ${command.dataDir.absolutePath}")
                // Validate the state files here too: a corrupt store that has not been loaded
                // yet is exactly what `doctor` exists to report, and loading never writes.
                JsonTrustStorage(File(command.dataDir, "trust.json"), quarantineNotice).load()
                JsonHistoryStorage(File(command.dataDir, "history.json"), quarantineNotice).load()
                val recovered = quarantinedState(command.dataDir)
                if (recovered.isEmpty()) {
                    out("state files: no quarantine copies")
                } else {
                    recovered.forEach {
                        out("state files: quarantine copy ${it.name} " +
                            "(the unreadable original was kept for recovery, not deleted)")
                    }
                }
            }
        }
        return EXIT_OK
    }

    private val defaultPinPrompt: () -> String? = {
        @Suppress("DEPRECATION")
        System.console()?.readPassword("qlipbod PIN: ")?.concatToString()
    }

    /** A quarantine is never silent: the owner has to know pairings/history went missing (plan §13). */
    private fun quarantineNotice(out: (String) -> Unit): (QuarantinedState) -> Unit = { recovered ->
        out("qlipbod: warning: ${recovered.file.name} is unreadable (${recovered.reason}); " +
            "kept as ${recovered.backup.name} and loaded as empty")
    }

    /** Coarse on purpose: a heartbeat is 5s, so second-level precision would overstate it. */
    private fun activityAge(ageMs: Long): String = "${(ageMs.coerceAtLeast(0)) / 1000}s"

    private fun quarantinedState(dataDir: File): List<File> =
        listOf("trust.json", "history.json").flatMap { StateQuarantine.find(File(dataDir, it)) }

    /**
     * Live state is only claimed when the owner lock and a fresh heartbeat agree: the lock
     * proves *a* daemon owns the directory, the heartbeat proves it is still making progress
     * and was not left behind by an unclean exit (plan §13).
     */
    private fun describeLiveStatus(dataDir: File, peers: List<TrustedPeer>, out: (String) -> Unit) {
        val live = LiveStatusStore(File(dataDir, "runtime-status.json")).read()
        val now = System.currentTimeMillis()
        if (!StateDirectoryLock.isHeld(dataDir)) {
            val abandoned = live?.let { "; last heartbeat ${it.ageMs(now) / 1000}s ago (stale)" } ?: ""
            out("daemon: not running$abandoned; persisted state only")
            return
        }
        if (live == null || live.isStale(now)) {
            out("daemon: running; live state unavailable (no fresh heartbeat)")
            return
        }
        out("daemon: running; heartbeat ${live.ageMs(now) / 1000}s ago; sync port ${live.syncPort}" +
            (if (live.paused) "; sync paused" else ""))
        if (live.connections.isEmpty()) {
            out("connections: none connected")
            return
        }
        out("connections: ${live.connections.size} connected")
        live.connections.forEach { connection ->
            // The file is owner-only, but status output is a terminal: never echo raw bytes.
            val label = peers.firstOrNull { it.fingerprint.hex == connection.fingerprint }?.label
            val connected = activityAge(now - connection.connectedSinceEpochMillis)
            val clips = connection.lastActivityEpochMillis
                ?.let { "last activity ${activityAge(now - it)} ago" }
                ?: "no clips yet"
            val received = connection.lastReceivedAtEpochMillis?.let { "received ${activityAge(now - it)} ago" }
            val sent = connection.lastSentAtEpochMillis?.let { "sent ${activityAge(now - it)} ago" }
            val detail = listOfNotNull(received, sent).joinToString(", ").let { if (it.isEmpty()) "" else "; $it" }
            out("  ${safeLabel(connection.fingerprint)}" +
                (if (label != null) "  ${safeLabel(label)}" else "") +
                "  connected $connected; $clips$detail")
        }
    }
}

private fun safeLabel(value: String): String = value.take(120).map { if (it.isISOControl()) '?' else it }.joinToString("")

private fun DiscoveryStatus.describe(): String = when (this) {
    is DiscoveryStatus.Paired -> "found paired device ${safeLabel(device.label)} (${peer.fingerprint.hex}); checking compatible connection"
    is DiscoveryStatus.Unpaired -> "found unpaired device ${safeLabel(device.label)}; not connecting (pair it first)"
}
