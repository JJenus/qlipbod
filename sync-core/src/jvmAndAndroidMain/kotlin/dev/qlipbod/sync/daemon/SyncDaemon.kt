package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.engine.EngineListener
import dev.qlipbod.sync.engine.EventSink
import dev.qlipbod.sync.engine.MonotonicClock
import dev.qlipbod.sync.engine.SyncEngine
import dev.qlipbod.sync.history.ClipHistory
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.sync.trust.TrustStore
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import dev.qlipbod.sync.clipboard.ClipboardWatch
import dev.qlipbod.sync.crypto.Fingerprint
import java.net.Socket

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
) : AutoCloseable {

    private val connections = LinkedHashMap<String, PeerConnection>()

    /** The engine this daemon drives, exposed for observability and future pairing flows. */
    val engine = SyncEngine(
        identity = identity,
        trustStore = trustStore,
        clock = clock,
        history = history,
        winnerStorage = winnerStorage,
        eventSink = EventSink { event ->
            connections.values.filter { it.isOpen }.forEach { connection ->
                runCatching { connection.send(event) }.onFailure { connection.close() }
            }
        },
        listener = object : EngineListener {
            override fun onClipApplied(event: SyncEvent) {
                lastWritten = event.payload
                runCatching {
                    clipboard.write(event.payload)
                    lastSeen = event.payload
                }.onFailure {
                    lastWritten = null
                    onNotice("clipboard write failed; clip was not applied")
                }
            }

            override fun onBroadcast(event: SyncEvent) {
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
        if (closed || refreshPolicy() || observedPause) return false
        val value = readClipboard() ?: return false
        if (value == lastSeen) return false
        val echoOfOurOwnWrite = value == lastWritten
        lastWritten = null // suppress one accounted-for echo, never all future copies of this text
        lastSeen = value
        if (echoOfOurOwnWrite) return false // the OS echoed our own apply; never rebroadcast (§9)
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
        refreshPolicy()
        if (!closed && !observedPause) {
            try { engine.onPeerMessage(peer, event) }
            catch (_: Exception) { onNotice("incoming clipboard processing failed; check state directory access") }
        }
    }

    fun watchClipboard(): ClipboardWatch? = clipboard.watch { poll() }

    @Synchronized
    fun isConnected(fingerprint: Fingerprint): Boolean = connections[fingerprint.hex]?.isOpen == true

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
        return connection
    }

    @Synchronized
    override fun close() {
        closed = true
        connections.values.forEach { runCatching { it.close() } }
        connections.clear()
    }

    private fun readClipboard(): String? = runCatching { clipboard.read() }.getOrNull()
}
