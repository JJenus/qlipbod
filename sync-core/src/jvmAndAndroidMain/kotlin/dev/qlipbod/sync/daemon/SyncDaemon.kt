package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.engine.EngineListener
import dev.qlipbod.sync.engine.EventSink
import dev.qlipbod.sync.engine.MonotonicClock
import dev.qlipbod.sync.engine.SyncEngine
import dev.qlipbod.sync.history.ClipHistory
import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.sync.trust.TrustStore
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import dev.qlipbod.sync.clipboard.ClipboardWatch
import dev.qlipbod.sync.crypto.Fingerprint
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Composition root of the Linux daemon (plan §8, §9, §11.1). Owns the wiring between
 * the [SyncEngine], the [ClipboardAdapter], and [PeerConnection]s:
 *
 * - a clipboard change surfaced by [poll] is a *user copy* → engine `onLocalClipChanged` —
 *   broadcast once, monotonically sequenced;
 * - an engine `onClipApplied` is written to the adapter, and the resulting OS-level
 *   clipboard echo is suppressed by the next poll (host-side loop prevention);
 * - engine broadcasts fan out to every attached [PeerConnection]; a dead channel only
 *   costs that peer, never the others;
 * - content already on the clipboard at boot is never re-synced;
 * - connections are authenticated by a mutual certificate exchange: a device that cannot
 *   prove a trusted fingerprint is refused at the handshake, before any event is read
 *   (plan §4 "never trust by network membership"; §9 "unpaired, not an error").
 *
 * Every production engine transition is serialized by the daemon monitor (§7). Socket
 * queues isolate transport writes; a source being single-writer does not make shared
 * engine/history state safe without this ownership boundary.
 */
