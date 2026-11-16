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
}
