package dev.qlipbod.app.android

import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhoneJoinServerTest {
    private fun open(server: PhoneJoinServer, path: String, method: String = "GET") =
        (URI("http://127.0.0.1:${server.port}$path").toURL().openConnection() as HttpURLConnection).apply { requestMethod = method }

    @Test
    fun `it serves the page for the join path with strict headers, ignoring query and fragment`() {
        PhoneJoinServer(0, "<html>hello</html>".toByteArray()).use { server ->
            val response = open(server, "/join?x=1")
            assertEquals(200, response.responseCode)
            assertEquals("<html>hello</html>", response.inputStream.readBytes().decodeToString())
            assertTrue(response.getHeaderField("Content-Security-Policy").contains("default-src 'none'"))
            assertEquals("no-store", response.getHeaderField("Cache-Control"))
            assertEquals(200, open(server, "/").responseCode)
        }
    }

    @Test
    fun `nothing else is served and only GET is accepted`() {
        PhoneJoinServer(0, ByteArray(1)).use { server ->
            assertEquals(404, open(server, "/secret").responseCode)
            assertEquals(404, open(server, "/../etc/passwd").responseCode)
            assertEquals(405, open(server, "/join", "POST").responseCode)
        }
    }

    @Test
    fun `garbage and silent connections do not take the server down`() {
        PhoneJoinServer(0, "ok".toByteArray()).use { server ->
            Socket("127.0.0.1", server.port).use { it.getOutputStream().write(ByteArray(2000) { 7 }); it.getOutputStream().flush() }
            Socket("127.0.0.1", server.port).close()
            assertEquals(200, open(server, "/join").responseCode)
        }
    }
}
