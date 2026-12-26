package dev.qlipbod.sync.pairing

import dev.qlipbod.sync.crypto.Fingerprint

/** A pairing link that is malformed, out of bounds, or expired; the message is safe to show a user. */
class InvalidPairingInviteException(message: String) : Exception(message)

/**
 * The out-of-band capability behind scan-to-pair (docs/seamless-sync-plan.md, plan §4/§9): everything a
 * second device needs to reach the first one's pairing listener and to authenticate the result, so
 * nobody types an address, a port, or a PIN.
 *
 * It is encoded as `qlipbod://pair?...` and shown as a QR code or handed over as a link. The
 * [secret] is the J-PAKE password and a bearer capability: it never appears in [toString], and
 * callers must not log or persist the link. [fingerprintHex] lets the scanner verify who it paired
 * with, but trust still comes only from the confirmed pairing exchange (§4), never from this link.
 */
data class PairingInvite(
    val deviceId: String,
    val fingerprintHex: String,
    val addresses: List<String>,
    val syncPort: Int,
    val pairingPort: Int,
    val secret: String,
    val expiresAtEpochSeconds: Long,
    val label: String? = null,
) {
    init {
        require(DEVICE_ID.matches(deviceId)) { "device id must be 1–64 letters, digits, '-' or '_'" }
        Fingerprint(fingerprintHex)
        require(addresses.size in 1..MAX_ADDRESSES) { "an invite carries 1–$MAX_ADDRESSES addresses" }
        require(addresses.all { isIpv4(it) }) { "addresses must be dotted IPv4 literals" }
        require(syncPort in 1..65535 && pairingPort in 1..65535) { "ports must be 1–65535" }
        require(secret.length in MIN_SECRET..MAX_SECRET && secret.all { it.isAsciiAlphanumeric() }) {
            "secret must be $MIN_SECRET–$MAX_SECRET letters or digits"
        }
        require(expiresAtEpochSeconds > 0) { "expiry must be a positive epoch second" }
        require(label == null || label.length in 1..MAX_LABEL) { "label must be 1–$MAX_LABEL characters" }
    }

    /**
     * [toleranceSeconds] absorbs clock skew between the two devices: the computer that issued the link enforces the real
     * window, so a phone whose clock is a few minutes off must not reject a fresh link. Use [CLOCK_SKEW_TOLERANCE_SECONDS]
     * when checking on a device other than the issuer.
     */
    fun isExpired(nowEpochSeconds: Long, toleranceSeconds: Long = 0): Boolean =
        nowEpochSeconds >= expiresAtEpochSeconds + toleranceSeconds

    /** The link form, ready for a QR code. Contains the secret: treat it like a password. */
    fun toUri(): String = buildString {
        append(PREFIX)
        append("v=1")
        append("&id=").append(encode(deviceId))
        append("&fp=").append(fingerprintHex)
        append("&a=").append(addresses.joinToString(","))
        append("&sp=").append(syncPort)
        append("&pp=").append(pairingPort)
        append("&k=").append(secret)
        append("&x=").append(expiresAtEpochSeconds)
        label?.let { append("&n=").append(encode(it)) }
    }

    /**
     * The link a QR code carries: a page on the computer that opens the app or explains how to install it. Any camera app can
     * open it, unlike the app-only link. The invite travels in the URL fragment, which a browser never sends to a server; the
     * host in the URL is only where the page is served and is never trusted (the addresses in the invite are used).
     */
    fun toJoinUrl(host: String, port: Int): String = "http://$host:$port/join#" + toUri().removePrefix(PREFIX)

    /** Never print the secret by accident (logs, exception messages, test reports). */
    override fun toString(): String =
        "PairingInvite(device=$deviceId, fingerprint=${fingerprintHex.take(12)}…, addresses=$addresses, " +
            "syncPort=$syncPort, pairingPort=$pairingPort, secret=<redacted>, expires=$expiresAtEpochSeconds)"

    companion object {
        const val PREFIX = "qlipbod://pair?"
        const val MAX_LINK_LENGTH = 1024
        const val MAX_ADDRESSES = 8
        const val MIN_SECRET = 6
        const val MAX_SECRET = 64
        const val MAX_LABEL = 64

        /** How far a receiving device's clock may disagree with the issuer's before a link is called expired (10 minutes). */
        const val CLOCK_SKEW_TOLERANCE_SECONDS = 600L
        private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        private const val HEX = "0123456789ABCDEF"
        private val DEVICE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** Parse and fully validate a scanned or opened link. Unknown extra keys are ignored for forward compatibility. */
        fun parse(link: String, allowLoopback: Boolean = false): PairingInvite {
            val trimmed = link.trim()
            val text = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) fromJoinUrl(trimmed) else trimmed
            if (text.length > MAX_LINK_LENGTH) throw InvalidPairingInviteException("pairing link is too long")
            if (!text.startsWith(PREFIX)) throw InvalidPairingInviteException("not a qlipbod pairing link")
            val values = HashMap<String, String>()
            for (part in text.substring(PREFIX.length).split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq <= 0) throw InvalidPairingInviteException("malformed pairing link")
                val key = part.substring(0, eq)
                if (values.put(key, part.substring(eq + 1)) != null) {
                    throw InvalidPairingInviteException("duplicate '$key' in pairing link")
                }
            }
            fun need(key: String): String = values[key] ?: throw InvalidPairingInviteException("pairing link is missing '$key'")
            fun number(key: String): Long = need(key).toLongOrNull() ?: throw InvalidPairingInviteException("'$key' must be a number")
            if (need("v") != "1") throw InvalidPairingInviteException("unsupported pairing link version")
            val invite = try {
                PairingInvite(
                    deviceId = decode(need("id")),
                    fingerprintHex = need("fp"),
                    addresses = need("a").split(','),
                    syncPort = need("sp").toIntOrNull() ?: throw InvalidPairingInviteException("'sp' must be a port"),
                    pairingPort = need("pp").toIntOrNull() ?: throw InvalidPairingInviteException("'pp' must be a port"),
                    secret = need("k"),
                    expiresAtEpochSeconds = number("x"),
                    label = values["n"]?.let { decode(it) },
                )
            } catch (error: IllegalArgumentException) {
                throw InvalidPairingInviteException(error.message ?: "invalid pairing link")
            }
            // A scanned or opened link is untrusted input: it must not make the device connect to itself, to a
            // multicast/reserved range, or to a cloud metadata endpoint. Everything else (private or public LAN) is allowed.
            if (invite.addresses.any { isUnusableTarget(it, allowLoopback) }) {
                throw InvalidPairingInviteException("the pairing link points at an address that cannot be a computer on your network")
            }
            return invite
        }

        private fun fromJoinUrl(url: String): String {
            val marker = "/join#"
            val at = url.indexOf(marker)
            if (at < 0) throw InvalidPairingInviteException("not a qlipbod join link")
            return PREFIX + url.substring(at + marker.length)
        }

        private fun isUnusableTarget(address: String, allowLoopback: Boolean): Boolean {
            val octets = address.split('.').map { it.toInt() }
            return octets[0] == 0 || octets[0] >= 224 ||
                (octets[0] == 127 && !allowLoopback) ||
                (octets[0] == 169 && octets[1] == 254 && octets[2] == 169 && octets[3] == 254)
        }

        private fun Char.isAsciiAlphanumeric(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

        private fun isIpv4(text: String): Boolean {
            val parts = text.split('.')
            if (parts.size != 4) return false
            return parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && p.toInt() in 0..255 }
        }

        private fun encode(text: String): String = buildString {
            for (byte in text.encodeToByteArray()) {
                val value = byte.toInt() and 0xff
                if (value < 128 && UNRESERVED.indexOf(value.toChar()) >= 0) append(value.toChar())
                else append('%').append(HEX[value shr 4]).append(HEX[value and 0x0f])
            }
        }

        private fun decode(text: String): String {
            val bytes = ArrayList<Byte>(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '%') {
                    if (i + 2 >= text.length) throw InvalidPairingInviteException("malformed escape in pairing link")
                    val hi = HEX.indexOf(text[i + 1].uppercaseChar())
                    val lo = HEX.indexOf(text[i + 2].uppercaseChar())
                    if (hi < 0 || lo < 0) throw InvalidPairingInviteException("malformed escape in pairing link")
                    bytes.add(((hi shl 4) or lo).toByte())
                    i += 3
                } else {
                    if (c.code >= 128) throw InvalidPairingInviteException("pairing link must be ASCII")
                    bytes.add(c.code.toByte())
                    i++
                }
            }
            return try {
                bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            } catch (_: Exception) {
                throw InvalidPairingInviteException("malformed text in pairing link")
            }
        }
    }
}
