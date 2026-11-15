package dev.qlipbod.sync.crypto

import java.security.SecureRandom

private val secureRandom = SecureRandom()

/** JVM and Android both expose a platform cryptographically secure generator (§4). */
internal actual fun randomBytes(byteCount: Int): ByteArray =
    ByteArray(byteCount).also(secureRandom::nextBytes)
