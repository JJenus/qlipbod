package dev.qlipbod.app.linux.web

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * The page a phone lands on when it scans the pairing QR with an ordinary camera app (docs/join-install.md). It opens the
 * Qlipbod app if installed and otherwise walks through installing it, offering the APK from this computer so it works without
 * internet, or a release download as the fallback. It exists only while a pairing window is open.
 *
 * Plain HTTP on the LAN is deliberate (a self-signed certificate would only add a browser warning). The invite lives in the URL
 * fragment, which a browser never sends, so this server never sees the pairing secret; it serves fixed files and the APK only.
 */
internal class JoinServer(
    port: Int,
    private val apk: () -> File?,
    private val apkFallbackUrl: String = DEFAULT_APK_URL,
) : AutoCloseable {
    private class Resource(val file: String, val type: String)

    private val resources = mapOf(
        "/join" to Resource("join.html", "text/html; charset=utf-8"),
        "/join.js" to Resource("join.js", "text/javascript; charset=utf-8"),
        "/tokens.css" to Resource("tokens.css", "text/css; charset=utf-8"),
    )
    private val pool = Executors.newFixedThreadPool(2) { task -> Thread(task, "qlipbod-join").apply { isDaemon = true } }
    private val server: HttpServer = HttpServer.create(InetSocketAddress(port), 0)

    val port: Int get() = server.address.port

    init {
        server.createContext("/") { exchange -> exchange.use { handle(it) } }
        server.executor = pool
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        val method = exchange.requestMethod
        if (method != "GET" && method != "HEAD") return send(exchange, 405, "text/plain", "method not allowed".toByteArray())
        when (val path = exchange.requestURI.path) {
            "/info.json" -> send(exchange, 200, "application/json", """{"apkBytes":${apk()?.length() ?: 0}}""".toByteArray())
            "/app.apk" -> serveApk(exchange)
            else -> {
                val resource = resources[path]
                val bytes = resource?.let { JoinServer::class.java.getResourceAsStream("/web/${it.file}")?.use { s -> s.readBytes() } }
                if (resource == null || bytes == null) send(exchange, 404, "text/plain", "not found".toByteArray())
                else send(exchange, 200, resource.type, bytes)
            }
        }
    }

    private fun serveApk(exchange: HttpExchange) {
        val file = apk()
        if (file == null || !file.isFile) {
            exchange.responseHeaders.add("Location", apkFallbackUrl)
            return send(exchange, 302, "text/plain", ByteArray(0))
        }
        headers(exchange, "application/vnd.android.package-archive")
        exchange.responseHeaders.add("Content-Disposition", "attachment; filename=\"qlipbod.apk\"")
        if (exchange.requestMethod == "HEAD") return exchange.sendResponseHeaders(200, -1)
        exchange.sendResponseHeaders(200, file.length())
        file.inputStream().use { it.copyTo(exchange.responseBody) }
    }

    private fun send(exchange: HttpExchange, status: Int, type: String, body: ByteArray) {
        headers(exchange, type)
        if (exchange.requestMethod == "HEAD" || body.isEmpty()) {
            exchange.sendResponseHeaders(status, -1)
        } else {
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.write(body)
        }
    }

    private fun headers(exchange: HttpExchange, type: String) {
        exchange.responseHeaders.apply {
            set("Content-Type", type)
            set("Cache-Control", "no-store")
            set("Referrer-Policy", "no-referrer")
            set("X-Content-Type-Options", "nosniff")
            set(
                "Content-Security-Policy",
                "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'",
            )
        }
    }

    override fun close() {
        runCatching { server.stop(0) }
        pool.shutdownNow()
    }

    companion object {
        const val DEFAULT_APK_URL = "https://github.com/JJenus/qlipbod/releases/latest/download/qlipbod.apk"
    }
}
