package dev.qlipbod.sync.pairing

import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.net.Reachability

/**
 * The initiating side of pairing from an invite: reach the device that issued it, run the key exchange with its secret, and
 * confirm it is the device the invite named. Connection failures are retried for a short budget (the issuing window may open a
 * moment later, Wi-Fi hiccups); a wrong or used secret stops at once. Trusting the peer is the caller's decision.
 */
object InviteJoiner {
    sealed interface Result {
        data class Paired(val peer: PairingPeer, val address: String) : Result
        data class Failed(val reason: String, val unreachable: Boolean) : Result
    }

    fun join(
        invite: PairingInvite,
        identity: LocalIdentity,
        connectBudgetMs: Long = 15_000,
        retryPauseMs: Long = 700,
    ): Result {
        val deadline = System.currentTimeMillis() + connectBudgetMs
        var failure = "could not connect for pairing"
        var round = 0
        while (round == 0 || System.currentTimeMillis() < deadline) {
            round++
            for (address in Reachability.reachable(invite.addresses, invite.pairingPort)) {
                try {
                    val peer = PairingTransport.initiator(address, invite.pairingPort, identity, invite.secret)
                    return if (peer.fingerprint.hex == invite.fingerprintHex) Result.Paired(peer, address)
                    else Result.Failed("the device did not match its pairing code; nothing was trusted", unreachable = false)
                } catch (error: PairingFailedException) {
                    failure = error.message ?: failure
                    if (error.message?.startsWith("could not connect") != true) return Result.Failed(failure, unreachable = false)
                }
            }
            Thread.sleep(retryPauseMs)
        }
        return Result.Failed(failure, unreachable = true)
    }
}
