package dev.qlipbod.app.android

import android.content.Context
import android.os.Build
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.net.LanAddresses
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.pairing.PairingSecrets
import dev.qlipbod.sync.pairing.PairingWindow

/** An open invitation: the phone is waiting for a computer to join (the reverse of scanning a computer's QR). */
class PhonePairingSession internal constructor(
    /** The page for a computer's browser (instructions and the command); the app-only link when the page could not start. */
    val joinUrl: String,
    /** `qlipbod://pair?...`, what `qlipbod join` takes. Contains the one-time secret: never log it. */
    val appLink: String,
    val expiresAtEpochSeconds: Long,
    private val window: PairingWindow,
    private val server: PhoneJoinServer?,
) : AutoCloseable {
    override fun close() {
        window.close()
        server?.close()
    }
}

object PhonePairing {
    const val TTL_SECONDS = 120L

    /**
     * Opens a pairing window on this phone and an invite for it. The window trusts the first computer that proves it holds the
     * secret, exactly like the computer-side `pair --listen`. Returns null when the phone has no usable network address.
     * [onDone] runs once when the window ends (paired, expired, or cancelled) and the invite is already closed.
     */
    fun open(context: Context, daemon: SyncDaemon, syncPort: Int, onDone: (PairingWindow.Outcome) -> Unit): PhonePairingSession? {
        val addresses = LanAddresses.ipv4().take(3)
        if (addresses.isEmpty()) return null
        val secret = PairingSecrets.random()
        val window = PairingWindow(daemon.identity, daemon.trustStore, 0, secret, TTL_SECONDS * 1000, retryOnFailure = true)
        val invite = PairingInvite(
            deviceId = daemon.identity.deviceId.value,
            fingerprintHex = daemon.identity.fingerprint.hex,
            addresses = addresses,
            syncPort = syncPort,
            pairingPort = window.port,
            secret = secret,
            expiresAtEpochSeconds = System.currentTimeMillis() / 1000 + TTL_SECONDS,
            label = deviceLabel(),
        )
        val page = runCatching { context.assets.open("join-computer.html").use { it.readBytes() } }.getOrNull()
        val server = page?.let { runCatching { PhoneJoinServer(PhoneJoinServer.DEFAULT_PORT, it) }.getOrNull() }
        val joinUrl = server?.let { invite.toJoinUrl(addresses.first(), it.port) } ?: invite.toUri()
        val session = PhonePairingSession(joinUrl, invite.toUri(), invite.expiresAtEpochSeconds, window, server)
        Thread({
            val outcome = window.await()
            runCatching { session.close() }
            onDone(outcome)
        }, "qlipbod-phone-pairing").apply { isDaemon = true }.start()
        return session
    }

    private fun deviceLabel(): String =
        (Build.MODEL ?: "").filter { it.isLetterOrDigit() || it in "-_. " }.trim().take(24).ifEmpty { "My phone" }
}
