package dev.qlipbod.app.linux.pairing

/** The computer's reachable private IPv4 addresses; the implementation is shared with the phone in sync-core. */
internal object LanAddresses {
    fun ipv4(): List<String> = dev.qlipbod.sync.net.LanAddresses.ipv4()
}
