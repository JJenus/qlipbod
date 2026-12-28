package dev.qlipbod.sync.pairing

import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.identity.GeneratedIdentity
import dev.qlipbod.sync.trust.TrustStorage
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InviteJoinerTest {
    private class MemStorage : TrustStorage {
        private var peers = emptyList<TrustedPeer>()
        override fun load() = peers
        override fun save(peers: List<TrustedPeer>) { this.peers = peers }
    }

    private val secret = "K7Q2M9XPD4RTW3HZ6VNB"
    private fun id(name: String) = GeneratedIdentity.generate(DeviceId(name))

    private fun invite(host: GeneratedIdentity, port: Int, fingerprint: String = host.fingerprint.hex, key: String = secret) = PairingInvite(
        deviceId = host.deviceId.value, fingerprintHex = fingerprint, addresses = listOf("127.0.0.1"), syncPort = 4343,
        pairingPort = port, secret = key, expiresAtEpochSeconds = System.currentTimeMillis() / 1000 + 120, label = "Test phone",
    )

    private fun <T> withWindow(host: GeneratedIdentity, trust: TrustStore, block: (PairingWindow) -> T): T =
        PairingWindow(host, trust, 0, secret, 20_000, retryOnFailure = true).use { window ->
            val done = CompletableFuture<PairingWindow.Outcome>()
            thread { done.complete(window.await()) }
            block(window)
        }

    @Test
    fun `a device with the invite pairs with the issuing window and both sides trust each other`() {
        val phone = id("phone")
        val computer = id("computer")
        val phoneTrust = TrustStore(MemStorage())
        withWindow(phone, phoneTrust) { window ->
            val result = InviteJoiner.join(invite(phone, window.port), computer, connectBudgetMs = 5_000)
            val paired = result as InviteJoiner.Result.Paired
            assertEquals(phone.fingerprint, paired.peer.fingerprint)
            assertEquals("127.0.0.1", paired.address)
            assertNotNull(phoneTrust.find(computer.fingerprint))
        }
    }

    @Test
    fun `a wrong secret stops at once instead of retrying`() {
        val phone = id("phone2")
        withWindow(phone, TrustStore(MemStorage())) { window ->
            val started = System.currentTimeMillis()
            val result = InviteJoiner.join(invite(phone, window.port, key = "WRONGSECRET123"), id("computer2"), connectBudgetMs = 10_000)
            assertTrue(result is InviteJoiner.Result.Failed && !result.unreachable)
            assertTrue(System.currentTimeMillis() - started < 5_000)
        }
    }

    @Test
    fun `a device that is not the one the invite named is refused`() {
        val phone = id("phone3")
        withWindow(phone, TrustStore(MemStorage())) { window ->
            val result = InviteJoiner.join(invite(phone, window.port, fingerprint = id("other").fingerprint.hex), id("computer3"), connectBudgetMs = 5_000)
            assertTrue(result is InviteJoiner.Result.Failed && result.reason.contains("did not match"))
        }
    }

    @Test
    fun `nothing listening is reported as unreachable within the budget`() {
        val phone = id("phone4")
        val port = ServerSocket(0).use { it.localPort }
        val started = System.currentTimeMillis()
        val result = InviteJoiner.join(invite(phone, port), id("computer4"), connectBudgetMs = 600, retryPauseMs = 100)
        assertTrue(result is InviteJoiner.Result.Failed && result.unreachable)
        assertTrue(System.currentTimeMillis() - started < 8_000)
    }
}
