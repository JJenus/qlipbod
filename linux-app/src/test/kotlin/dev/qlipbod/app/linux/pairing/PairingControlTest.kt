package dev.qlipbod.app.linux.pairing

import dev.qlipbod.app.linux.daemon.MemTrustStorage
import dev.qlipbod.app.linux.daemon.await
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.sync.pairing.PairingFailedException
import dev.qlipbod.sync.pairing.PairingTransport
import dev.qlipbod.sync.storage.SecureFiles
import dev.qlipbod.sync.trust.TrustStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.net.ServerSocket
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairingControlTest {
    private val secret = "K7Q2M9XPD4RTW3HZ6VNB"
    private fun tempDir(): File = createTempDirectory("qlipbod-control").toFile()
    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun `a request is validated strictly`() {
        val dir = tempDir()
        val file = File(dir, PairingControl.REQUEST_FILE)
        val written = PairingControl.Request("REQ1", secret, 120, 4344)
        PairingControl.write(dir, written)
        assertEquals(written, PairingControl.readRequest(file))
        listOf(
            "id=REQ1\nsecret=short\nttl=120\nport=4344\n",
            "id=REQ1\nsecret=$secret\nttl=5\nport=4344\n",
            "id=REQ1\nsecret=$secret\nttl=9999\nport=4344\n",
            "id=REQ1\nsecret=$secret\nttl=120\nport=0\n",
            "id=bad id\nsecret=$secret\nttl=120\nport=4344\n",
            "garbage",
        ).forEach { content ->
            SecureFiles.write(file, content)
            assertNull(PairingControl.readRequest(file), "should reject: $content")
        }
    }

    @Test
    fun `the daemon opens a window on request, pairs the phone live, and reports back`() {
        val dir = tempDir()
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        val port = freePort()
        PairingControlServer(dir, host, trust, {}, pollMillis = 20).use { server ->
            server.start()
            PairingControl.write(dir, PairingControl.Request("REQ1", secret, 30, port))
            var paired = false
            val deadline = System.currentTimeMillis() + 10_000
            while (!paired && System.currentTimeMillis() < deadline) {
                try {
                    PairingTransport.initiator("127.0.0.1", port, phone, secret)
                    paired = true
                } catch (_: PairingFailedException) {
                    Thread.sleep(50) // the window is not open yet
                }
            }
            assertTrue(paired, "the daemon never opened the pairing window")
            val result = assertNotNull(PairingControl.awaitResult(dir, "REQ1", 10_000))
            assertEquals("paired", result["status"])
            assertEquals(phone.fingerprint.hex, result["fingerprint"])
            assertNotNull(trust.find(phone.fingerprint))
            assertTrue(!File(dir, PairingControl.REQUEST_FILE).exists(), "the secret-bearing request must be deleted")
        }
    }

    @Test
    fun `a malformed request is discarded without opening anything`() {
        val dir = tempDir()
        PairingControlServer(dir, wireIdentity("desktop"), TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
            server.start()
            SecureFiles.write(File(dir, PairingControl.REQUEST_FILE), "id=x\n")
            await(5_000) { !File(dir, PairingControl.REQUEST_FILE).exists() }
            assertTrue(!File(dir, PairingControl.RESULT_FILE).exists())
        }
    }

    @Test
    fun `a busy pairing port is reported as a failure not a hang`() {
        val dir = tempDir()
        ServerSocket(0).use { taken ->
            PairingControlServer(dir, wireIdentity("desktop"), TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
                server.start()
                PairingControl.write(dir, PairingControl.Request("REQ2", secret, 30, taken.localPort))
                val result = assertNotNull(PairingControl.awaitResult(dir, "REQ2", 10_000))
                assertEquals("failed", result["status"])
                assertTrue(result["detail"]!!.contains("unavailable"))
            }
        }
    }

    @Test
    fun `a nearby request carries its flag and defaults to false`() {
        val dir = tempDir()
        val file = File(dir, PairingControl.REQUEST_FILE)
        PairingControl.write(dir, PairingControl.Request("REQ3", "482913", 120, 4344, nearby = true))
        assertEquals(true, PairingControl.readRequest(file)?.nearby)
        SecureFiles.write(file, "id=REQ3\nsecret=482913\nttl=120\nport=4344\nissued=${System.currentTimeMillis() / 1000}\n")
        assertEquals(false, PairingControl.readRequest(file)?.nearby)
    }

    @Test
    fun `a nearby window is advertised while open, withdrawn afterwards, and allows exactly one attempt`() {
        val dir = tempDir()
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        val port = freePort()
        val events = CopyOnWriteArrayList<String>()
        val advertiser = PairingAdvertiser { _, advertisedPort ->
            events += "advertise:$advertisedPort"
            AutoCloseable { events += "withdraw" }
        }
        PairingControlServer(dir, host, trust, {}, advertiser = advertiser, pollMillis = 20).use { server ->
            server.start()
            PairingControl.write(dir, PairingControl.Request("REQ4", "482913", 30, port, nearby = true))
            await(5_000) { events.contains("advertise:$port") }
            var failed = false
            val deadline = System.currentTimeMillis() + 10_000
            while (!failed && System.currentTimeMillis() < deadline) {
                try {
                    PairingTransport.initiator("127.0.0.1", port, phone, "000000")
                } catch (error: PairingFailedException) {
                    failed = !(error.message ?: "").startsWith("could not connect")
                    if (!failed) Thread.sleep(50)
                }
            }
            assertTrue(failed, "the wrong PIN must be rejected")
            val result = assertNotNull(PairingControl.awaitResult(dir, "REQ4", 10_000))
            assertEquals("failed", result["status"], "a typed PIN gets one attempt")
            await { events.contains("withdraw") }
            assertNull(trust.find(phone.fingerprint))
        }
    }

    @Test
    fun `the daemon reports open once the port is listening, before anyone connects, then the final outcome`() {
        val dir = tempDir()
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val port = freePort()
        PairingControlServer(dir, host, TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
            server.start()
            PairingControl.write(dir, PairingControl.Request("REQ5", secret, 30, port))
            val open = assertNotNull(PairingControl.awaitResult(dir, "REQ5", 10_000) { it == "open" || it == "failed" })
            assertEquals("open", open["status"])
            // The advertised port must already accept a pairing: this is what makes an instant scan safe.
            PairingTransport.initiator("127.0.0.1", port, phone, secret)
            assertEquals("paired", assertNotNull(PairingControl.awaitResult(dir, "REQ5", 10_000))["status"])
        }
    }

    @Test
    fun `a newer request replaces an open window instead of waiting for it to expire`() {
        val dir = tempDir()
        val host = wireIdentity("desktop")
        val phone = wireIdentity("phone")
        val trust = TrustStore(MemTrustStorage())
        val firstPort = freePort()
        val secondPort = freePort()
        PairingControlServer(dir, host, trust, {}, pollMillis = 20).use { server ->
            server.start()
            PairingControl.write(dir, PairingControl.Request("REQ6", secret, 120, firstPort))
            assertNotNull(PairingControl.awaitResult(dir, "REQ6", 10_000) { it == "open" })
            PairingControl.write(dir, PairingControl.Request("REQ7", secret, 120, secondPort))
            assertEquals("open", assertNotNull(PairingControl.awaitResult(dir, "REQ7", 10_000) { it == "open" || it == "failed" })["status"])
            assertFailsWith<PairingFailedException> { PairingTransport.initiator("127.0.0.1", firstPort, phone, secret) }
            PairingTransport.initiator("127.0.0.1", secondPort, phone, secret)
            assertEquals("paired", assertNotNull(PairingControl.awaitResult(dir, "REQ7", 10_000))["status"])
        }
    }

    @Test
    fun `a request without an issue time is rejected`() {
        val file = File(tempDir(), PairingControl.REQUEST_FILE)
        SecureFiles.write(file, "id=REQ8\nsecret=$secret\nttl=120\nport=4344\n")
        assertNull(PairingControl.readRequest(file))
    }

    @Test
    fun `a stale request left by an impatient CLI is ignored and never opens a window`() {
        val dir = tempDir()
        val port = freePort()
        val stale = System.currentTimeMillis() / 1000 - 120
        PairingControlServer(dir, wireIdentity("desktop"), TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
            PairingControl.write(dir, PairingControl.Request("REQ9", secret, 120, port, issuedAtEpochSeconds = stale))
            server.start() // a daemon that starts after the request was written
            await(5_000) { !File(dir, PairingControl.REQUEST_FILE).exists() }
            Thread.sleep(300)
            assertFailsWith<PairingFailedException> { PairingTransport.initiator("127.0.0.1", port, wireIdentity("phone"), secret) }
            assertTrue(!File(dir, PairingControl.RESULT_FILE).exists())
        }
    }

    @Test
    fun `withdrawing a request removes only our own`() {
        val dir = tempDir()
        val file = File(dir, PairingControl.REQUEST_FILE)
        PairingControl.write(dir, PairingControl.Request("MINE", secret, 120, 4344))
        PairingControl.deleteRequest(dir, "SOMEONEELSE")
        assertTrue(file.exists(), "another run's request must survive")
        PairingControl.deleteRequest(dir, "MINE")
        assertTrue(!file.exists())
    }

    @Test
    fun `a QR window also serves the join page, reports it, and closes it with the window`() {
        val dir = tempDir()
        val port = freePort()
        val joinPort = freePort()
        PairingControlServer(dir, wireIdentity("desktop"), TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
            server.start()
            PairingControl.write(dir, PairingControl.Request("REQJ", secret, 30, port, joinPort = joinPort))
            val open = assertNotNull(PairingControl.awaitResult(dir, "REQJ", 10_000) { it == "open" || it == "failed" })
            assertEquals("ok", open["join"])
            val page = URI("http://127.0.0.1:$joinPort/join").toURL().openConnection() as HttpURLConnection
            assertEquals(200, page.responseCode)
            PairingTransport.initiator("127.0.0.1", port, wireIdentity("phone"), secret)
            assertNotNull(PairingControl.awaitResult(dir, "REQJ", 10_000))
            await(5_000) { runCatching { ServerSocket(joinPort).close() }.isSuccess } // the port is free again
        }
    }

    @Test
    fun `a busy join port does not stop the pairing window and is reported`() {
        val dir = tempDir()
        val port = freePort()
        ServerSocket(0).use { taken ->
            PairingControlServer(dir, wireIdentity("desktop"), TrustStore(MemTrustStorage()), {}, pollMillis = 20).use { server ->
                server.start()
                PairingControl.write(dir, PairingControl.Request("REQK", secret, 30, port, joinPort = taken.localPort))
                val open = assertNotNull(PairingControl.awaitResult(dir, "REQK", 10_000) { it == "open" || it == "failed" })
                assertEquals("open", open["status"])
                assertEquals("failed", open["join"])
            }
        }
    }
}
