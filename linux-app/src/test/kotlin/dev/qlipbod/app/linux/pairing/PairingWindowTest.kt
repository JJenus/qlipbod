package dev.qlipbod.app.linux.pairing

import dev.qlipbod.sync.pairing.PairingWindow
import dev.qlipbod.app.linux.daemon.MemTrustStorage
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.trust.TrustStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairingWindowTest {
    private val secret = "K7Q2M9XPD4RTW3HZ6VNB"

    private fun awaitInBackground(window: PairingWindow): CompletableFuture<PairingWindow.Outcome> {
        val outcome = CompletableFuture<PairingWindow.Outcome>()
        thread(name = "test-pairing-window") {
            try { outcome.complete(window.await()) } catch (error: Throwable) { outcome.completeExceptionally(error) }
        }
        return outcome
    }

    @Test
    fun `a device that presents the secret is paired and trusted`() {
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        PairingWindow(host, trust, 0, secret, 10_000, retryOnFailure = true).use { window ->
            val outcome = awaitInBackground(window)
            val peer = PairingTransport.initiator("127.0.0.1", window.port, phone, secret)
            assertEquals(host.fingerprint, peer.fingerprint)
            val result = outcome.get(10, TimeUnit.SECONDS)
            assertTrue(result is PairingWindow.Outcome.Paired)
            assertNotNull(trust.find(phone.fingerprint))
        }
    }

    @Test
    fun `with retry a wrong secret leaves the window open for the right one`() {
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        PairingWindow(host, trust, 0, secret, 20_000, retryOnFailure = true).use { window ->
            val outcome = awaitInBackground(window)
            assertFailsWith<PairingFailedException> { PairingTransport.initiator("127.0.0.1", window.port, phone, "WRONGSECRET123") }
            assertNull(trust.find(phone.fingerprint))
            PairingTransport.initiator("127.0.0.1", window.port, phone, secret)
            assertTrue(outcome.get(10, TimeUnit.SECONDS) is PairingWindow.Outcome.Paired)
            assertNotNull(trust.find(phone.fingerprint))
        }
    }

    @Test
    fun `without retry the first wrong secret ends the window and trusts nothing`() {
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        PairingWindow(host, trust, 0, secret, 20_000, retryOnFailure = false).use { window ->
            val outcome = awaitInBackground(window)
            assertFailsWith<PairingFailedException> { PairingTransport.initiator("127.0.0.1", window.port, phone, "WRONGSECRET123") }
            assertTrue(outcome.get(10, TimeUnit.SECONDS) is PairingWindow.Outcome.Failed)
            assertTrue(trust.all().isEmpty())
        }
    }

    @Test
    fun `an unused window expires and trusts nothing`() {
        val trust = TrustStore(MemTrustStorage())
        PairingWindow(wireIdentity("desktop"), trust, 0, secret, 300, retryOnFailure = true).use { window ->
            val outcome = window.await()
            assertTrue(outcome is PairingWindow.Outcome.Expired)
            assertTrue(trust.all().isEmpty())
        }
    }

    @Test
    fun `closing the window unblocks a waiting await`() {
        val window = PairingWindow(wireIdentity("desktop"), TrustStore(MemTrustStorage()), 0, secret, 60_000, retryOnFailure = true)
        val outcome = awaitInBackground(window)
        Thread.sleep(200)
        window.close()
        assertEquals(PairingWindow.Outcome.Closed, outcome.get(10, TimeUnit.SECONDS))
    }
}
