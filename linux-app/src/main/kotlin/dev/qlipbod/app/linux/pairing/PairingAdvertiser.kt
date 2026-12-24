package dev.qlipbod.app.linux.pairing

import dev.qlipbod.sync.identity.LocalIdentity

/**
 * Announces "a pairing window is open here" on the LAN while a typed-PIN window is waiting, so the phone app can list
 * nearby computers (docs/seamless-sync-plan.md S10). The advert carries only the label, protocol version and
 * fingerprint hint, never the PIN. Closing it withdraws the advert.
 */
fun interface PairingAdvertiser {
    fun advertise(identity: LocalIdentity, port: Int): AutoCloseable

    companion object {
        /** No advert: used when mDNS is unavailable and in tests. */
        val None = PairingAdvertiser { _, _ -> AutoCloseable { } }
    }
}
