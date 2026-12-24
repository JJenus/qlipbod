package dev.qlipbod.app.linux.pairing

import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingPeer
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * One time-boxed, explicitly requested pairing listener (§4/§10). Used by `pair --listen` and by the running
 * daemon, so pairing never needs the daemon stopped. With a high-entropy invite secret a failed attempt
 * reveals nothing, so [retryOnFailure] keeps the window open for a stray bad scan; a short typed PIN gets
 * exactly one attempt. The port closes on success, expiry, or [close].
 */
internal class PairingWindow(
    private val identity: LocalIdentity,
    private val trust: TrustStore,
    port: Int,
    private val secret: String,
    private val ttlMillis: Long,
    private val retryOnFailure: Boolean,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    sealed interface Outcome {
        data class Paired(val peer: PairingPeer) : Outcome
        data class Expired(val failedAttempts: Int) : Outcome
        data class Failed(val reason: String) : Outcome
        data object Closed : Outcome
    }

    private val server = ServerSocket(port)

    /** The port actually bound (useful when constructed with port 0). */
    val port: Int get() = server.localPort

    /** Block until a device pairs, the window expires, or [close] is called. */
    fun await(): Outcome {
        val deadline = nowMillis() + ttlMillis
        var failedAttempts = 0
        while (true) {
            val remaining = deadline - nowMillis()
            if (remaining <= 0) return Outcome.Expired(failedAttempts)
            try {
                server.soTimeout = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
                val peer = PairingTransport.responder(server, identity, secret)
                trust.add(TrustedPeer(peer.fingerprint, peer.deviceId.value, nowMillis(), peer.deviceId))
                return Outcome.Paired(peer)
            } catch (_: SocketTimeoutException) {
                return Outcome.Expired(failedAttempts)
            } catch (error: PairingFailedException) {
                failedAttempts++
                if (!retryOnFailure) return Outcome.Failed(error.message ?: "pairing failed")
            } catch (_: SocketException) {
                return Outcome.Closed
            } catch (error: Exception) {
                return Outcome.Failed(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    override fun close() {
        runCatching { server.close() }
    }
}
