package dev.qlipbod.sync.crypto

/** Platform CSPRNG: Kotlin Random is not a cryptographic source (plan §4). */
internal expect fun randomBytes(byteCount: Int): ByteArray

internal fun randomHex(byteCount: Int): String = Hex.encode(randomBytes(byteCount))
