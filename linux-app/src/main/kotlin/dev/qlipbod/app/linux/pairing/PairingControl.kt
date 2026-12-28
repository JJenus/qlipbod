package dev.qlipbod.app.linux.pairing

import dev.qlipbod.sync.pairing.InvalidPairingInviteException
import dev.qlipbod.sync.pairing.InviteJoiner
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.pairing.PairingWindow
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.app.linux.web.JoinServer
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.storage.SecureFiles
import dev.qlipbod.sync.trust.TrustStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * File-based hand-off between `qlipbod pair --listen` and a running daemon (docs/seamless-sync-plan.md, S3).
 * The daemon owns the state directory lock, so the CLI cannot pair on its own while it runs; instead the CLI
 * drops a request, the daemon opens a [PairingWindow] against its live trust store, and reports back. Both files
 * are owner-only (`SecureFiles`), carry no clipboard data, and the request holding the secret is deleted as soon
 * as the daemon reads it. Same pattern as the live-status heartbeat (§13): no listening control socket.
 */
internal object PairingControl {
    const val REQUEST_FILE = "pair-request.properties"
    const val RESULT_FILE = "pair-result.properties"
    const val JOIN_FILE = "join-request.properties"
    const val MIN_TTL_SECONDS = 10
    const val MAX_TTL_SECONDS = 300

    /** A request older than this is stale: the CLI has long given up, and its secret may be on screen. */
    const val MAX_REQUEST_AGE_SECONDS = 20L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val ID = Regex("[A-Za-z0-9]{1,64}")
    private val SECRET = Regex("[A-Za-z0-9]{6,64}")

    /** [nearby]: a typed-PIN window: one attempt, and advertised over mDNS for the phone's nearby list. */
    data class Request(
        val id: String,
        val secret: String,
        val ttlSeconds: Int,
        val pairingPort: Int,
        val nearby: Boolean = false,
        /** When the CLI wrote it; a daemon that finds an older request (it started later) must not act on it. */
        val issuedAtEpochSeconds: Long = System.currentTimeMillis() / 1000,
        /** Port for the HTTP join page while a QR window is open; 0 means none. */
        val joinPort: Int = 0,
    )

    private val random = SecureRandom()

    /** 20 base32 characters, about 100 bits: a failed guess cannot be turned into a win. */
    fun newSecret(): String = randomText(20)

    fun newRequestId(): String = randomText(12)

    private fun randomText(length: Int): String =
        buildString { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    fun write(directory: File, request: Request) {
        SecureFiles.write(
            File(directory, REQUEST_FILE),
            "id=${request.id}\nsecret=${request.secret}\nttl=${request.ttlSeconds}\nport=${request.pairingPort}\nnearby=${if (request.nearby) 1 else 0}\nissued=${request.issuedAtEpochSeconds}\njoin=${request.joinPort}\n",
        )
    }

    /** Null for anything malformed or out of bounds; the caller discards it. */
    fun readRequest(file: File): Request? {
        val values = parse(file) ?: return null
        val id = values["id"]?.takeIf { ID.matches(it) } ?: return null
        val secret = values["secret"]?.takeIf { SECRET.matches(it) } ?: return null
        val ttl = values["ttl"]?.toIntOrNull()?.takeIf { it in MIN_TTL_SECONDS..MAX_TTL_SECONDS } ?: return null
        val port = values["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val issued = values["issued"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return Request(id, secret, ttl, port, nearby = values["nearby"] == "1", issuedAtEpochSeconds = issued,
            joinPort = values["join"]?.toIntOrNull()?.takeIf { it in 0..65535 } ?: 0)
    }

    fun writeResult(directory: File, id: String, status: String, fingerprint: String? = null, device: String? = null, detail: String? = null, join: String? = null) {
        fun clean(value: String) = value.replace('\n', ' ').replace('\r', ' ')
        val text = buildString {
            append("id=").append(clean(id)).append('\n')
            append("status=").append(clean(status)).append('\n')
            fingerprint?.let { append("fingerprint=").append(clean(it)).append('\n') }
            device?.let { append("device=").append(clean(it)).append('\n') }
            detail?.let { append("detail=").append(clean(it)).append('\n') }
            join?.let { append("join=").append(clean(it)).append('\n') }
        }
        SecureFiles.write(File(directory, RESULT_FILE), text)
    }

    /** Withdraw our own request (CLI gave up or was interrupted) without touching a newer one written by another run. */
    fun deleteRequest(directory: File, id: String) {
        val file = File(directory, REQUEST_FILE)
        if (parse(file)?.get("id") == id) runCatching { Files.deleteIfExists(file.toPath()) }
    }

    /** `qlipbod join` against a running daemon: the daemon holds the identity and trust store, so it performs the exchange. */
    data class JoinRequest(val id: String, val link: String, val allowLoopback: Boolean, val issuedAtEpochSeconds: Long)

    fun writeJoin(directory: File, request: JoinRequest) {
        SecureFiles.write(
            File(directory, JOIN_FILE),
            "id=${request.id}\nlink=${request.link}\nloopback=${if (request.allowLoopback) 1 else 0}\nissued=${request.issuedAtEpochSeconds}\n",
        )
    }

    fun readJoin(file: File): JoinRequest? {
        val values = parse(file) ?: return null
        val id = values["id"]?.takeIf { ID.matches(it) } ?: return null
        val link = values["link"]?.takeIf { it.isNotBlank() && it.length <= 1024 } ?: return null
        val issued = values["issued"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return JoinRequest(id, link, values["loopback"] == "1", issued)
    }

    fun clearResult(directory: File) {
        runCatching { Files.deleteIfExists(File(directory, RESULT_FILE).toPath()) }
    }

    /**
     * Poll for the daemon's answer to [id]; null when no acceptable answer arrives within [timeoutMillis]. By default
     * the interim `open` status (the port is bound and listening) is skipped and only a final outcome is returned;
     * pass [accept] to wait for `open` itself.
     */
    fun awaitResult(
        directory: File,
        id: String,
        timeoutMillis: Long,
        accept: (String?) -> Boolean = { it != "open" },
    ): Map<String, String>? {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val file = File(directory, RESULT_FILE)
            val values = if (file.isFile) parse(file) else null
            if (values != null && values["id"] == id && accept(values["status"])) return values
            Thread.sleep(200)
        }
        return null
    }

    private fun parse(file: File): Map<String, String>? = try {
        file.readLines().mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq > 0) line.substring(0, eq) to line.substring(eq + 1) else null
        }.toMap()
    } catch (_: IOException) {
        null
    }
}

