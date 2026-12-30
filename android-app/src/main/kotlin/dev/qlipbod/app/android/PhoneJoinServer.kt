package dev.qlipbod.app.android

import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Serves one static page while the phone is waiting for a computer to join (docs/join-install.md): how to install Qlipbod on the
 * computer and the exact command to run. The invite is in the URL fragment, which browsers never send, so this server only ever
 * sees a plain request for the page. Plain sockets (Android has no built-in HTTP server) with strict limits: GET only, a few
 * kilobytes of request, a short read timeout, a thread per connection, nothing else served.
 */
class PhoneJoinServer(port: Int, private val page: ByteArray) : AutoCloseable {
    private val server = ServerSocket(port)

    val port: Int get() = server.localPort

    init {
        Thread({ acceptLoop() }, "qlipbod-phone-join").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: Exception) { return }
            Thread({ serve(socket) }, "qlipbod-phone-join-conn").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket) {
        socket.use {
            runCatching {
                it.soTimeout = READ_TIMEOUT_MS
                val line = readRequestLine(it) ?: return
                val parts = line.split(' ')
                val path = parts.getOrNull(1)?.substringBefore('?')?.substringBefore('#')
                val out = it.getOutputStream()
                when {
                    parts.size < 3 || parts[0] != "GET" -> respond(out, 405, "text/plain", "method not allowed".toByteArray())
                    path == "/join" || path == "/" -> respond(out, 200, "text/html; charset=utf-8", page)
                    else -> respond(out, 404, "text/plain", "not found".toByteArray())
                }
            }
        }
    }

    private fun readRequestLine(socket: Socket): String? {
        val input = socket.getInputStream()
        val head = ByteArrayOutputStream()
        while (head.size() < MAX_HEAD_BYTES) {
            val b = input.read()
            if (b < 0) break
            head.write(b)
            if (head.size() >= 4 && head.toString(Charsets.ISO_8859_1).endsWith("\r\n\r\n")) break
        }
        return head.toString(Charsets.ISO_8859_1).lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun respond(out: java.io.OutputStream, status: Int, type: String, body: ByteArray) {
        val reason = when (status) { 200 -> "OK"; 404 -> "Not Found"; else -> "Method Not Allowed" }
        val head = "HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    override fun close() {
        runCatching { server.close() }
    }

    companion object {
        const val DEFAULT_PORT = 4346
        private const val READ_TIMEOUT_MS = 5_000
        private const val MAX_HEAD_BYTES = 8 * 1024
    }
}