class SyncDaemon(
    /** The identity this daemon presents on every connection and advertises via discovery. */
    val identity: LocalIdentity,
    val trustStore: TrustStore,
    clock: MonotonicClock,
    history: ClipHistory,
    private val clipboard: ClipboardAdapter,
    private val recordDiagnostics: Boolean = false,
    private val isPaused: () -> Boolean = { false },
    private val policyToken: () -> String = { "" },
    private val onNotice: (String) -> Unit = {},
    winnerStorage: dev.qlipbod.sync.engine.WinnerStorage? = null,
    /** The user's opt-in to sync clips the platform marks sensitive (passwords, OTPs). Off unless the user turned it on. */
    private val allowSensitive: () -> Boolean = { false },
    /** How often a heartbeat goes to each connection (see [dev.qlipbod.sync.protocol.Heartbeat]). */
    private val heartbeatIntervalMs: Long = 15_000,
    /** A connection to a peer that sends heartbeats is closed after this much silence. */
    private val deadAfterMs: Long = 45_000,
    /** Kill switch, and what tests use to emulate a peer without heartbeats. */
    heartbeatsEnabled: Boolean = true,
    /** Days timestamped history stays on this device; null means forever (never prune). */
    private val historyRetentionDays: () -> Int? = { null },
    /** Wall-clock seam for history retention and status stamps. */
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val heartbeatsOn = heartbeatsEnabled
    private val heartbeatTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "qlipbod-heartbeat").apply { isDaemon = true }
    }.also { timer ->
        if (heartbeatsEnabled) timer.scheduleWithFixedDelay(
            { runCatching { heartbeatTick() } }, heartbeatIntervalMs, heartbeatIntervalMs, java.util.concurrent.TimeUnit.MILLISECONDS,
        )
    }


    /** Ephemeral post-start data for an explicitly authorized browser; never boot/history contents (§14). */
    data class SharedClip(val revision: Long, val text: String)

    private var sharedRevision = 0L
    private var latestShared: SharedClip? = null

    private val connections = LinkedHashMap<String, PeerConnection>()

    /**
     * Presentation-only session stamps for `status` (plan §13): when a peer connected and
     * when a clip last crossed. Concurrent because the send path runs off the daemon
     * monitor; ordering never consults these values.
     */
    private val connectedSince = ConcurrentHashMap<String, Long>()
    private val lastActivity = ConcurrentHashMap<String, Long>()
    private val lastReceivedAt = ConcurrentHashMap<String, Long>()
    private val lastSentAt = ConcurrentHashMap<String, Long>()

    /** The engine this daemon drives, exposed for observability and future pairing flows. */
    val engine = SyncEngine(
        identity = identity,
        trustStore = trustStore,
        clock = clock,
        history = history,
        winnerStorage = winnerStorage,
        nowMillis = nowMillis,
        eventSink = EventSink { event ->
            connections.values.filter { it.isOpen }.forEach { connection ->
                runCatching { connection.send(event) }
                    .onSuccess {
                        val now = nowMillis()
                        val key = connection.peer.fingerprint.hex
                        lastActivity[key] = now
                        lastSentAt[key] = now
                    }
                    .onFailure { connection.close() }
            }
        },
        listener = object : EngineListener {
            override fun onClipApplied(event: SyncEvent) {
                lastWritten = event.payload
                runCatching {
                    clipboard.write(event.payload)
                    lastSeen = event.payload
                    rememberShared(event.payload)
                }.onFailure {
                    lastWritten = null
                    onNotice("clipboard write failed; clip was not applied")
                }
            }

            override fun onBroadcast(event: SyncEvent) {
                rememberShared(event.payload)
                if (recordDiagnostics) {
                    broadcastLog += event
                    while (broadcastLog.size > 50) broadcastLog.removeAt(0)
                }
            }

            override fun onRejected(peer: TrustedPeer, reason: String) {
                rejectedLog += peer to reason
                while (rejectedLog.size > 50) rejectedLog.removeAt(0)
            }

            override fun onLocalRejected(reason: String) = onNotice(reason)
        },
    )

    /** Every broadcast the engine handed to the transport, in order. */
    val broadcastLog = CopyOnWriteArrayList<SyncEvent>()

    /** Every message-layer refusal, as (peer as declared on the connection, reason). */
    val rejectedLog = CopyOnWriteArrayList<Pair<TrustedPeer, String>>()

    /** Clipboard contents the daemon last accounted for (boot state or last successful poll). */
    var lastSeen: String? = null
        private set

    /** Our own most recent network-applied write, used to suppress the OS echo. */
    private var lastWritten: String? = null

    private var closed = false
    private var observedPause = isPaused()
    private var observedPolicy = policyToken()

    init {
        // Do not re-sync whatever is in the clipboard when the daemon starts.
        lastSeen = readClipboard()
    }

    /**
     * Check the clipboard for a user copy.
     *
     * @return true when a *new user copy* was found and handed to the engine.
     */
    @Synchronized
    fun poll(): Boolean {
        if (closed) return false
        pruneHistory()
        if (refreshPolicy() || observedPause) return false
        val value = readClipboard() ?: return false
        if (value == lastSeen) return false
        val echoOfOurOwnWrite = value == lastWritten
        lastWritten = null // suppress one accounted-for echo, never all future copies of this text
        lastSeen = value
        if (echoOfOurOwnWrite) return false // the OS echoed our own apply; never rebroadcast (§9)
        if (runCatching { clipboard.isSensitive() }.getOrDefault(false) && !allowSensitive()) {
            onNotice("skipped a clip the platform marks sensitive; it stays on this device (enable sync-sensitive to change that)")
            return false // password-manager/OTP content leaves the device only when the user opted in (§10.4)
        }
        try { engine.onLocalClipChanged(value) }
        catch (_: Exception) { onNotice("local clipboard processing failed; check state directory access"); return false }
        return true
    }

    /** Resume establishes a new baseline; never send a secret copied during the pause (§9/§10). */
    @Synchronized
    fun refreshPolicy(): Boolean {
        if (closed) return false
        val paused = isPaused()
        val token = policyToken()
        if (paused == observedPause && token == observedPolicy) return false
        observedPause = paused
        observedPolicy = token
        lastSeen = readClipboard()
        lastWritten = null
        return true
    }

    @Synchronized
    fun isSyncPaused(): Boolean {
        refreshPolicy()
        return closed || observedPause
    }

    /** Callers must authenticate access; reading this never captures the OS boot clipboard (§14). */
    @Synchronized
    fun sharedClip(): SharedClip? = if (isSyncPaused()) null else latestShared

    /** Thread-safe read of recent synced clips for owner-facing snapshots (plan §7, §13). Newest first. */
    @Synchronized
    fun recentHistory(limit: Int = 50): List<SyncEvent> {
        pruneHistory()
        return engine.history.recent(limit)
    }

    /** Case-insensitive history search; sensitive payloads are never searched (§12.4). Newest first. */
    @Synchronized
    fun searchHistory(query: String, limit: Int = 50): List<SyncEvent> {
        pruneHistory()
        return engine.history.search(query, limit)
    }

    /** Delete one history entry by its ordering key; false when absent. */
    @Synchronized
    fun deleteHistory(origin: DeviceId, sequence: Long): Boolean = engine.history.delete(origin, sequence)

    /** Clear all saved history entries; returns how many were removed. */
    @Synchronized
    fun clearHistory(): Int = engine.history.clear()

    /**
     * Remove timestamped history older than the configured retention window. Entries without a
     * timestamp are kept because their age is unknown; null/non-positive retention means forever.
     */
    @Synchronized
    fun pruneHistory(): Int {
        val days = historyRetentionDays() ?: return 0
        if (days <= 0) return 0
        val cutoff = nowMillis() - days.toLong() * MILLIS_PER_DAY
        return engine.history.pruneBefore(cutoff)
    }

    /** An explicit, authenticated user action is local input, not a forged paired-device event (§14). */
    @Synchronized
    fun publishManualClip(text: String) {
        check(!isSyncPaused()) { "clipboard sync is paused or stopped" }
        // Preflight before touching the clipboard or persistence; account for JSON escaping too.
        dev.qlipbod.sync.protocol.FrameCodec.encodeFrame(SyncEvent(
            origin = identity.deviceId, sequence = Long.MAX_VALUE - 1, payload = text,
        ))
        clipboard.write(text)
        lastSeen = text
        lastWritten = text
        engine.onLocalClipChanged(text)
    }

    /** Only an explicit owner action may capture pre-existing desktop clipboard text (§14). */
    @Synchronized
    fun captureClipboard(): SharedClip? {
        check(!isSyncPaused()) { "clipboard sync is paused or stopped" }
        val text = readClipboard() ?: return null
        publishManualClip(text)
        return latestShared
    }

    private fun rememberShared(text: String) {
        sharedRevision += 1
        latestShared = SharedClip(sharedRevision, text)
    }

    /**
     * Dial a peer and authenticate it: both sides exchange certificates and the peer is
     * resolved from the trust store by fingerprint, so only a paired device can talk.
     */
    fun connectTo(host: String, port: Int, expectedFingerprint: Fingerprint? = null): PeerConnection =
        attach(PeerConnection.dial(host, port, identity, trustStore, ::receive, expectedFingerprint))

    /** Block until a peer connects on [serverSocket], then authenticate it. Run on a dedicated thread. */
    fun acceptOn(serverSocket: ServerSocket): PeerConnection =
        attach(PeerConnection.accept(serverSocket, identity, trustStore, ::receive))

    internal fun acceptSocket(socket: Socket): PeerConnection =
        attach(PeerConnection.acceptSocket(socket, identity, trustStore, ::receive))

    @Synchronized
    private fun receive(peer: TrustedPeer, event: SyncEvent) {
        pruneHistory()
        val receivedAt = nowMillis()
        val key = peer.fingerprint.hex
        lastActivity[key] = receivedAt
        lastReceivedAt[key] = receivedAt
        refreshPolicy()
        if (!closed && !observedPause) {
            val sentAt = event.sentAtMillis
            val sentPart = if (sentAt != null) " sentAt=$sentAt deltaMs=${(receivedAt - sentAt).coerceAtLeast(0)}" else " sentAt=unknown"
            onNotice("clip received seq=${event.sequence} origin=${event.origin.value.take(12)}…$sentPart receivedAt=$receivedAt")
            try { engine.onPeerMessage(peer, event) }
            catch (_: Exception) { onNotice("incoming clipboard processing failed; check state directory access") }
        }
    }

    fun watchClipboard(): ClipboardWatch? = clipboard.watch { poll() }

    @Synchronized
    fun isConnected(fingerprint: Fingerprint): Boolean = connections[fingerprint.hex]?.isOpen == true

    /**
     * Snapshot for the owner-facing live status (plan §13): the sessions that are open
     * *right now*, with their connect/last-clip stamps. Presenting this as live is only
     * safe together with a fresh heartbeat — the connections map dies with the process.
     */
    @Synchronized
    fun connectedSessions(): List<LiveConnection> =
        connections.values.filter { it.isOpen }.distinctBy { it.peer.fingerprint.hex }.map { connection ->
            val hex = connection.peer.fingerprint.hex
            LiveConnection(
                fingerprint = hex,
                connectedSinceEpochMillis = connectedSince[hex] ?: 0L,
                lastActivityEpochMillis = lastActivity[hex],
                lastReceivedAtEpochMillis = lastReceivedAt[hex],
                lastSentAtEpochMillis = lastSentAt[hex],
            )
        }

    @Synchronized
    private fun attach(connection: PeerConnection): PeerConnection {
        if (closed) {
            connection.close()
            error("daemon is closed")
        }
        val key = connection.peer.fingerprint.hex
        val existing = connections[key]
        if (existing?.isOpen == true && (existing.preferred || !connection.preferred)) {
            connection.close()
            return existing
        }
        existing?.close()
        connections[key] = connection
        connectedSince[key] = nowMillis()
        // One heartbeat at connect time tells a new peer we speak it; a peer without support just rejects the event.
        if (heartbeatsOn) runCatching { connection.send(dev.qlipbod.sync.protocol.Heartbeat.event(identity.deviceId)) }
        return connection
    }

    /** Heartbeat every live connection and close the ones whose heartbeating peer has gone silent. */
    @Synchronized
    private fun heartbeatTick() {
        if (closed) return
        for (connection in connections.values.toList()) {
            if (!connection.isOpen) continue
            if (connection.heartbeatSeen && connection.idleMillis() > deadAfterMs) {
                onNotice("connection to ${connection.peer.fingerprint.hex.take(12)}… went silent; closing so it can reconnect")
                connection.close()
                continue
            }
            if (connection.heartbeatSeen) runCatching { connection.send(dev.qlipbod.sync.protocol.Heartbeat.event(identity.deviceId)) }
        }
    }

    /** Whether [fingerprint]'s peer is known to send heartbeats (both sides run a version that does). */
    fun heartbeatSeen(fingerprint: Fingerprint): Boolean = synchronized(this) { connections[fingerprint.hex]?.heartbeatSeen == true }

    /**
     * Close every connection (network lost or changed). Sockets to the old network are dead even if they look open;
     * closing lets discovery and remembered addresses reconnect over the new one right away.
     */
    @Synchronized
    fun dropConnections() {
        connections.values.toList().forEach { runCatching { it.close() } }
    }

    /** Forget [fingerprint]: remove trust and close any live connection to it (§4). Returns whether it was trusted. */
    @Synchronized
    fun unpair(fingerprint: Fingerprint): Boolean {
        val removed = trustStore.remove(fingerprint)
        connections[fingerprint.hex]?.let { runCatching { it.close() } }
        return removed
    }

    @Synchronized
    override fun close() {
        closed = true
        heartbeatTimer.shutdownNow()
        latestShared = null
        connections.values.forEach { runCatching { it.close() } }
        connections.clear()
        connectedSince.clear()
        lastActivity.clear()
        lastReceivedAt.clear()
        lastSentAt.clear()
    }

    private fun readClipboard(): String? = runCatching { clipboard.read() }.getOrNull()

    private companion object {
        const val MILLIS_PER_DAY = 86_400_000L
    }
}