/**
 * Daemon side of [PairingControl]: polls for a request, opens one [PairingWindow] at a time against the live
 * trust store, and writes the outcome. Closing it also closes any open window so shutdown never waits on a socket.
 */
internal class PairingControlServer(
    private val directory: File,
    private val identity: LocalIdentity,
    private val trust: TrustStore,
    private val notice: (String) -> Unit,
    private val advertiser: PairingAdvertiser = PairingAdvertiser.None,
    private val pollMillis: Long = 250,
    /** Connect to a device paired through `join` right away (the running daemon's dial). */
    private val dial: (host: String, port: Int) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    @Volatile private var window: PairingWindow? = null
    private val worker = Thread({ loop() }, "qlipbod-pair-control").apply { isDaemon = true }
    private val watchdog = Thread({ supersedeLoop() }, "qlipbod-pair-supersede").apply { isDaemon = true }

    fun start() {
        worker.start()
        watchdog.start()
    }

    /**
     * One window at a time, but a newer request replaces an open one: after Ctrl-C and a retry the user must not wait
     * out the old window's remaining two minutes (the old CLI, if still alive, is told it was replaced).
     */
    private fun supersedeLoop() {
        val requestFile = File(directory, PairingControl.REQUEST_FILE)
        while (!closed.get()) {
            try {
                if (window != null && requestFile.isFile) window?.close()
                Thread.sleep(pollMillis)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun loop() {
        val requestFile = File(directory, PairingControl.REQUEST_FILE)
        while (!closed.get()) {
            try {
                if (requestFile.isFile) serve(requestFile)
                val joinFile = File(directory, PairingControl.JOIN_FILE)
                if (joinFile.isFile) serveJoin(joinFile)
                Thread.sleep(pollMillis)
            } catch (_: InterruptedException) {
                return
            } catch (error: Exception) {
                notice("pairing control error: ${error.javaClass.simpleName}")
                runCatching { Thread.sleep(1_000) }
            }
        }
    }

    private fun serveJoin(file: File) {
        val request = PairingControl.readJoin(file)
        runCatching { Files.deleteIfExists(file.toPath()) }
        if (request == null) {
            notice("ignored a malformed join request")
            return
        }
        val age = System.currentTimeMillis() / 1000 - request.issuedAtEpochSeconds
        if (age > PairingControl.MAX_REQUEST_AGE_SECONDS || age < -PairingControl.MAX_REQUEST_AGE_SECONDS) {
            notice("ignored a stale join request (written ${age}s ago)")
            return
        }
        val invite = try {
            PairingInvite.parse(request.link, allowLoopback = request.allowLoopback)
        } catch (error: InvalidPairingInviteException) {
            PairingControl.writeResult(directory, request.id, "failed", detail = error.message ?: "invalid link")
            return
        }
        if (invite.isExpired(System.currentTimeMillis() / 1000, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS)) {
            PairingControl.writeResult(directory, request.id, "failed", detail = "the link has expired; open a new one on the phone")
            return
        }
        when (val result = InviteJoiner.join(invite, identity)) {
            is InviteJoiner.Result.Paired -> {
                val label = invite.label ?: result.peer.deviceId.value
                trust.add(TrustedPeer(result.peer.fingerprint, label, System.currentTimeMillis(), result.peer.deviceId))
                runCatching { dial(result.address, invite.syncPort) }
                PairingControl.writeResult(directory, request.id, "paired", fingerprint = result.peer.fingerprint.hex, device = label)
                notice("paired with $label (${result.peer.fingerprint.hex}); connecting")
            }
            is InviteJoiner.Result.Failed -> {
                PairingControl.writeResult(directory, request.id, "failed", detail = result.reason)
                notice("join failed: ${result.reason}")
            }
        }
    }

    private fun serve(file: File) {
        val request = PairingControl.readRequest(file)
        runCatching { Files.deleteIfExists(file.toPath()) }
        if (request == null) {
            notice("ignored a malformed pairing request")
            return
        }
        val ageSeconds = System.currentTimeMillis() / 1000 - request.issuedAtEpochSeconds
        if (ageSeconds > PairingControl.MAX_REQUEST_AGE_SECONDS || ageSeconds < -PairingControl.MAX_REQUEST_AGE_SECONDS) {
            notice("ignored a stale pairing request (written ${ageSeconds}s ago)")
            return
        }
        val opened = try {
            PairingWindow(identity, trust, request.pairingPort, request.secret, request.ttlSeconds * 1000L, retryOnFailure = !request.nearby)
        } catch (error: IOException) {
            PairingControl.writeResult(directory, request.id, "failed", detail = "pairing port ${request.pairingPort} is unavailable")
            notice("could not open pairing port ${request.pairingPort}: ${error.message}")
            return
        }
        window = opened
        // The port is bound and listening from here on: the CLI waits for this before it shows a QR, so a phone that
        // scans instantly can never reach a window that is not open yet.
        // The join page (what a plain camera app opens) lives exactly as long as the window, and the CLI learns whether it started.
        val wantsJoin = request.joinPort > 0 && !request.nearby
        val join = if (wantsJoin) runCatching { JoinServer(request.joinPort, { File(directory, "qlipbod.apk").takeIf { it.isFile } }) }.getOrNull() else null
        PairingControl.writeResult(
            directory, request.id, "open", detail = "port ${opened.port}",
            join = if (!wantsJoin) null else if (join != null) "ok" else "failed",
        )
        val advert = if (request.nearby) runCatching { advertiser.advertise(identity, opened.port) }.getOrNull() else null
        notice("pairing window open on port ${opened.port} for ${request.ttlSeconds} seconds")
        try {
            when (val outcome = opened.await()) {
                is PairingWindow.Outcome.Paired -> {
                    PairingControl.writeResult(
                        directory, request.id, "paired",
                        fingerprint = outcome.peer.fingerprint.hex, device = outcome.peer.deviceId.value,
                    )
                    notice("paired with ${outcome.peer.deviceId.value.take(32)} (${outcome.peer.fingerprint.hex})")
                }
                is PairingWindow.Outcome.Expired -> {
                    PairingControl.writeResult(directory, request.id, "expired", detail = "${outcome.failedAttempts} failed attempts")
                    notice("pairing window expired; nothing was trusted")
                }
                is PairingWindow.Outcome.Failed -> {
                    PairingControl.writeResult(directory, request.id, "failed", detail = outcome.reason)
                    notice("pairing failed: ${outcome.reason}")
                }
                PairingWindow.Outcome.Closed -> PairingControl.writeResult(
                    directory, request.id, "failed",
                    detail = if (closed.get()) "daemon is shutting down" else "replaced by a newer pairing request",
                )
            }
        } finally {
            window = null
            runCatching { advert?.close() }
            runCatching { join?.close() }
            opened.close()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        window?.close()
        worker.interrupt()
        watchdog.interrupt()
    }
}
