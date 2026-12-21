package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.protocol.HandshakeProtocol
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.protocol.readHelloFrame
import dev.qlipbod.sync.transport.TcpMessageChannel
import dev.qlipbod.sync.transport.PinnedTls
import dev.qlipbod.sync.transport.SocketDeadlines
import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.protocol.HandshakeException
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress

/**
 * A live data connection to one trusted peer, established over pinned mutual TLS
 * handshake (plan §4, §6, §10; protocol logic lives in sync-core's [HandshakeProtocol]).
 * Both sides present their [LocalIdentity] certificate on connect; each side hashes the
 * presented certificate and resolves the peer as whoever it proves to be — a caller can
 * no longer declare a peer, and unpaired devices are refused at the handshake, before
 * any sync event is read. The [peer] is therefore the *verified* identity for the life
 * of the connection.
 */
class PeerConnection private constructor(
    private val channel: TcpMessageChannel,
    val peer: TrustedPeer,
    internal val preferred: Boolean,
) : AutoCloseable {

    val isOpen: Boolean get() = channel.isOpen

    /** True once the peer has sent a heartbeat, i.e. it speaks the liveness signal and silence means it is gone. */
    @Volatile var heartbeatSeen: Boolean = false
        internal set

    fun idleMillis(): Long = channel.idleMillis()

    fun send(event: SyncEvent) = channel.send(event)

    override fun close() = channel.close()

    companion object {
        /**
         * Connect to [host]:[port], present our certificate, and verify + resolve the peer.
         * Throws [dev.qlipbod.sync.protocol.HandshakeException] /
         * [dev.qlipbod.sync.protocol.UnverifiedPeerException] when the other side is absent,
         * malformed, or untrusted.
         */
        fun dial(
            host: String,
            port: Int,
            identity: LocalIdentity,
            trustStore: TrustStore,
            receiver: (TrustedPeer, SyncEvent) -> Unit,
            expectedFingerprint: Fingerprint? = null,
        ): PeerConnection {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 5_000)
                return authenticate(socket, identity, trustStore, receiver, client = true, expectedFingerprint)
            } catch (error: Exception) {
                runCatching { socket.close() }
                throw error
            }
        }

        /**
         * Block until a peer connects on [serverSocket], then run the same mutual handshake.
         * Call on a dedicated thread.
         */
        fun accept(
            serverSocket: ServerSocket,
            identity: LocalIdentity,
            trustStore: TrustStore,
            receiver: (TrustedPeer, SyncEvent) -> Unit,
        ): PeerConnection = acceptSocket(serverSocket.accept(), identity, trustStore, receiver)

        internal fun acceptSocket(
            socket: Socket,
            identity: LocalIdentity,
            trustStore: TrustStore,
            receiver: (TrustedPeer, SyncEvent) -> Unit,
        ): PeerConnection = authenticate(socket, identity, trustStore, receiver, client = false)

        private fun authenticate(
            socket: Socket,
            identity: LocalIdentity,
            trustStore: TrustStore,
            receiver: (TrustedPeer, SyncEvent) -> Unit,
            client: Boolean,
            expectedFingerprint: Fingerprint? = null,
        ): PeerConnection {
            val deadline = SocketDeadlines.closeAfter(socket, HANDSHAKE_TIMEOUT_MS.toLong())
            try {
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                val tls = PinnedTls.authenticate(socket, identity, trustStore, client)
                val input = DataInputStream(BufferedInputStream(tls.getInputStream(), 8192))
                val output = tls.getOutputStream()

                // Write-first avoids a deadlock window: both sides fully present themselves,
                // then read. Small messages never fill a TCP send buffer.
                output.write(HandshakeProtocol.encodeHello(identity))
                output.flush()
                val hello = readHelloFrame(input)
                val peer = HandshakeProtocol.resolvePeer(hello, trustStore)
                if (expectedFingerprint != null && peer.fingerprint != expectedFingerprint) {
                    throw dev.qlipbod.sync.protocol.UnverifiedPeerException(peer.fingerprint.hex)
                }
                val sessionFingerprint = Fingerprint.of(tls.session.peerCertificates[0].encoded)
                if (sessionFingerprint != peer.fingerprint || peer.fingerprint == identity.fingerprint) {
                    throw HandshakeException("Hello does not match the TLS identity or connects to self")
                }
                val boundPeer = peer.copy(deviceId = hello.deviceId)

                tls.soTimeout = 0
                // Reuse the buffered stream: it may already contain the first event after Hello.
                val holder = arrayOfNulls<PeerConnection>(1)
                val channel = TcpMessageChannel.attach(tls, input) { event ->
                    if (dev.qlipbod.sync.protocol.Heartbeat.isHeartbeat(event)) holder[0]?.heartbeatSeen = true
                    else receiver(boundPeer, event)
                }
                val preferred = if (client) identity.fingerprint.hex < peer.fingerprint.hex
                    else peer.fingerprint.hex < identity.fingerprint.hex
                return PeerConnection(channel, boundPeer, preferred).also { holder[0] = it }
            } catch (e: Exception) {
                runCatching { socket.close() }
                if (e is dev.qlipbod.sync.protocol.UnverifiedPeerException || e is HandshakeException) throw e
                throw HandshakeException("mutual TLS handshake failed", e)
            } finally {
                deadline.cancel(false)
            }
        }

        private const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
