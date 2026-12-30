package dev.qlipbod.sync.pairing

import java.security.SecureRandom

/** One-time pairing secrets and request ids: base32 text from a secure random source (20 characters is about 100 bits). */
object PairingSecrets {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val random = SecureRandom()

    fun random(length: Int = 20): String = buildString { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
}
