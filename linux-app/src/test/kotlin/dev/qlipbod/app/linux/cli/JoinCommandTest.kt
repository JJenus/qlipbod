package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.FakeDiscovery
import dev.qlipbod.app.linux.daemon.MemTrustStorage
import dev.qlipbod.app.linux.daemon.await
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.identity.GeneratedIdentity
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.pairing.PairingWindow
import dev.qlipbod.sync.trust.TrustStore
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `qlipbod join`: a phone issues the invite and waits, this computer connects (the reverse of `pair --listen`). */
class JoinCommandTest {
    private val secret = "K7Q2M9XPD4RTW3HZ6VNB"

    private class Platform : QlipbodPlatform {
        override fun newClipboard(): ClipboardAdapter = FakeClipboard()
        override fun newDiscovery(): DiscoveryService = FakeDiscovery()
        override fun close() = Unit
    }

    private fun dir(): File = createTempDirectory("qlipbod-join-cmd").toFile()

    private fun link(phone: GeneratedIdentity, port: Int, expiresIn: Long = 120) = PairingInvite(
        deviceId = phone.deviceId.value, fingerprintHex = phone.fingerprint.hex, addresses = listOf("127.0.0.1"), syncPort = 4343,
        pairingPort = port, secret = secret, expiresAtEpochSeconds = System.currentTimeMillis() / 1000 + expiresIn, label = "Test phone",
    ).toUri()

    private fun <T> withPhone(block: (GeneratedIdentity, TrustStore, Int) -> T): T {
        val phone = wireIdentity("phone-x")
        val phoneTrust = TrustStore(MemTrustStorage())
        return PairingWindow(phone, phoneTrust, 0, secret, 30_000, retryOnFailure = true).use { window ->
            val outcome = CompletableFuture<PairingWindow.Outcome>()
            thread { outcome.complete(window.await()) }
            block(phone, phoneTrust, window.port)
        }
    }

    @Test
    fun `join pairs with the phone while the daemon is stopped and both sides end up trusting each other`() = withPhone { phone, phoneTrust, port ->
        val d = dir()
        val out = mutableListOf<String>()
        assertEquals(0, QlipbodCli.runJoin(CliCommand.Join(link(phone, port), d, allowLoopback = true)) { out += it })
        val computerTrust = QlipbodState.at(d).trust
        assertEquals("Test phone", assertNotNull(computerTrust.find(phone.fingerprint)).label)
        assertTrue(phoneTrust.all().size == 1, "the phone must trust this computer too")
        assertTrue(out.joinToString().contains("qlipbod start --connect 127.0.0.1:4343"))
    }

    @Test
    fun `join through a running daemon trusts the phone in the live trust store`() = withPhone { phone, _, port ->
        val d = dir()
        val runtime = QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, dataDir = d), Platform(), {})
        try {
            runtime.start()
            val out = mutableListOf<String>()
            assertEquals(0, QlipbodCli.runJoin(CliCommand.Join(link(phone, port), d, allowLoopback = true)) { out += it })
            assertNotNull(runtime.daemon.trustStore.find(phone.fingerprint))
            assertTrue(out.joinToString().contains("paired with Test phone"))
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `join refuses loopback links by default, expired links and nonsense`() {
        val phone = wireIdentity("phone-y")
        val out = mutableListOf<String>()
        assertEquals(1, QlipbodCli.runJoin(CliCommand.Join(link(phone, 4344), dir(), allowLoopback = false)) { out += it })
        assertEquals(1, QlipbodCli.runJoin(CliCommand.Join(link(phone, 4344, expiresIn = -3_600), dir(), allowLoopback = true)) { out += it })
        assertEquals(1, QlipbodCli.runJoin(CliCommand.Join("not a link", dir(), allowLoopback = true)) { out += it })
        assertTrue(out.any { it.contains("expired") })
    }

    @Test
    fun `join reports an unreachable phone plainly`() {
        val phone = wireIdentity("phone-z")
        val unusedPort = java.net.ServerSocket(0).use { it.localPort }
        val out = mutableListOf<String>()
        assertEquals(1, QlipbodCli.runJoin(CliCommand.Join(link(phone, unusedPort), dir(), allowLoopback = true), { out += it }))
        assertTrue(out.last().contains("could not reach the phone"))
    }
}
