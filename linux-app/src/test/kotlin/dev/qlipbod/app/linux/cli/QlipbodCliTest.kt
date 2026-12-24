package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.FakeDiscovery
import dev.qlipbod.app.linux.daemon.await
import dev.qlipbod.app.linux.daemon.newWireDaemon
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.sync.discovery.DiscoveredDevice
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.daemon.LiveConnection
import dev.qlipbod.sync.daemon.LiveStatus
import dev.qlipbod.sync.daemon.LiveStatusStore
import dev.qlipbod.sync.storage.JsonTrustStorage
import dev.qlipbod.sync.storage.StateDirectoryLock
import dev.qlipbod.sync.trust.TrustStore
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The `qlipbod` command surface, exercised end to end (pairing, state, daemon wiring). */
class QlipbodCliTest {

    @Test
    fun `browser listener follows daemon lifecycle and releases its state lock`() {
        val dir = tempDir()
        val output = CopyOnWriteArrayList<String>()
        val runtime = QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, webPort = 0, dataDir = dir), FakePlatform(), { output += it })
        var webPort = 0
        try {
            runtime.start()
            val link = Regex("http://127\\.0\\.0\\.1:(\\d+)/#owner=[a-f0-9]{64}").find(output.joinToString())!!
            webPort = link.groupValues[1].toInt()
            val request = java.net.http.HttpRequest.newBuilder(java.net.URI("http://127.0.0.1:$webPort/")).build()
            val response = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString())
            assertEquals(200, response.statusCode())
            assertTrue(response.body().contains("Browser companion"))
        } finally { runtime.close() }
        kotlin.test.assertFailsWith<java.net.ConnectException> { java.net.Socket("127.0.0.1", webPort).close() }
        dev.qlipbod.sync.storage.StateDirectoryLock.acquire(dir).close()
    }

    @Test
    fun `browser init creates separate TLS material and CLI enables only its covered host`() {
        val dir = tempDir()
        val output = mutableListOf<String>()
        assertEquals(0, QlipbodCli.run(arrayOf("browser-init", "--host", "localhost", "--data-dir", dir.path), FakePlatform(), { output += it }))
        val ca = File(dir, "web/browser-ca.crt").readBytes()
        assertTrue(output.joinToString().contains("verify CA SHA-256"))
        assertEquals(1, QlipbodCli.run(arrayOf("browser-init", "--host", "localhost", "--data-dir", dir.path), FakePlatform(), {}))
        assertTrue(ca.contentEquals(File(dir, "web/browser-ca.crt").readBytes()))
        QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, webPort = 0, webHost = "localhost", dataDir = dir), FakePlatform(), {}).use {
            it.start()
        }
        kotlin.test.assertFails {
            QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, webPort = 0, webHost = "not-covered.local", dataDir = dir), FakePlatform(), {})
        }
        dev.qlipbod.sync.storage.StateDirectoryLock.acquire(dir).close()
    }

    @Test
    fun `explicit pairing listener and CLI initiator persist both identity bindings`() {
        val listenerDir = tempDir()
        val initiatorDir = tempDir()
        val port = java.util.concurrent.CompletableFuture<Int>()
        val result = java.util.concurrent.CompletableFuture<Int>()
        val listener = thread(name = "test-cli-pair-listener") {
            try {
                result.complete(QlipbodCli.runListen(CliCommand.PairListen("482913", 0, listenerDir)) { line ->
                    Regex("pairing port (\\d+)").find(line)?.let { port.complete(it.groupValues[1].toInt()) }
                })
            } catch (error: Throwable) { result.completeExceptionally(error); port.completeExceptionally(error) }
        }
        try {
            assertEquals(0, QlipbodCli.run(arrayOf("pair", "127.0.0.1", "--pin", "482913",
                "--pairing-port", port.get(10, java.util.concurrent.TimeUnit.SECONDS).toString(),
                "--data-dir", initiatorDir.path), FakePlatform(), {}))
            assertEquals(0, result.get(10, java.util.concurrent.TimeUnit.SECONDS))
            val a = QlipbodState.at(listenerDir)
            val b = QlipbodState.at(initiatorDir)
            assertEquals(b.identity.deviceId, a.trust.find(b.identity.fingerprint)?.deviceId)
            assertEquals(a.identity.deviceId, b.trust.find(a.identity.fingerprint)?.deviceId)
        } finally { listener.join(15_000) }
    }

    @Test
    fun `devices and unpair manage persisted trust without platform resources`() {
        val dir = tempDir()
        val phone = wireIdentity("phone")
        QlipbodState.at(dir).trust.add(phone.fingerprint, "phone")
        val output = mutableListOf<String>()
        assertEquals(0, QlipbodCli.run(arrayOf("devices", "--data-dir", dir.path), FakePlatform(), { output += it }))
        assertTrue(output.joinToString().contains(phone.fingerprint.hex))
        assertEquals(0, QlipbodCli.run(arrayOf("unpair", phone.fingerprint.hex, "--data-dir", dir.path), FakePlatform(), {}))
        assertTrue(QlipbodState.at(dir).trust.all().isEmpty())
    }

    @Test
    fun `pause and resume persist an explicit sync policy`() {
        val dir = tempDir()
        assertEquals(0, QlipbodCli.run(arrayOf("pause", "--data-dir", dir.path), FakePlatform(), {}))
        assertTrue(File(dir, "paused").exists())
        val output = mutableListOf<String>()
        assertEquals(0, QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), { output += it }))
        assertTrue(output.joinToString().contains("paused"))
        assertEquals(0, QlipbodCli.run(arrayOf("resume", "--data-dir", dir.path), FakePlatform(), {}))
        assertTrue(!File(dir, "paused").exists())
    }

    private fun tempDir(): File = createTempDirectory("qlipbod-cli").toFile()

    private class FakePlatform(
        val clipboard: ClipboardAdapter = FakeClipboard(),
        val discovery: DiscoveryService = FakeDiscovery(),
    ) : QlipbodPlatform {
        override fun newClipboard() = clipboard
        override fun newDiscovery() = discovery
        override fun close() = Unit
    }

    /**
     * A corrupt `trust.json` silently emptying the pairing list is the worst outcome for a
     * user with no other copy: it looks like everything is fine while every device is
     * un-paired. The CLI must say so and keep the unreadable file (plan §13).
     */
    @Test
    fun `status and doctor surface an unreadable trust store instead of quietly un-pairing`() {
        val dir = tempDir()
        File(dir, "trust.json").writeText("{truncated")

        val status = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), out = { status += it }))
        assertTrue(status.any { it.contains("trust.json") && it.contains("unreadable") }, status.joinToString("\n"))
        assertTrue(status.any { it.contains("paired devices: 0") }, status.joinToString("\n"))

        // A second corruption after the first quarantine: `doctor` must detect it on its own,
        // not merely list what an earlier command already moved aside.
        File(dir, "trust.json").writeText("{truncated again")

        val doctor = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("doctor", "--data-dir", dir.path), FakePlatform(), out = { doctor += it }))
        assertTrue(doctor.any { it.contains("trust.json") && it.contains("unreadable") }, doctor.joinToString("\n"))
        assertTrue(doctor.any { it.contains("quarantine") && it.contains("trust.json") }, doctor.joinToString("\n"))
        assertEquals(2, dir.listFiles()!!.count { it.name.startsWith("trust.json.corrupt-") })
    }

    /**
     * `status` used to be honest only by disclaiming live state. Now the daemon publishes a
     * heartbeat, so the claim can be real — and must be withdrawn the moment it is not
     * (plan §13): no daemon, no live line; a crashed daemon must not look connected.
     */
    @Test
    fun `status reports live connection health while the daemon runs and forgets it after`() {
        val dir = tempDir()
        val runtime = QlipbodCli.buildRuntime(CliCommand.Start(syncPort = 0, dataDir = dir), FakePlatform(), { })
        val during = mutableListOf<String>()
        try {
            runtime.start()
            assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), out = { during += it }))
            assertTrue(during.any { it.startsWith("daemon: running") }, during.joinToString("\n"))
            assertTrue(during.any { it.contains("sync port ${runtime.boundPort}") }, during.joinToString("\n"))
            assertTrue(during.any { it == "connections: none connected" }, during.joinToString("\n"))
        } finally { runtime.close() }

        val after = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), out = { after += it }))
        assertTrue(after.any { it.startsWith("daemon: not running") }, after.joinToString("\n"))
        assertTrue(after.none { it.startsWith("connections: ") }, "no live connection claim without a daemon")
    }

    @Test
    fun `status treats an abandoned heartbeat as stale instead of connected`() {
        val dir = tempDir()
        LiveStatusStore(File(dir, "runtime-status.json")).write(
            LiveStatus(
                daemonFingerprint = "a".repeat(64), syncPort = 4343, paused = false,
                connections = listOf(LiveConnection("b".repeat(64), System.currentTimeMillis() - 130_000)),
                heartbeatEpochMillis = System.currentTimeMillis() - 120_000,
            ),
        )

        val out = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), out = { out += it }))
        assertTrue(out.any { it.startsWith("daemon: not running") && it.contains("last heartbeat") }, out.joinToString("\n"))
        assertTrue(out.none { it.contains("b".repeat(64)) }, "a stale peer list must never be presented as live")
    }

    /**
     * A connection line is only useful with the paired label and whether clips are actually
     * moving: "connected" alone still leaves the user guessing (plan §13).
     */
    @Test
    fun `status shows each live connection with its paired label and clip activity`() {
        val dir = tempDir()
        val peer = dev.qlipbod.sync.crypto.Fingerprint.ofDigest(
            dev.qlipbod.sync.crypto.Sha256.digest("phone".encodeToByteArray()))
        JsonTrustStorage(File(dir, "trust.json")).save(
            listOf(dev.qlipbod.sync.trust.TrustedPeer(peer, "Keres' Pixel", 0L)))

        val now = System.currentTimeMillis()
        // Holding the owner lock in-process is the same signal a running daemon gives.
        StateDirectoryLock.acquire(dir).use {
            LiveStatusStore(File(dir, "runtime-status.json")).write(LiveStatus(
                daemonFingerprint = "a".repeat(64), syncPort = 4343, paused = false,
                connections = listOf(LiveConnection(
                    fingerprint = peer.hex,
                    connectedSinceEpochMillis = now - 42_000,
                    lastActivityEpochMillis = now - 5_000,
                    lastReceivedAtEpochMillis = now - 5_000,
                    lastSentAtEpochMillis = now - 12_000,
                )),
                heartbeatEpochMillis = now,
            ))

            val out = mutableListOf<String>()
            assertEquals(QlipbodCli.EXIT_OK,
                QlipbodCli.run(arrayOf("status", "--data-dir", dir.path), FakePlatform(), out = { out += it }))

            assertTrue(out.any { it == "connections: 1 connected" }, out.joinToString("\n"))
            val line = out.single { it.contains(peer.hex) }
            assertTrue(line.contains("Keres' Pixel"), line)
            assertTrue(line.contains("connected") && line.contains("last activity"), line)
            assertTrue(line.contains("received") && line.contains("sent"), line)
        }
    }

    @Test
    fun `help prints usage and succeeds`() {
        val out = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_OK, QlipbodCli.run(arrayOf("help"), FakePlatform(), out = { out += it }))
        assertTrue(out.joinToString().contains("usage:"))
    }

    @Test
    fun `an unknown command prints an error and fails`() {
        val out = mutableListOf<String>()
        assertEquals(QlipbodCli.EXIT_FAILURE, QlipbodCli.run(arrayOf("bogus"), FakePlatform(), out = { out += it }))
        assertTrue(out.joinToString().contains("unknown command 'bogus'"))
        assertTrue(out.joinToString().contains("usage:"))
    }

    @Test
    fun `pair with a matching pin pins the confirmed fingerprint in the trust store and succeeds`() {
        val dataDir = tempDir()
        val phone = wireIdentity("phone")
        val pin = "2468"
        val pairServer = ServerSocket(0)
        val responderErrors = CopyOnWriteArrayList<Throwable>()
        val responder = thread(name = "test-pair-responder") {
            try { PairingTransport.responder(pairServer, phone, pin) } catch (e: Throwable) { responderErrors += e }
        }

        val out = mutableListOf<String>()
        val code = QlipbodCli.run(
            arrayOf(
                "pair", "127.0.0.1", "--pin", pin,
                "--pairing-port", pairServer.localPort.toString(),
                "--data-dir", dataDir.path,
            ),
            FakePlatform(),
            out = { out += it },
        )
        responder.join(5_000)
        pairServer.close()

        assertEquals(QlipbodCli.EXIT_OK, code)
        assertEquals(emptyList<Throwable>(), responderErrors, "the responder side must also succeed")
        assertTrue(out.joinToString().contains("paired with phone"), "banner mentions the peer: $out")

        val persisted = TrustStore(JsonTrustStorage(File(dataDir, "trust.json")))
        assertTrue(persisted.isTrusted(phone.fingerprint), "the confirmed fingerprint is pinned on disk")
    }

    @Test
    fun `pair with a mismatched pin fails and leaves the trust store untouched`() {
        val dataDir = tempDir()
        val phone = wireIdentity("phone")
        val pairServer = ServerSocket(0)
        val responderErrors = CopyOnWriteArrayList<Throwable>()
        val responder = thread(name = "test-pair-responder") {
            try { PairingTransport.responder(pairServer, phone, "2468") } catch (e: Throwable) { responderErrors += e }
        }

        val out = mutableListOf<String>()
        val code = QlipbodCli.run(
            arrayOf(
                "pair", "127.0.0.1", "--pin", "9999",
                "--pairing-port", pairServer.localPort.toString(),
                "--data-dir", dataDir.path,
            ),
            FakePlatform(),
            out = { out += it },
        )
        responder.join(5_000)
        pairServer.close()

        assertEquals(QlipbodCli.EXIT_FAILURE, code)
        assertTrue(out.joinToString().contains("failed"), "reports the failure: $out")
        val persisted = TrustStore(JsonTrustStorage(File(dataDir, "trust.json")))
        assertTrue(persisted.all().isEmpty(), "nothing may be trusted from a failed pairing")
    }

    @Test
    fun `state persists identity and trust across boots`() {
        val dataDir = tempDir()
        val boot1 = QlipbodState.at(dataDir)
        val phone = wireIdentity("phone")
        boot1.trust.add(phone.fingerprint, "phone")

        val boot2 = QlipbodState.at(dataDir)
        assertEquals(boot1.identity.fingerprint, boot2.identity.fingerprint, "identity survives restart")
        assertEquals(boot1.identity.deviceId, boot2.identity.deviceId)
        assertEquals("phone", boot2.trust.find(phone.fingerprint)?.label, "trust survives restart")
    }

    @Test
    fun `pair then start auto-connects the paired device over discovery`() {
        val dataDir = tempDir()
        val pin = "2468"

        // The laptop identity the CLI will generate and persist on `start`.
        val laptop = QlipbodState.at(dataDir).identity

        // The phone (its own daemon) answers the pairing exchange, then a TCP accept.
        val phoneId = wireIdentity("phone")
        val phoneClip = FakeClipboard()
        val laptopFp = laptop.fingerprint
        val phoneTrust = TrustStore(dev.qlipbod.app.linux.daemon.MemTrustStorage()).also { it.add(laptopFp, "laptop") }
        val phone = newWireDaemon(phoneId, phoneClip, phoneTrust)

        // 1. Run `pair` through the CLI: the phone responder presents the same PIN.
        val pairServer = ServerSocket(0)
        val responder = thread(name = "test-pair-responder") {
            runCatching { PairingTransport.responder(pairServer, phoneId, pin) }
        }
        val pairOut = mutableListOf<String>()
        assertEquals(
            QlipbodCli.EXIT_OK,
            QlipbodCli.run(
                arrayOf(
                    "pair", "127.0.0.1", "--pin", pin,
                    "--pairing-port", pairServer.localPort.toString(),
                    "--data-dir", dataDir.path,
                ),
                FakePlatform(),
                out = { pairOut += it },
            ),
        )
        responder.join(5_000)
        pairServer.close()

        // 2. Start the daemon exactly as the CLI would, using the same data dir.
        val laptopClip = FakeClipboard()
        val discovery = FakeDiscovery()
        val platform = FakePlatform(clipboard = laptopClip, discovery = discovery)
        val runtime = QlipbodCli.buildRuntime(
            CliCommand.Start(syncPort = 0, pollIntervalMs = 20, dataDir = dataDir),
            platform,
            out = { },
        )
        runtime.start()

        // 3. The phone appears on discovery → the paired badge auto-connects it.
        val phoneServer = ServerSocket(0)
        val acceptErrors = CopyOnWriteArrayList<Throwable>()
        val accept = thread(name = "test-phone-accept") {
            try { phone.acceptOn(phoneServer) } catch (e: Throwable) { acceptErrors += e }
        }
        await { discovery.browsing } // browse runs on its own thread inside the runtime
        discovery.find(
            DiscoveredDevice(
                label = "phone", address = "127.0.0.1", port = phoneServer.localPort,
                fingerprintHex = phoneId.fingerprint.hex,
            ),
        )
        accept.join(5_000)
        assertEquals(emptyList<Throwable>(), acceptErrors, "the phone-side handshake must succeed")
        await { runtime.daemon.isConnected(phoneId.fingerprint) }

        laptopClip.value = "via the cli"
        await { phoneClip.value == "via the cli" }
        assertEquals("via the cli", phoneClip.value, "clip flows end to end from a CLI-paired device")

        runtime.close()
        phoneServer.close()
    }
}
