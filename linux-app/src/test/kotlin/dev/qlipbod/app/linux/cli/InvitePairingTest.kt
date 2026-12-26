package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.FakeDiscovery
import dev.qlipbod.app.linux.daemon.await
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.app.linux.pairing.PairingAdvertiser
import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingInvite
import dev.qlipbod.sync.pairing.PairingTransport
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `pair --listen` as a scan-to-pair flow (docs/seamless-sync-plan.md S2/S3): link in, pairing out, nothing typed. */
class InvitePairingTest {
    private val link = Regex("qlipbod://pair\\?\\S+")

    private class Platform : QlipbodPlatform {
        override fun newClipboard(): ClipboardAdapter = FakeClipboard()
        override fun newDiscovery(): DiscoveryService = FakeDiscovery()
        override fun close() = Unit
    }

    private fun tempDir(): File = createTempDirectory("qlipbod-invite").toFile()

    private fun withLoopbackInvites(block: () -> Unit) {
        val original = QlipbodCli.lanAddresses
        QlipbodCli.lanAddresses = { listOf("127.0.0.1") }
        try { block() } finally { QlipbodCli.lanAddresses = original }
    }

    private fun listenInBackground(command: CliCommand.PairListen, output: MutableList<String>): CompletableFuture<Int> {
        val result = CompletableFuture<Int>()
        thread(name = "test-invite-listener") {
            try { result.complete(QlipbodCli.runListen(command) { output += it }) } catch (error: Throwable) { result.completeExceptionally(error) }
        }
        return result
    }

    private fun awaitInvite(output: List<String>): PairingInvite {
        await(10_000) { output.any { link.containsMatchIn(it) } }
        return PairingInvite.parse(link.find(output.first { link.containsMatchIn(it) })!!.value, allowLoopback = true)
    }

    @Test
    fun `listen prints a QR and a link and pairs a scanner while the daemon is stopped`() = withLoopbackInvites {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        val output = CopyOnWriteArrayList<String>()
        val result = listenInBackground(CliCommand.PairListen(null, 0, dir), output)
        val invite = awaitInvite(output)
        assertTrue(output.any { it.contains('\u2580') }, "a terminal QR must be printed")
        val peer = PairingTransport.initiator(invite.addresses.first(), invite.pairingPort, phone, invite.secret)
        assertEquals(invite.fingerprintHex, peer.fingerprint.hex, "the link must identify the host that actually paired")
        assertEquals(0, result.get(10, TimeUnit.SECONDS))
        assertNotNull(QlipbodState.at(dir).trust.find(phone.fingerprint))
    }

