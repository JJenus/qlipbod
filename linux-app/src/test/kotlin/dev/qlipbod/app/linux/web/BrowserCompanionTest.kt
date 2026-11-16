package dev.qlipbod.app.linux.web

import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.newTestDaemon
import dev.qlipbod.app.linux.daemon.trustFor
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BrowserCompanionTest {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @Test
    fun `loopback UI requires owner authorization and blocks cross origin requests`() {
        val dir = createTempDirectory("qlipbod-browser-http").toFile()
        val clipboard = FakeClipboard("private boot clipboard")
        val daemon = newTestDaemon("desktop", clipboard, trustFor("desktop"))
        try {
            BrowserCompanion(daemon, dir, port = 0).use { web ->
                web.start()
                fun request(path: String, method: String = "GET", body: String = "", authorized: Boolean = true,
                    origin: String = web.ownerOrigin): HttpResponse<String> {
                    val builder = HttpRequest.newBuilder(URI(web.ownerOrigin + path)).timeout(Duration.ofSeconds(5))
                        .header("X-Qlipbod-Request", "1").header("Origin", origin)
                    if (authorized) builder.header("Authorization", "Bearer ${web.ownerToken}")
                    if (method == "POST") builder.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                }
                val page = client.send(HttpRequest.newBuilder(URI(web.ownerOrigin)).build(), HttpResponse.BodyHandlers.ofString())
                assertEquals(200, page.statusCode())
                assertFalse(page.body().contains("private boot clipboard"))
                assertEquals("no-store", page.headers().firstValue("Cache-Control").orElse(""))
                assertTrue(page.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"))
                assertEquals(401, request("/api/clipboard", authorized = false).statusCode())
                assertEquals(403, request("/api/clipboard", origin = "https://attacker.example").statusCode())
                assertTrue(request("/api/clipboard").body().contains("null"), "boot clipboard must not be exposed")
                assertEquals(200, request("/api/clipboard", "POST", "{\"text\":\"from browser\"}").statusCode())
                assertEquals("from browser", clipboard.value)
                assertEquals(1, daemon.broadcastLog.size)
                assertFalse(daemon.poll(), "manual browser writes must not bounce through the OS")
                val snapshot = request("/api/clipboard")
                assertEquals("from browser", Json.parseToJsonElement(snapshot.body()).jsonObject["text"]!!.jsonPrimitive.content)
                assertEquals(413, request("/api/clipboard", "POST", "{\"text\":\"${"x".repeat(1_000_001)}\"}").statusCode())
                assertEquals("from browser", clipboard.value)
                assertEquals(409, request("/api/invite", "POST", "{}").statusCode(), "phone invites require HTTPS")
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    @Test
    fun `LAN binding refuses plaintext even if an owner token would be available`() {
        val dir = createTempDirectory("qlipbod-browser-http").toFile()
        val daemon = newTestDaemon("desktop", FakeClipboard(), trustFor("desktop"))
        try {
            assertFails { BrowserCompanion(daemon, dir, port = 0, bind = InetAddress.getByName("0.0.0.0")) }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    @Test
    fun `invalid methods bodies hosts and missing CSRF headers cannot change clipboard`() {
        val dir = createTempDirectory("qlipbod-browser-http").toFile()
        val clipboard = FakeClipboard("private")
        val daemon = newTestDaemon("desktop", clipboard, trustFor("desktop"))
        try {
            BrowserCompanion(daemon, dir, 0).use { web ->
                web.start()
                fun call(body: String, contentType: String = "application/json", header: Boolean = true): Int {
                    val request = HttpRequest.newBuilder(URI(web.ownerOrigin + "/api/clipboard"))
                        .header("Origin", web.ownerOrigin).header("Authorization", "Bearer ${web.ownerToken}")
                        .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body))
                    if (header) request.header("X-Qlipbod-Request", "1")
                    return client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode()
                }
                assertEquals(400, call("{bad json"))
                assertEquals(400, call("{\"text\":123}"))
                assertEquals(400, call("{\"text\":\"x\",\"sensitive\":true}"))
                assertEquals(415, call("text", "text/plain"))
                assertEquals(403, call("{\"text\":\"x\"}", header = false))
                val options = HttpRequest.newBuilder(URI(web.ownerOrigin + "/api/clipboard"))
                    .header("Origin", "https://attacker.example").method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build()
                val preflight = client.send(options, HttpResponse.BodyHandlers.ofString())
                assertTrue(preflight.statusCode() >= 400)
                assertTrue(preflight.headers().firstValue("Access-Control-Allow-Origin").isEmpty)
                java.net.Socket("127.0.0.1", URI(web.ownerOrigin).port).use { socket ->
                    socket.soTimeout = 5_000
                    socket.getOutputStream().write("GET /api/clipboard HTTP/1.1\r\nHost: attacker.example\r\nConnection: close\r\n\r\n".toByteArray())
                    assertTrue(socket.getInputStream().bufferedReader().readLine().contains("403"))
                }
                assertEquals("private", clipboard.value)
                assertTrue(daemon.broadcastLog.isEmpty())
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    @Test
    fun `only explicit owner capture exposes boot text and pause blocks every clipboard action`() {
        val dir = createTempDirectory("qlipbod-browser-http").toFile()
        var paused = false
        val clipboard = FakeClipboard("boot text")
        val daemon = dev.qlipbod.sync.daemon.SyncDaemon(
            dev.qlipbod.app.linux.daemon.TestIdentity("desktop"), trustFor("desktop"),
            dev.qlipbod.sync.engine.InMemoryMonotonicClock(), dev.qlipbod.sync.history.ClipHistory(),
            clipboard, isPaused = { paused },
        )
        try {
            BrowserCompanion(daemon, dir, 0).use { web ->
                web.start()
                fun request(path: String, body: String? = null): HttpResponse<String> {
                    val request = HttpRequest.newBuilder(URI(web.ownerOrigin + path))
                        .header("Origin", web.ownerOrigin).header("X-Qlipbod-Request", "1")
                        .header("Authorization", "Bearer ${web.ownerToken}")
                    if (body != null) request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                    return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
                }
                assertFalse(request("/api/clipboard").body().contains("boot text"))
                assertTrue(request("/api/capture", "{}").body().contains("boot text"))
                paused = true
                assertEquals(423, request("/api/clipboard").statusCode())
                assertEquals(423, request("/api/capture", "{}").statusCode())
                assertEquals(423, request("/api/clipboard", "{\"text\":\"blocked\"}").statusCode())
                assertEquals("boot text", clipboard.value)
                assertTrue(request("/api/session").body().contains("\"paused\":true"))
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }
}
