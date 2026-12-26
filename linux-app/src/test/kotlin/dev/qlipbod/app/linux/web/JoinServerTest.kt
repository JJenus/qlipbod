package dev.qlipbod.app.linux.web

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JoinServerTest {
    private fun get(server: JoinServer, path: String, method: String = "GET"): HttpURLConnection =
        (URI("http://127.0.0.1:${server.port}$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
        }

    @Test
    fun `the join page, its script and the tokens are served with a strict content security policy`() {
        JoinServer(0, { null }).use { server ->
            val page = get(server, "/join")
            assertEquals(200, page.responseCode)
            assertTrue(page.inputStream.readBytes().decodeToString().contains("Open Qlipbod"))
            assertTrue(page.getHeaderField("Content-Security-Policy").contains("script-src 'self'"))
            assertEquals("no-store", page.getHeaderField("Cache-Control"))
            assertEquals("no-referrer", page.getHeaderField("Referrer-Policy"))
            assertTrue(get(server, "/join.js").inputStream.readBytes().decodeToString().contains("buildIntentUrl"))
            assertEquals(200, get(server, "/tokens.css").responseCode)
        }
    }

    @Test
    fun `the computer's own APK is served byte for byte as a download`() {
        val apk = File(createTempDirectory("qlipbod-join").toFile(), "qlipbod.apk").apply { writeBytes(ByteArray(5000) { (it % 251).toByte() }) }
        JoinServer(0, { apk }).use { server ->
            val response = get(server, "/app.apk")
            assertEquals(200, response.responseCode)
            assertEquals("application/vnd.android.package-archive", response.contentType)
            assertContentEquals(apk.readBytes(), response.inputStream.readBytes())
            assertTrue(get(server, "/info.json").inputStream.readBytes().decodeToString().contains("\"apkBytes\":5000"))
        }
    }

    @Test
    fun `without a local APK the download goes to the release page`() {
        JoinServer(0, { null }, apkFallbackUrl = "https://example.test/qlipbod.apk").use { server ->
            val response = get(server, "/app.apk")
            assertEquals(302, response.responseCode)
            assertEquals("https://example.test/qlipbod.apk", response.getHeaderField("Location"))
            assertTrue(get(server, "/info.json").inputStream.readBytes().decodeToString().contains("\"apkBytes\":0"))
        }
    }

    @Test
    fun `only fixed files are served and only by GET or HEAD`() {
        JoinServer(0, { null }).use { server ->
            assertEquals(404, get(server, "/../etc/passwd").responseCode)
            assertEquals(404, get(server, "/state").responseCode)
            assertEquals(405, get(server, "/join", "POST").responseCode)
            assertEquals(200, get(server, "/join", "HEAD").responseCode)
        }
    }
}
