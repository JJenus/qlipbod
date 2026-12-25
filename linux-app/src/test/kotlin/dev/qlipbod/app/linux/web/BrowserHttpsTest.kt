package dev.qlipbod.app.linux.web

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.newTestDaemon
import dev.qlipbod.app.linux.daemon.trustFor
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyStore
import java.time.Duration
import java.util.Base64
import javax.imageio.ImageIO
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BrowserHttpsTest {
    @Test
    fun `HTTPS invite and QR create a scoped cookie session that owner can revoke`() {
        val dir = createTempDirectory("qlipbod-browser-https").toFile()
        val clipboard = FakeClipboard("boot secret")
        val daemon = newTestDaemon("desktop", clipboard, trustFor("desktop"))
        try {
            BrowserTls.initialize(dir, listOf("localhost"))
            val tls = BrowserTls.load(dir)
            val roots = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("qlipbod", tls.authority) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
            val context = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
            val client = HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(5)).build()
            BrowserCompanion(daemon, dir, 0, InetAddress.getByName("127.0.0.1"), tls, "localhost").use { web ->
                web.start()
                val remote = web.remoteOrigin!!
                fun call(origin: String, path: String, method: String = "GET", body: String = "{}",
                    token: String? = null, cookie: String? = null, requestOrigin: String = origin): HttpResponse<String> {
                    val request = HttpRequest.newBuilder(URI(origin + path)).timeout(Duration.ofSeconds(5))
                        .header("X-Qlipbod-Request", "1").header("Origin", requestOrigin)
                    if (token != null) request.header("Authorization", "Bearer $token")
                    if (cookie != null) request.header("Cookie", cookie)
                    if (method == "POST") request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
                    return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
                }
                assertEquals(401, call(remote, "/api/clipboard", token = web.ownerToken).statusCode(), "local owner token must not authorize LAN access")
                val response = call(web.ownerOrigin, "/api/invite", "POST", token = web.ownerToken)
                assertEquals(200, response.statusCode())
                val invite = Json.parseToJsonElement(response.body()).jsonObject
                val url = invite.getValue("url").jsonPrimitive.content
                val png = Base64.getDecoder().decode(invite.getValue("qr").jsonPrimitive.content.substringAfter(','))
                val image = ImageIO.read(ByteArrayInputStream(png))
                val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                val decoded = MultiFormatReader().decode(
                    BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels))),
                    mapOf(DecodeHintType.TRY_HARDER to true), // an intermittent NotFoundException was seen in CI
                ).text
                assertEquals(url, decoded, "QR must contain the real one-time invite, not an external tracking URL")
                val secret = URI(url).fragment.removePrefix("invite=")
                val body = "{\"invite\":\"$secret\",\"label\":\"Phone browser\"}"
                val pair = call(remote, "/api/pair", "POST", body)
                assertEquals(200, pair.statusCode())
                val setCookie = pair.headers().firstValue("Set-Cookie").orElseThrow()
                listOf("Secure", "HttpOnly", "SameSite=Strict", "Path=/").forEach { assertTrue(it in setCookie) }
                assertTrue(setCookie.startsWith("__Host-qlipbod="))
                val cookie = setCookie.substringBefore(';')
                assertEquals(401, call(remote, "/api/pair", "POST", body).statusCode(), "invite is single-use")
                assertEquals(200, call(remote, "/api/session", cookie = cookie).statusCode())
                assertEquals(403, call(remote, "/api/clients", cookie = cookie).statusCode())
                listOf("/api/overview", "/api/devices", "/api/history", "/api/settings").forEach {
                    assertEquals(403, call(remote, it, cookie = cookie).statusCode(), "$it is owner-only")
                }
                listOf(
                    "/api/history/delete", "/api/history/clear", "/api/devices/revoke",
                    "/api/settings/sensitive", "/api/settings/retention",
                ).forEach {
                    assertEquals(403, call(remote, it, "POST", "{}", cookie = cookie).statusCode(), "$it is owner-only")
                }
                assertEquals(401, call(remote, "/api/overview", token = web.ownerToken).statusCode(), "owner token is loopback-only")
                assertEquals(200, call(web.ownerOrigin, "/api/overview", token = web.ownerToken).statusCode())
                assertEquals(403, call(remote, "/api/capture", "POST", cookie = cookie).statusCode())
                assertEquals(403, call(remote, "/api/clipboard", cookie = cookie, requestOrigin = "https://attacker.example").statusCode())
                assertEquals(401, call(web.ownerOrigin, "/api/clipboard", cookie = cookie).statusCode(), "a browser cookie is not an owner capability")
                assertFalse(call(remote, "/api/clipboard", cookie = cookie).body().contains("boot secret"))
                val sent = call(remote, "/api/clipboard", "POST", "{\"text\":\"phone text\"}", cookie = cookie)
                assertEquals(200, sent.statusCode())
                assertEquals("phone text", clipboard.value)
                val clients = Json.parseToJsonElement(call(web.ownerOrigin, "/api/clients", token = web.ownerToken).body())
                    .jsonObject.getValue("clients").jsonArray
                val id = clients.single().jsonObject.getValue("id").jsonPrimitive.content
                assertEquals(200, call(web.ownerOrigin, "/api/revoke", "POST", "{\"id\":\"$id\"}", web.ownerToken).statusCode())
                assertEquals(401, call(remote, "/api/clipboard", cookie = cookie).statusCode())
            }
        } finally { daemon.close(); dir.deleteRecursively() }
    }
}