    @Test
    fun `listen hands the window to a running daemon so pairing works without stopping it`() = withLoopbackInvites {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        val runtime = QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, dataDir = dir), Platform(), {})
        try {
            runtime.start()
            val pairingPort = ServerSocket(0).use { it.localPort }
            val output = CopyOnWriteArrayList<String>()
            val result = listenInBackground(CliCommand.PairListen(null, pairingPort, dir), output)
            val invite = awaitInvite(output)
            var paired = false
            val deadline = System.currentTimeMillis() + 10_000
            while (!paired && System.currentTimeMillis() < deadline) {
                try {
                    PairingTransport.initiator(invite.addresses.first(), invite.pairingPort, phone, invite.secret)
                    paired = true
                } catch (_: PairingFailedException) {
                    Thread.sleep(50)
                }
            }
            assertTrue(paired, "the running daemon never opened the pairing window")
            assertEquals(0, result.get(20, TimeUnit.SECONDS))
            assertNotNull(runtime.daemon.trustStore.find(phone.fingerprint), "the live trust store must learn the phone")
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `listen explains itself when the machine has no LAN address`() {
        val original = QlipbodCli.lanAddresses
        QlipbodCli.lanAddresses = { emptyList() }
        try {
            val output = mutableListOf<String>()
            assertEquals(1, QlipbodCli.runListen(CliCommand.PairListen(null, 0, tempDir())) { output += it })
            assertTrue(output.joinToString().contains("no LAN IPv4 address"))
        } finally {
            QlipbodCli.lanAddresses = original
        }
    }

    @Test
    fun `typed PIN listen advertises the window while the daemon is stopped`() {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        val output = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()
        val advertiser = PairingAdvertiser { _, port -> events += "advertise:$port"; AutoCloseable { events += "withdraw" } }
        val result = CompletableFuture<Int>()
        thread(name = "test-pin-listener") {
            try { result.complete(QlipbodCli.runListen(CliCommand.PairListen(null, 0, dir, qr = false), advertiser) { output += it }) }
            catch (error: Throwable) { result.completeExceptionally(error) }
        }
        await(10_000) { output.any { it.contains("PIN ") } }
        val line = output.first { it.contains("pairing port") }
        val port = Regex("pairing port (\\d+)").find(line)!!.groupValues[1].toInt()
        val pin = Regex("PIN (\\d{6})").find(line)!!.groupValues[1]
        PairingTransport.initiator("127.0.0.1", port, phone, pin)
        assertEquals(0, result.get(10, TimeUnit.SECONDS))
        assertEquals(listOf("advertise:$port", "withdraw"), events.toList())
        assertNotNull(QlipbodState.at(dir).trust.find(phone.fingerprint))
    }

    @Test
    fun `typed PIN listen is hosted by a running daemon so nothing has to be stopped`() {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        val runtime = QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, dataDir = dir), Platform(), {})
        try {
            runtime.start()
            val pairingPort = ServerSocket(0).use { it.localPort }
            val output = CopyOnWriteArrayList<String>()
            val result = listenInBackground(CliCommand.PairListen(null, pairingPort, dir, qr = false), output)
            await(10_000) { output.any { it.contains("PIN ") } }
            val pin = Regex("PIN (\\d{6})").find(output.first { it.contains("PIN ") })!!.groupValues[1]
            var paired = false
            val deadline = System.currentTimeMillis() + 10_000
            while (!paired && System.currentTimeMillis() < deadline) {
                try {
                    PairingTransport.initiator("127.0.0.1", pairingPort, phone, pin)
                    paired = true
                } catch (_: PairingFailedException) {
                    Thread.sleep(50)
                }
            }
            assertTrue(paired)
            assertEquals(0, result.get(20, TimeUnit.SECONDS))
            assertNotNull(runtime.daemon.trustStore.find(phone.fingerprint))
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `an explicit address override goes into the link instead of the detected LAN addresses`() {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        val original = QlipbodCli.lanAddresses
        QlipbodCli.lanAddresses = { listOf("203.0.113.9") } // must be ignored
        try {
            val output = CopyOnWriteArrayList<String>()
            val result = listenInBackground(CliCommand.PairListen(null, 0, dir, addresses = listOf("127.0.0.1")), output)
            val invite = awaitInvite(output)
            assertEquals(listOf("127.0.0.1"), invite.addresses)
            PairingTransport.initiator("127.0.0.1", invite.pairingPort, phone, invite.secret)
            assertEquals(0, result.get(10, TimeUnit.SECONDS))
        } finally {
            QlipbodCli.lanAddresses = original
        }
    }

    @Test
    fun `the QR points at the join page, which is up while the window is open and carries the same invite`() = withLoopbackInvites {
        val dir = tempDir()
        val joinPort = ServerSocket(0).use { it.localPort }
        val output = CopyOnWriteArrayList<String>()
        val result = listenInBackground(CliCommand.PairListen(null, 0, dir, joinPort = joinPort), output)
        val invite = awaitInvite(output)
        val joinLine = output.first { it.contains("/join#") }
        val joinUrl = Regex("http://\\S+/join#\\S+").find(joinLine)!!.value
        assertEquals(invite, PairingInvite.parse(joinUrl, allowLoopback = true))
        assertEquals(200, (URI("http://127.0.0.1:$joinPort/join").toURL().openConnection() as HttpURLConnection).responseCode)
        PairingTransport.initiator(invite.addresses.first(), invite.pairingPort, wireIdentity("phone"), invite.secret)
        assertEquals(0, result.get(10, TimeUnit.SECONDS))
    }
}
