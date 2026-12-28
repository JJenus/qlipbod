package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.pairing.PairingWindow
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
import dev.qlipbod.app.linux.pairing.LanAddresses
import dev.qlipbod.app.linux.pairing.PairingAdvertiser
import dev.qlipbod.app.linux.pairing.PairingControl
import dev.qlipbod.app.linux.pairing.PairingControlServer
import dev.qlipbod.app.linux.pairing.TerminalQr
import dev.qlipbod.app.linux.web.JoinServer
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.pairing.InvalidPairingInviteException
import dev.qlipbod.sync.pairing.InviteJoiner
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.settings.SyncSettings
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

    /** Advertise an open typed-PIN pairing window; platforms without mDNS keep the no-op default. */
    fun newPairingAdvertiser(): PairingAdvertiser = PairingAdvertiser.None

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
            is CliCommand.PairListen -> runListen(command, platform.newPairingAdvertiser(), out)
            is CliCommand.Control -> runControl(command, platform, out)
            is CliCommand.Settings -> runSettings(command, out)
            is CliCommand.Join -> runJoin(command, out)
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
        var pairingControl: PairingControlServer? = null
        var runtimeForDial: DaemonRuntime? = null
        try {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            val syncSettings = SyncSettings(File(command.dataDir, SyncSettings.FILE_NAME))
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
                allowSensitive = { syncSettings.syncSensitive },
                historyRetentionDays = { syncSettings.historyRetentionDays },
            )
            if (syncSettings.syncSensitive) out("qlipbod: sync-sensitive is ON: copies marked secret WILL sync (qlipbod settings sync-sensitive off to stop)")
            ownedDaemon = daemon
            pairingControl = PairingControlServer(command.dataDir, state.identity, state.trust, { out("qlipbod: $it") }, advertiser = platform.newPairingAdvertiser(),
                dial = { host, port -> runtimeForDial?.dial(DaemonRuntime.HostPort(host, port)) })
            command.webPort?.let { port ->
                val bind = java.net.InetAddress.getByName(command.webBind)
                val tls = if (!bind.isLoopbackAddress || command.webHost != null)
                    BrowserTls.load(File(command.dataDir, "web")) else null
                browser = BrowserCompanion(daemon, File(command.dataDir, "web"), port, bind, tls, command.webHost, settings = syncSettings)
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
                    try { liveStatus?.close() } finally { try { browser?.close() } finally { try { pairingControl?.close() } finally { lock.close() } } }
                },
                onClipboardMode = { native ->
                    out("qlipbod: clipboard mode: ${if (native) "native events" else "polling fallback"}")
                },
                onStart = {
                    // A separate `status` process has no control channel; it reads this
                    // heartbeat instead of guessing (plan §13). Bound port is known here.
                    val started = checkNotNull(runtime) { "runtime must exist before start()" }
                    runtimeForDial = started
                    pairingControl?.start()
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
            pairingControl?.close()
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

    /**
     * `qlipbod settings [sync-sensitive on|off]`: clips that a password manager marked secret stay on this device unless
     * the user opts in here. The running daemon re-reads the file about once a second, so no restart is needed.
     */
    internal fun runSettings(command: CliCommand.Settings, out: (String) -> Unit): Int {
        val settings = SyncSettings(File(command.dataDir, SyncSettings.FILE_NAME))
        if (command.value != null) {
            val enable = command.value == "on"
            settings.setSyncSensitive(enable)
            out(
                if (enable) "qlipbod: sync-sensitive ON: copies marked secret (password managers, one-time codes) now sync to paired devices and may appear in clip history; a running daemon picks this up within a second"
                else "qlipbod: sync-sensitive off: copies marked secret stay on this device",
            )
        } else {
            val on = settings.syncSensitive
            out("qlipbod: sync-sensitive ${if (on) "on" else "off"} (copies marked secret by password managers ${if (on) "DO" else "do not"} sync)")
        }
        return EXIT_OK
    }

    /**
     * `qlipbod join '<link>'`: pair with a phone that issued an invite (the reverse of `pair --listen`). The phone is the one
     * waiting; this computer connects, proves it holds the one-time secret, and checks it reached the phone the link named.
     * A running daemon does the exchange itself (it owns the identity and trust store) and dials the phone straight away.
     */
    internal fun runJoin(command: CliCommand.Join, out: (String) -> Unit): Int {
        val invite = try {
            PairingInvite.parse(command.link, allowLoopback = command.allowLoopback)
        } catch (error: InvalidPairingInviteException) {
            out("qlipbod: ${error.message}")
            return EXIT_FAILURE
        }
        if (invite.isExpired(System.currentTimeMillis() / 1000, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS)) {
            out("qlipbod: that link has expired; open a new one on the phone")
            return EXIT_FAILURE
        }
        return if (StateDirectoryLock.isHeld(command.dataDir)) joinViaDaemon(command, out) else joinLocally(command, invite, out)
    }

    private fun joinLocally(command: CliCommand.Join, invite: PairingInvite, out: (String) -> Unit): Int =
        StateDirectoryLock.acquire(command.dataDir).use {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            out("qlipbod: connecting to ${invite.label ?: "the phone"}...")
            when (val result = InviteJoiner.join(invite, state.identity)) {
                is InviteJoiner.Result.Paired -> {
                    val label = invite.label ?: result.peer.deviceId.value
                    state.trust.add(TrustedPeer(result.peer.fingerprint, label, System.currentTimeMillis(), result.peer.deviceId))
                    out("qlipbod: paired with ${safeLabel(label)}. Start the daemon (qlipbod start) and it connects on its own; if multicast is blocked: qlipbod start --connect ${result.address}:${invite.syncPort}")
                    EXIT_OK
                }
                is InviteJoiner.Result.Failed -> {
                    out("qlipbod: ${friendlyJoinFailure(result)}")
                    EXIT_FAILURE
                }
            }
        }

    private fun joinViaDaemon(command: CliCommand.Join, out: (String) -> Unit): Int {
        val id = PairingControl.newRequestId()
        PairingControl.clearResult(command.dataDir)
        PairingControl.writeJoin(command.dataDir, PairingControl.JoinRequest(id, command.link, command.allowLoopback, System.currentTimeMillis() / 1000))
        out("qlipbod: asking the running daemon to connect to the phone...")
        return withRequestCleanup(command.dataDir, id) {
            when (val result = PairingControl.awaitResult(command.dataDir, id, 45_000)) {
                null -> {
                    out("qlipbod: the running daemon did not answer; is it an older build? Stop it and run join again")
                    EXIT_FAILURE
                }
                else -> if (result["status"] == "paired") {
                    out("qlipbod: paired with ${safeLabel(result["device"] ?: "the phone")}; connecting")
                    EXIT_OK
                } else {
                    out("qlipbod: ${result["detail"] ?: "joining failed"}")
                    EXIT_FAILURE
                }
            }
        }
    }

    private fun friendlyJoinFailure(result: InviteJoiner.Result.Failed): String =
        if (result.unreachable) "could not reach the phone. Check that both are on the same Wi-Fi and the phone still shows the code (it is valid for 2 minutes)."
        else "joining failed (${result.reason}); open a new code on the phone and try again"

    /** The addresses a scan-to-pair link advertises; a test seam so tests do not depend on the host's network. */
    internal var lanAddresses: () -> List<String> = { LanAddresses.ipv4() }

    private const val INVITE_TTL_SECONDS = 120
    private const val MAX_INVITE_ADDRESSES = 3

    /** How long the daemon gets to bind the pairing port before the CLI gives up (it polls every 250 ms). */
    private const val WINDOW_OPEN_TIMEOUT_MS = 10_000L

    /** An explicit PIN or --no-qr keeps the typed-PIN flow; otherwise the phone scans a QR (docs/seamless-sync-plan.md). */
    internal fun runListen(command: CliCommand.PairListen, out: (String) -> Unit): Int =
        runListen(command, PairingAdvertiser.None, out)

    internal fun runListen(command: CliCommand.PairListen, advertiser: PairingAdvertiser, out: (String) -> Unit): Int =
        if (command.pin == null && command.qr) runInviteListen(command, out) else runPinListen(command, advertiser, out)

    private fun runInviteListen(command: CliCommand.PairListen, out: (String) -> Unit): Int {
        val addresses = command.addresses.ifEmpty { lanAddresses() }
        if (addresses.isEmpty()) {
            out("qlipbod: no LAN IPv4 address found; join a network, or use 'pair --listen --no-qr' and type the PIN")
            return EXIT_FAILURE
        }
        val secret = PairingControl.newSecret()
        return try {
            if (StateDirectoryLock.isHeld(command.dataDir)) inviteViaDaemon(command, addresses, secret, out)
            else inviteLocally(command, addresses, secret, out)
        } catch (error: java.io.IOException) {
            out("qlipbod: could not open the pairing port (${error.message})")
            EXIT_FAILURE
        } catch (error: IllegalArgumentException) {
            out("qlipbod: could not build a pairing link (${error.message})")
            EXIT_FAILURE
        }
    }

    private fun inviteLocally(command: CliCommand.PairListen, addresses: List<String>, secret: String, out: (String) -> Unit): Int =
        StateDirectoryLock.acquire(command.dataDir).use {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            PairingWindow(state.identity, state.trust, command.pairingPort, secret, INVITE_TTL_SECONDS * 1000L, retryOnFailure = true).use { window ->
                val join = if (command.joinPort > 0) runCatching { JoinServer(command.joinPort, { File(command.dataDir, "qlipbod.apk").takeIf { it.isFile } }) }.getOrNull() else null
                try {
                    val invite = inviteFor(state.identity, addresses, command, window.port, secret)
                    showInvite(invite, join?.let { invite.toJoinUrl(invite.addresses.first(), it.port) }, command.joinPort, out)
                    reportOutcome(window.await(), out)
                } finally {
                    join?.close()
                }
            }
        }

    /** The daemon owns the state lock, so it opens the window (PairingControlServer) and the CLI waits for its answer. */
    private fun inviteViaDaemon(command: CliCommand.PairListen, addresses: List<String>, secret: String, out: (String) -> Unit): Int {
        val identity = FileIdentityStorage(command.dataDir).loadOrCreate()
        val invite = inviteFor(identity, addresses, command, command.pairingPort, secret)
        val id = PairingControl.newRequestId()
        PairingControl.clearResult(command.dataDir)
        PairingControl.write(command.dataDir, PairingControl.Request(id, secret, INVITE_TTL_SECONDS, command.pairingPort, joinPort = command.joinPort))
        return withRequestCleanup(command.dataDir, id) {
            out("qlipbod: asking the running daemon to open the pairing window")
            val opened = PairingControl.awaitResult(command.dataDir, id, WINDOW_OPEN_TIMEOUT_MS) { it == "open" || it == "failed" }
            if (opened == null || opened["status"] != "open") return@withRequestCleanup reportDaemonResult(opened, out)
            val joinUrl = if (opened["join"] == "ok") invite.toJoinUrl(invite.addresses.first(), command.joinPort) else null
            showInvite(invite, joinUrl, command.joinPort, out)
            reportDaemonResult(PairingControl.awaitResult(command.dataDir, id, (INVITE_TTL_SECONDS + 15) * 1000L), out)
        }
    }

    /**
     * Runs [block] with our request withdrawn if we give up, fail, or are interrupted (Ctrl-C), so a request carrying a
     * secret never lingers for a daemon that starts later. Only our own request id is removed.
     */
    private fun <T> withRequestCleanup(directory: File, id: String, block: () -> T): T {
        val hook = Thread { PairingControl.deleteRequest(directory, id) }
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        try {
            return block()
        } finally {
            runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
            PairingControl.deleteRequest(directory, id)
        }
    }

    private fun reportDaemonResult(result: Map<String, String>?, out: (String) -> Unit): Int = when (result?.get("status")) {
        "paired" -> {
            out("qlipbod: paired with ${safeLabel(result["device"] ?: "device")} (${result["fingerprint"]}); the phone connects on its own")
            EXIT_OK
        }
        "expired" -> {
            out("qlipbod: pairing window expired without a successful pairing; nothing was trusted")
            EXIT_FAILURE
        }
        "failed" -> {
            out("qlipbod: pairing failed (${result["detail"] ?: "unknown reason"}); window closed")
            EXIT_FAILURE
        }
        else -> {
            out("qlipbod: the running daemon did not answer; is it an older build? Stop it, or use 'pair --listen --no-qr'")
            EXIT_FAILURE
        }
    }

    private fun inviteFor(identity: LocalIdentity, addresses: List<String>, command: CliCommand.PairListen, pairingPort: Int, secret: String) =
        PairingInvite(
            deviceId = identity.deviceId.value,
            fingerprintHex = identity.fingerprint.hex,
            addresses = addresses.take(MAX_INVITE_ADDRESSES), // fewer addresses keep the QR small enough for a terminal
            syncPort = command.syncPort,
            pairingPort = pairingPort,
            secret = secret,
            expiresAtEpochSeconds = System.currentTimeMillis() / 1000 + INVITE_TTL_SECONDS,
            label = hostLabel(),
        )

    private fun hostLabel(): String? = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()
        ?.filter { it.isLetterOrDigit() || it in "-_. " }?.take(24)?.takeIf { it.isNotEmpty() }

    /**
     * The QR carries the join page URL when the page is up, so any camera app opens something useful even with no Qlipbod
     * installed; otherwise it carries the app-only link. The `qlipbod://` link line is always printed (adb, no camera).
     */
    private fun showInvite(invite: PairingInvite, joinUrl: String?, joinPort: Int, out: (String) -> Unit) {
        val qr = TerminalQr.render(joinUrl ?: invite.toUri()).lines()
        out("qlipbod: scan this QR code with the phone's camera or the Qlipbod app (valid $INVITE_TTL_SECONDS seconds; it needs ${qr.size} terminal rows, enlarge the window if it looks cut off)")
        qr.forEach(out)
        if (joinUrl != null) out("qlipbod: join page (opens the app, or helps install it): $joinUrl")
        else if (joinPort > 0) out("qlipbod: the join page could not start on port $joinPort; the code opens the app directly (use --join-port to pick another)")
        out("qlipbod: no camera? open this link on the phone: ${invite.toUri()}")
        out("qlipbod: pairing on ${invite.addresses.joinToString()} port ${invite.pairingPort}; waiting for the phone...")
        out("qlipbod: if the phone cannot connect, check that both are on the same network and that the firewall allows TCP ${invite.pairingPort}, ${invite.syncPort}${if (joinUrl != null) " and $joinPort" else ""} (ufw: sudo ufw allow ${invite.pairingPort}/tcp)")
    }

    private fun reportOutcome(outcome: PairingWindow.Outcome, out: (String) -> Unit): Int = when (outcome) {
        is PairingWindow.Outcome.Paired -> {
            out("qlipbod: paired with ${safeLabel(outcome.peer.deviceId.value)} (${outcome.peer.fingerprint.hex}); start the daemon and the phone connects on its own")
            EXIT_OK
        }
        is PairingWindow.Outcome.Expired -> {
            out("qlipbod: pairing window expired without a successful scan; nothing was trusted")
            EXIT_FAILURE
        }
        is PairingWindow.Outcome.Failed -> {
            out("qlipbod: pairing failed (${outcome.reason}); window closed")
            EXIT_FAILURE
        }
        PairingWindow.Outcome.Closed -> {
            out("qlipbod: pairing window closed")
            EXIT_FAILURE
        }
    }

    /**
     * Typed-PIN window: one attempt, then the port closes (§4/§10). The window also advertises itself over mDNS so the
     * phone app can list this computer and ask only for the PIN (S10). While a daemon runs, it hosts the window.
     */
    private fun runPinListen(command: CliCommand.PairListen, advertiser: PairingAdvertiser, out: (String) -> Unit): Int {
        val pin = command.pin ?: java.security.SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
        return if (StateDirectoryLock.isHeld(command.dataDir)) pinViaDaemon(command, pin, out)
        else pinLocally(command, pin, advertiser, out)
    }

    private fun pinLocally(command: CliCommand.PairListen, pin: String, advertiser: PairingAdvertiser, out: (String) -> Unit): Int =
        StateDirectoryLock.acquire(command.dataDir).use {
            val state = QlipbodState.at(command.dataDir, quarantineNotice(out))
            ServerSocket(command.pairingPort).use { server ->
                server.soTimeout = 120_000
                out("qlipbod: pairing port ${server.localPort}; PIN $pin; one attempt, expires in 120 seconds")
                val advert = runCatching { advertiser.advertise(state.identity, server.localPort) }.getOrNull()
                try {
                    val peer = PairingTransport.responder(server, state.identity, pin)
                    state.trust.add(TrustedPeer(peer.fingerprint, peer.deviceId.value, System.currentTimeMillis(), peer.deviceId))
                    out("qlipbod: paired with ${safeLabel(peer.deviceId.value)} (${peer.fingerprint.hex})")
                    EXIT_OK
                } catch (error: Exception) {
                    out("qlipbod: pairing failed (${error.message}); listener closed")
                    EXIT_FAILURE
                } finally {
                    runCatching { advert?.close() }
                }
            }
        }

    private fun pinViaDaemon(command: CliCommand.PairListen, pin: String, out: (String) -> Unit): Int {
        if (command.pairingPort !in 1..65535) {
            out("qlipbod: a running daemon needs an explicit --pairing-port")
            return EXIT_FAILURE
        }
        val id = PairingControl.newRequestId()
        PairingControl.clearResult(command.dataDir)
        PairingControl.write(command.dataDir, PairingControl.Request(id, pin, INVITE_TTL_SECONDS, command.pairingPort, nearby = true))
        return withRequestCleanup(command.dataDir, id) {
            val opened = PairingControl.awaitResult(command.dataDir, id, WINDOW_OPEN_TIMEOUT_MS) { it == "open" || it == "failed" }
            if (opened == null || opened["status"] != "open") return@withRequestCleanup reportDaemonResult(opened, out)
            out("qlipbod: pairing port ${command.pairingPort}; PIN $pin; one attempt, expires in $INVITE_TTL_SECONDS seconds (hosted by the running daemon)")
            reportDaemonResult(PairingControl.awaitResult(command.dataDir, id, (INVITE_TTL_SECONDS + 15) * 1000L), out)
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
                out("sync-sensitive: ${if (SyncSettings(File(command.dataDir, SyncSettings.FILE_NAME)).syncSensitive) "on (secret copies sync)" else "off (secret copies stay local)"}")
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
