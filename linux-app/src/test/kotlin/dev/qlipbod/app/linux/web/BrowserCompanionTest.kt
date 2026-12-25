package dev.qlipbod.app.linux.web

import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.TestIdentity
import dev.qlipbod.app.linux.daemon.newTestDaemon
import dev.qlipbod.app.linux.daemon.trustFor
import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.settings.SyncSettings
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.trust.TrustedPeer
import java.io.File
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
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
                assertTrue(request("/api/overview").body().contains("\"paused\":true"))
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    @Test
    fun `owner desktop API exposes safe overview devices history and settings without technical identifiers`() {
        val dir = createTempDirectory("qlipbod-browser-owner").toFile()
        var now = 1_700_000_000_000L
        val settings = SyncSettings(File(dir, SyncSettings.FILE_NAME), nowMillis = { now })
        val peerFingerprint = Fingerprint.ofDigest(Sha256.digest("cert-phone".encodeToByteArray()))
        val peer = TrustedPeer(peerFingerprint, "Sam's phone", 111L, DeviceId("phone-device-id-xyz"))
        val trust = TrustStore().apply { add(peer) }
        val clipboard = FakeClipboard("boot secret")
        val daemon = newTestDaemon(
            "desktop", clipboard, trust,
            historyRetentionDays = { settings.historyRetentionDays },
            nowMillis = { now },
        )
        try {
            clipboard.value = "git status --short"
            assertTrue(daemon.poll())
            daemon.engine.onPeerMessage(peer, SyncEvent(
                origin = DeviceId("phone-device-id-xyz"), sequence = 1,
                payload = "Meeting notes for launch", sentAtMillis = now - 60_000,
            ))
            daemon.engine.history.record(SyncEvent(
                origin = DeviceId("phone-device-id-xyz"), sequence = 2,
                payload = "hunter2-secret-token", sensitive = true, sentAtMillis = now - 120_000,
            ))
            BrowserCompanion(daemon, dir, 0, settings = settings).use { web ->
                web.start()
                assertEquals(401, call(web, "/api/overview", token = null).statusCode())
                assertEquals(403, call(web, "/api/overview", origin = "https://attacker.example").statusCode())
                assertEquals(405, call(web, "/api/overview", method = "POST", body = "{}").statusCode())

                val overviewResponse = call(web, "/api/overview")
                assertEquals(200, overviewResponse.statusCode())
                val overview = Json.parseToJsonElement(overviewResponse.body()).jsonObject
                assertEquals(false, overview.getValue("paused").jsonPrimitive.content.toBoolean())
                assertEquals(1, overview.getValue("trustedCount").jsonPrimitive.content.toInt())
                assertEquals(0, overview.getValue("connectedCount").jsonPrimitive.content.toInt())
                assertEquals(3, overview.getValue("historyCount").jsonPrimitive.content.toInt())
                assertEquals(false, overview.getValue("syncSensitive").jsonPrimitive.content.toBoolean())
                assertEquals(30, overview.getValue("historyRetentionDays").jsonPrimitive.content.toInt())
                val recent = overview.getValue("recent").jsonArray
                assertEquals(3, recent.size)
                val protected = recent.first().jsonObject
                assertEquals("protected", protected.getValue("kind").jsonPrimitive.content)
                assertTrue(protected.getValue("text") is JsonNull, "protected previews must stay hidden")
                val overviewDevices = overview.getValue("devices").jsonArray
                assertEquals("Sam's phone", overviewDevices.single().jsonObject.getValue("label").jsonPrimitive.content)
                assertFalse(overviewResponse.body().contains("hunter2-secret-token"))
                assertFalse(overviewResponse.body().contains(peerFingerprint.hex))
                assertFalse(overviewResponse.body().contains(daemon.identity.fingerprint.hex))
                assertFalse(overviewResponse.body().contains("phone-device-id-xyz"))
                assertFalse(overviewResponse.body().contains("desktop"))

                val devicesResponse = call(web, "/api/devices")
                assertEquals(200, devicesResponse.statusCode())
                val device = Json.parseToJsonElement(devicesResponse.body()).jsonObject
                    .getValue("devices").jsonArray.single().jsonObject
                assertTrue(device.getValue("id").jsonPrimitive.content.isNotBlank())
                assertEquals("Sam's phone", device.getValue("label").jsonPrimitive.content)
                assertFalse(device.getValue("online").jsonPrimitive.content.toBoolean())
                assertFalse(devicesResponse.body().contains(peerFingerprint.hex))
                assertFalse(devicesResponse.body().contains("phone-device-id-xyz"))

                val historyResponse = call(web, "/api/history")
                assertEquals(200, historyResponse.statusCode())
                val history = Json.parseToJsonElement(historyResponse.body()).jsonObject
                assertEquals(30, history.getValue("retentionDays").jsonPrimitive.content.toInt())
                val entries = history.getValue("entries").jsonArray.map { it.jsonObject }
                assertEquals(listOf("protected", "text", "code"), entries.map { it.getValue("kind").jsonPrimitive.content })
                assertEquals(listOf(false, false, true), entries.map { it.getValue("fromThisDevice").jsonPrimitive.content.toBoolean() })
                assertTrue(entries[0].getValue("text") is JsonNull)
                assertEquals("Meeting notes for launch", entries[1].getValue("text").jsonPrimitive.content)
                assertEquals("Sam's phone", entries[1].getValue("sourceLabel").jsonPrimitive.content)
                assertEquals("This device", entries[2].getValue("sourceLabel").jsonPrimitive.content)
                assertEquals(3, entries.map { it.getValue("id").jsonPrimitive.content }.toSet().size)
                assertFalse(historyResponse.body().contains("hunter2-secret-token"))
                assertFalse(historyResponse.body().contains(peerFingerprint.hex))
                assertFalse(historyResponse.body().contains("phone-device-id-xyz"))

                val settingsBefore = Json.parseToJsonElement(call(web, "/api/settings").body()).jsonObject
                assertEquals(false, settingsBefore.getValue("syncSensitive").jsonPrimitive.content.toBoolean())
                assertEquals(30, settingsBefore.getValue("historyRetentionDays").jsonPrimitive.content.toInt())

                val sensitive = call(web, "/api/settings/sensitive", "POST", "{\"enabled\":true}")
                assertEquals(200, sensitive.statusCode())
                assertTrue(Json.parseToJsonElement(sensitive.body()).jsonObject
                    .getValue("syncSensitive").jsonPrimitive.content.toBoolean())
                assertTrue(settings.syncSensitive)
                assertEquals(400, call(web, "/api/settings/sensitive", "POST", "{\"enabled\":\"yes\"}").statusCode())
                assertEquals(400, call(web, "/api/settings/sensitive", "POST", "{}").statusCode())

                assertEquals(400, call(web, "/api/settings/retention", "POST", "{\"days\":0}").statusCode())
                assertEquals(400, call(web, "/api/settings/retention", "POST", "{\"days\":-1}").statusCode())
                assertEquals(400, call(web, "/api/settings/retention", "POST", "{\"days\":\"7\"}").statusCode())
                assertEquals(400, call(web, "/api/settings/retention", "POST", "{\"days\":true}").statusCode())
                assertEquals(400, call(web, "/api/settings/retention", "POST", "{}").statusCode())
                assertEquals(30, settings.historyRetentionDays)

                now += 10L * 86_400_000L
                val tightened = call(web, "/api/settings/retention", "POST", "{\"days\":7}")
                assertEquals(200, tightened.statusCode())
                assertEquals(7, Json.parseToJsonElement(tightened.body()).jsonObject
                    .getValue("historyRetentionDays").jsonPrimitive.content.toInt())
                assertEquals(7, settings.historyRetentionDays)
                assertTrue(Json.parseToJsonElement(call(web, "/api/history").body()).jsonObject
                    .getValue("entries").jsonArray.isEmpty(), "tightening retention prunes expired history")

                val forever = call(web, "/api/settings/retention", "POST", "{\"days\":null}")
                assertEquals(200, forever.statusCode())
                assertTrue(Json.parseToJsonElement(forever.body()).jsonObject
                    .getValue("historyRetentionDays") is JsonNull)
                assertEquals(null, settings.historyRetentionDays)
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    @Test
    fun `owner can delete history clear history and revoke a trusted device by opaque id`() {
        val dir = createTempDirectory("qlipbod-browser-owner").toFile()
        val fingerprint = Fingerprint.ofDigest(Sha256.digest("cert-tablet".encodeToByteArray()))
        val trust = TrustStore().apply { add(TrustedPeer(fingerprint, "Work tablet", 222L, DeviceId("tablet-device-id"))) }
        val clipboard = FakeClipboard("boot")
        val daemon = newTestDaemon("desktop", clipboard, trust)
        try {
            clipboard.value = "first text"
            assertTrue(daemon.poll())
            clipboard.value = "second text"
            assertTrue(daemon.poll())
            BrowserCompanion(daemon, dir, 0).use { web ->
                web.start()
                val entries = Json.parseToJsonElement(call(web, "/api/history").body()).jsonObject
                    .getValue("entries").jsonArray.map { it.jsonObject }
                assertEquals("second text", entries.first().getValue("text").jsonPrimitive.content)
                val id = entries.first().getValue("id").jsonPrimitive.content
                val deleted = call(web, "/api/history/delete", "POST", "{\"id\":\"$id\"}")
                assertEquals(200, deleted.statusCode())
                assertTrue(Json.parseToJsonElement(deleted.body()).jsonObject
                    .getValue("deleted").jsonPrimitive.content.toBoolean())
                assertEquals(listOf("first text"), daemon.recentHistory().map { it.payload })
                assertEquals(404, call(web, "/api/history/delete", "POST", "{\"id\":\"$id\"}").statusCode())
                assertEquals(400, call(web, "/api/history/delete", "POST", "{}").statusCode())

                val cleared = call(web, "/api/history/clear", "POST", "{}")
                assertEquals(200, cleared.statusCode())
                assertEquals(1, Json.parseToJsonElement(cleared.body()).jsonObject
                    .getValue("cleared").jsonPrimitive.content.toInt())
                assertTrue(daemon.recentHistory().isEmpty())

                val deviceId = Json.parseToJsonElement(call(web, "/api/devices").body()).jsonObject
                    .getValue("devices").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
                val revoked = call(web, "/api/devices/revoke", "POST", "{\"id\":\"$deviceId\"}")
                assertEquals(200, revoked.statusCode())
                assertTrue(Json.parseToJsonElement(revoked.body()).jsonObject
                    .getValue("revoked").jsonPrimitive.content.toBoolean())
                assertTrue(daemon.trustStore.all().isEmpty())
                assertEquals(404, call(web, "/api/devices/revoke", "POST", "{\"id\":\"$deviceId\"}").statusCode())
                assertTrue(Json.parseToJsonElement(call(web, "/api/devices").body()).jsonObject
                    .getValue("devices").jsonArray.isEmpty())
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }

    private fun call(
        web: BrowserCompanion,
        path: String,
        method: String = "GET",
        body: String = "",
        token: String? = web.ownerToken,
        origin: String = web.ownerOrigin,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(web.ownerOrigin + path)).timeout(Duration.ofSeconds(5))
            .header("X-Qlipbod-Request", "1").header("Origin", origin)
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (method == "POST") builder.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }
}
