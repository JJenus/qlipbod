package dev.qlipbod.app.linux.web

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import dev.qlipbod.sync.crypto.Hex
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.daemon.SyncDaemon
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.settings.SyncSettings
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Opt-in browser gateway (§14). Local owner capabilities cannot authorize a LAN request;
 * browsers use revocable HTTPS-only cookies and single-use invites, never sync peer trust.
 */
internal class BrowserCompanion(
    private val daemon: SyncDaemon,
    private val directory: File,
    port: Int,
    bind: InetAddress = InetAddress.getByName("127.0.0.1"),
    private val tls: BrowserTls.Material? = null,
    publicHost: String? = null,
    private val settings: SyncSettings = SyncSettings(File(directory, SyncSettings.FILE_NAME)),
) : AutoCloseable {
    private class Problem(val status: Int, override val message: String) : RuntimeException(message)
    private val access = BrowserAccess(File(directory, "browser-clients.json"))
    internal val ownerToken = BrowserAccess.secret()
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val requests = linkedMapOf<String, Pair<Long, Int>>()
    private val workers = ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16),
        { task -> Thread(task, "qlipbod-browser").apply { isDaemon = true } })
    private val primary: HttpServer
    private val owner: HttpServer
    val ownerOrigin: String
    val remoteOrigin: String?
    val ownerUrl: String get() = "$ownerOrigin/#owner=$ownerToken"

    init {
        require(bind.isLoopbackAddress || tls != null) { "LAN browser access requires HTTPS; run browser-init first" }
        require(tls != null || bind.hostAddress == "127.0.0.1") { "HTTP controls bind to 127.0.0.1; use HTTPS for other addresses" }
        // JDK HttpServer enforces total request/response deadlines, including slow body reads.
        System.setProperty("sun.net.httpserver.maxReqTime", System.getProperty("sun.net.httpserver.maxReqTime", "10"))
        System.setProperty("sun.net.httpserver.maxRspTime", System.getProperty("sun.net.httpserver.maxRspTime", "10"))
        System.setProperty("sun.net.httpserver.idleInterval", System.getProperty("sun.net.httpserver.idleInterval", "15"))
        val hostname = if (tls != null) BrowserTls.host(publicHost ?: tls.hosts.firstOrNull {
            it !in setOf("localhost", "127.0.0.1", "::1", "0:0:0:0:0:0:0:1")
        } ?: "localhost") else null
        require(tls == null || hostname in tls.hosts) { "browser certificate does not cover --web-host" }
        primary = if (tls == null) HttpServer.create(InetSocketAddress(bind, port), 16)
        else HttpsServer.create(InetSocketAddress(bind, port), 16).apply {
            httpsConfigurator = HttpsConfigurator(tls.context)
        }
        try {
            owner = if (tls == null) primary else HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
            ownerOrigin = "http://127.0.0.1:${owner.address.port}"
            remoteOrigin = hostname?.let { "https://${urlHost(it)}:${primary.address.port}" }
            primary.executor = workers
            primary.createContext("/") { exchange -> handle(exchange, localOwner = tls == null) }
            if (owner !== primary) {
                owner.executor = workers
                owner.createContext("/") { exchange -> handle(exchange, localOwner = true) }
            }
        } catch (error: Exception) {
            primary.stop(0)
            workers.shutdownNow()
            throw error
        }
    }

    fun start() {
        check(!closed.get() && started.compareAndSet(false, true)) { "browser companion already started or closed" }
        primary.start()
        if (owner !== primary) owner.start()
        // AWT/ImageIO QR warmup can be slow on first use; never pay it on the invite click path.
        Thread({
            runCatching { BrowserQr.image("https://qlipbod.invalid/#warmup") }
        }, "qlipbod-qr-warmup").apply { isDaemon = true }.start()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        primary.stop(0)
        if (owner !== primary) owner.stop(0)
        workers.shutdownNow()
    }

    private fun handle(exchange: HttpExchange, localOwner: Boolean) {
        exchange.use {
            headers(exchange)
            try {
                val origin = checkHost(exchange, localOwner)
                val path = exchange.requestURI.rawPath
                if (!path.startsWith("/api/")) {
                    if (exchange.requestMethod != "GET") throw Problem(405, "method not allowed")
                    asset(exchange, path)
                    return
                }
                if (exchange.requestHeaders.getFirst("X-Qlipbod-Request") != "1") throw Problem(403, "request header required")
                if (!allowRequest(exchange.remoteAddress.address.hostAddress)) {
                    exchange.responseHeaders.set("Retry-After", "60")
                    throw Problem(429, "too many requests; wait one minute and retry")
                }
                val requestOrigin = exchange.requestHeaders.getFirst("Origin")
                if ((requestOrigin != null && requestOrigin != origin) ||
                    (exchange.requestMethod == "POST" && requestOrigin != origin) ||
                    exchange.requestHeaders.getFirst("Sec-Fetch-Site")?.let { it !in setOf("same-origin", "none") } == true) {
                    throw Problem(403, "cross-origin request refused")
                }
                if (exchange.requestMethod !in setOf("GET", "POST")) throw Problem(405, "method not allowed")
                val isOwner = localOwner && exchange.remoteAddress.address.isLoopbackAddress &&
                    validOwner(exchange.requestHeaders.getFirst("Authorization"))
                val cookie = cookie(exchange)
                if (path == "/api/pair") {
                    requirePost(exchange)
                    if (localOwner || tls == null) throw Problem(403, "browser pairing requires the LAN HTTPS address")
                    val body = body(exchange, setOf("invite", "label"))
                    val token = try { access.pair(string(body, "invite"), string(body, "label")) }
                    catch (_: Exception) { throw Problem(401, "invite is invalid, expired, used, or browser limit reached") }
                    val label = runCatching { string(body, "label") }.getOrDefault("browser")
                    System.err.println("qlipbod: browser paired label=$label at=${System.currentTimeMillis()}")
                    exchange.responseHeaders.add("Set-Cookie", "$COOKIE=$token; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age=604800")
                    json(exchange, 200, buildJsonObject { put("connected", true) })
                    return
                }
                val browser = if (!localOwner) access.authenticate(cookie) else null
                if (!isOwner && browser == null) throw Problem(401, "connect with an invite from your desktop")
                when (path) {
                    "/api/session" -> {
                        requireGet(exchange)
                        json(exchange, 200, buildJsonObject {
                            put("owner", isOwner); put("paused", daemon.isSyncPaused())
                            put("label", if (isOwner) "Desktop owner" else browser!!.label)
                            put("remoteOrigin", remoteOrigin?.let(::JsonPrimitive) ?: JsonNull)
                        })
                    }
                    "/api/overview" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        val history = daemon.recentHistory(HISTORY_LIMIT)
                        val devices = deviceEntries()
                        val connected = daemon.connectedSessions().size
                        val trusted = daemon.trustStore.all().size
                        json(exchange, 200, buildJsonObject {
                            put("paused", daemon.isSyncPaused())
                            put("trustedCount", trusted)
                            put("connectedCount", connected)
                            put("historyCount", history.size)
                            put("syncSensitive", settings.syncSensitive)
                            put("historyRetentionDays", settings.historyRetentionDays?.let(::JsonPrimitive) ?: JsonNull)
                            put("recent", buildJsonArray { history.take(3).forEach { add(historyJson(it)) } })
                            put("devices", buildJsonArray { devices.forEach(::add) })
                        })
                    }
                    "/api/devices" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        val devices = deviceEntries()
                        json(exchange, 200, buildJsonObject {
                            put("devices", buildJsonArray { devices.forEach(::add) })
                        })
                    }
                    "/api/devices/revoke" -> {
                        ownerOnly(isOwner); requirePost(exchange)
                        val id = string(body(exchange, setOf("id")), "id")
                        val peer = daemon.trustStore.all().firstOrNull {
                            opaqueToken("d_", "device:${it.fingerprint.hex}") == id
                        } ?: throw Problem(404, "trusted device not found")
                        if (!daemon.unpair(peer.fingerprint)) throw Problem(404, "trusted device not found")
                        json(exchange, 200, buildJsonObject { put("revoked", true) })
                    }
                    "/api/history" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        val history = daemon.recentHistory(HISTORY_LIMIT)
                        json(exchange, 200, buildJsonObject {
                            put("entries", buildJsonArray { history.forEach { add(historyJson(it)) } })
                            put("retentionDays", settings.historyRetentionDays?.let(::JsonPrimitive) ?: JsonNull)
                        })
                    }
                    "/api/history/delete" -> {
                        ownerOnly(isOwner); requirePost(exchange)
                        val id = string(body(exchange, setOf("id")), "id")
                        val target = daemon.recentHistory(HISTORY_LIMIT).firstOrNull { clipToken(it) == id }
                            ?: throw Problem(404, "history item not found")
                        if (!daemon.deleteHistory(target.origin, target.sequence)) throw Problem(404, "history item not found")
                        json(exchange, 200, buildJsonObject { put("deleted", true) })
                    }
                    "/api/history/clear" -> {
                        ownerOnly(isOwner); requirePost(exchange); body(exchange, emptySet())
                        json(exchange, 200, buildJsonObject { put("cleared", daemon.clearHistory()) })
                    }
                    "/api/settings" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        json(exchange, 200, settingsJson())
                    }
                    "/api/settings/sensitive" -> {
                        ownerOnly(isOwner); requirePost(exchange)
                        val enabled = boolean(body(exchange, setOf("enabled")), "enabled")
                        settings.setSyncSensitive(enabled)
                        json(exchange, 200, settingsJson())
                    }
                    "/api/settings/retention" -> {
                        ownerOnly(isOwner); requirePost(exchange)
                        val days = retentionDays(body(exchange, setOf("days")))
                        settings.setHistoryRetentionDays(days)
                        daemon.pruneHistory()
                        json(exchange, 200, settingsJson())
                    }
                    "/api/clipboard" -> {
                        if (daemon.isSyncPaused()) throw Problem(423, "desktop sync is paused")
                        if (exchange.requestMethod == "POST") {
                            val text = string(body(exchange, setOf("text")), "text")
                            try { daemon.publishManualClip(text) }
                            catch (_: IllegalArgumentException) { throw Problem(413, "encoded clipboard exceeds size limit") }
                            val who = if (isOwner) "owner" else (browser?.label ?: "browser")
                            System.err.println("qlipbod: browser clip published by=$who bytes=${text.toByteArray().size} at=${System.currentTimeMillis()}")
                        }
                        snapshot(exchange)
                    }
                    "/api/capture" -> {
                        ownerOnly(isOwner); requirePost(exchange); body(exchange, emptySet())
                        if (daemon.isSyncPaused()) throw Problem(423, "desktop sync is paused")
                        try { daemon.captureClipboard() }
                        catch (_: IllegalArgumentException) { throw Problem(413, "encoded clipboard exceeds size limit") }
                        snapshot(exchange)
                    }
                    "/api/invite" -> {
                        ownerOnly(isOwner); requirePost(exchange); body(exchange, emptySet())
                        val remote = remoteOrigin ?: throw Problem(409, "configure LAN HTTPS with browser-init before inviting a phone")
                        val link = "$remote/#invite=${access.createInvite()}"
                        // QR generation uses AWT/ImageIO; first use can be slow (font/toolkit warmup).
                        // Never block the invite response on it — the link is the critical part.
                        val qr = runCatching {
                            val task = java.util.concurrent.FutureTask { BrowserQr.image(link) }
                            val t = Thread(task, "qlipbod-qr").apply { isDaemon = true }
                            t.start()
                            task.get(3, TimeUnit.SECONDS)
                        }.getOrNull()
                        json(exchange, 200, buildJsonObject {
                            put("url", link)
                            if (qr != null) put("qr", qr)
                            put("expiresInSeconds", 300)
                        })
                    }
                    "/api/clients" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        json(exchange, 200, buildJsonObject { put("clients", buildJsonArray {
                            access.clients().forEach { client -> add(buildJsonObject {
                                put("id", client.id); put("label", client.label); put("expiresAt", client.expiresAt)
                            }) }
                        }) })
                    }
                    "/api/revoke" -> {
                        ownerOnly(isOwner); requirePost(exchange)
                        access.revoke(string(body(exchange, setOf("id")), "id"))
                        json(exchange, 200, buildJsonObject { put("revoked", true) })
                    }
                    "/api/ca" -> {
                        ownerOnly(isOwner); requireGet(exchange)
                        val material = tls ?: throw Problem(409, "browser HTTPS has not been configured")
                        exchange.responseHeaders.set("Content-Disposition", "attachment; filename=qlipbod-browser-ca.crt")
                        bytes(exchange, 200, "application/pkix-cert", material.authority.encoded)
                    }
                    "/api/logout" -> {
                        requirePost(exchange); body(exchange, emptySet())
                        if (!isOwner) access.logout(cookie)
                        exchange.responseHeaders.add("Set-Cookie", "$COOKIE=; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age=0")
                        json(exchange, 200, buildJsonObject { put("disconnected", true) })
                    }
                    else -> throw Problem(404, "not found")
                }
            } catch (error: Problem) {
                runCatching { json(exchange, error.status, buildJsonObject { put("error", error.message) }) }
            } catch (_: Throwable) {
                // Never put clipboard text, credentials, parser input, or stack traces in a response/log.
                // Catch Throwable so an AWT/QR or runtime Error cannot kill a browser worker thread.
                runCatching { json(exchange, 503, buildJsonObject { put("error", "desktop operation failed; check the desktop and retry") }) }
            }
        }
    }

    private fun checkHost(exchange: HttpExchange, localOwner: Boolean): String {
        val actual = exchange.requestHeaders.getFirst("Host")?.lowercase() ?: throw Problem(403, "host required")
        val allowed = if (localOwner) setOf("127.0.0.1:${owner.address.port}", "localhost:${owner.address.port}")
        else tls!!.hosts.map { "${urlHost(it)}:${primary.address.port}" }.toSet()
        if (actual !in allowed) throw Problem(403, "unexpected host")
        return "${if (localOwner) "http" else "https"}://$actual"
    }

    private fun validOwner(authorization: String?): Boolean = authorization != null && authorization.length <= 80 &&
        MessageDigest.isEqual(authorization.toByteArray(), "Bearer $ownerToken".toByteArray())

    private fun cookie(exchange: HttpExchange): String? {
        val raw = exchange.requestHeaders.getFirst("Cookie") ?: return null
        if (raw.length > 8192) return null
        val values = raw.split(';').map { it.trim() }.filter { it.startsWith("$COOKIE=") }
        return values.singleOrNull()?.substringAfter('=')
    }

    private fun snapshot(exchange: HttpExchange) {
        val clip = daemon.sharedClip()
        json(exchange, 200, buildJsonObject {
            put("revision", clip?.revision ?: 0)
            put("text", clip?.text?.let(::JsonPrimitive) ?: JsonNull)
        })
    }

    private fun body(exchange: HttpExchange, fields: Set<String>): JsonObject {
        if (exchange.requestHeaders.getFirst("Content-Type")?.substringBefore(';')?.trim() != "application/json") {
            throw Problem(415, "JSON content type required")
        }
        val data = exchange.requestBody.readNBytes(MAX_BODY + 1)
        if (data.size > MAX_BODY) {
            // Read only a bounded prefix before refusing. Closing immediately on headers
            // can reset an in-flight upload before its browser receives the 413 response.
            exchange.responseHeaders.set("Connection", "close")
            throw Problem(413, "request exceeds clipboard size limit")
        }
        val body = try { Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as JsonObject }
        catch (_: Exception) { throw Problem(400, "invalid JSON object") }
        if (body.keys != fields) throw Problem(400, "unexpected or missing fields")
        return body
    }

    private fun string(body: JsonObject, key: String): String {
        val value = body[key] as? JsonPrimitive ?: throw Problem(400, "text field required")
        if (!value.isString) throw Problem(400, "text field required")
        return value.content
    }

    private fun asset(exchange: HttpExchange, path: String) {
        val name = when (path) {
            "/", "/index.html" -> "index.html"
            "/app.js" -> "app.js"
            "/style.css" -> "style.css"
            "/tokens.css" -> "tokens.css"
            "/manifest.webmanifest" -> "manifest.webmanifest"
            "/icon.svg", "/favicon.ico" -> "icon.svg"
            else -> throw Problem(404, "not found")
        }
        val content = javaClass.getResourceAsStream("/web/$name")?.use { it.readBytes() }
            ?: throw Problem(404, "asset not found")
        val type = when (name.substringAfterLast('.')) {
            "html" -> "text/html; charset=utf-8"
            "js" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "webmanifest" -> "application/manifest+json"
            else -> "image/svg+xml"
        }
        bytes(exchange, 200, type, content)
    }

    private fun headers(exchange: HttpExchange) = exchange.responseHeaders.apply {
        set("Cache-Control", "no-store")
        set("Referrer-Policy", "no-referrer")
        set("X-Content-Type-Options", "nosniff")
        set("X-Frame-Options", "DENY")
        set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; object-src 'none'; form-action 'self'")
        set("Permissions-Policy", "clipboard-read=(self), clipboard-write=(self), camera=(), microphone=(), geolocation=()")
        set("Cross-Origin-Opener-Policy", "same-origin")
        set("Cross-Origin-Resource-Policy", "same-origin")
    }

    private fun ownerOnly(owner: Boolean) { if (!owner) throw Problem(403, "desktop owner permission required") }

    private fun settingsJson(): JsonObject = buildJsonObject {
        put("syncSensitive", settings.syncSensitive)
        put("historyRetentionDays", settings.historyRetentionDays?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun deviceEntries(): List<JsonObject> {
        val sessions = daemon.connectedSessions().associateBy { it.fingerprint }
        return daemon.trustStore.all().map { peer ->
            val live = sessions[peer.fingerprint.hex]
            buildJsonObject {
                put("id", opaqueToken("d_", "device:${peer.fingerprint.hex}"))
                put("label", peer.label.ifBlank { "Paired device" })
                put("online", daemon.isConnected(peer.fingerprint))
                put("lastActivityEpochMillis", live?.lastActivityEpochMillis?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
    }

    private fun historyJson(event: SyncEvent): JsonObject {
        val fromThisDevice = event.origin == daemon.identity.deviceId
        val kind = when {
            event.sensitive -> "protected"
            isLikelyCode(event.payload) -> "code"
            else -> "text"
        }
        val source = if (fromThisDevice) "This device" else {
            daemon.trustStore.all().firstOrNull { it.deviceId == event.origin }
                ?.label?.takeIf { it.isNotBlank() } ?: "Paired device"
        }
        return buildJsonObject {
            put("id", clipToken(event))
            put("kind", kind)
            put("text", if (event.sensitive) JsonNull else JsonPrimitive(event.payload))
            put("fromThisDevice", fromThisDevice)
            put("sourceLabel", source)
            put("sentAtMillis", event.sentAtMillis?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    private fun clipToken(event: SyncEvent) =
        opaqueToken("c_", "clip:${event.origin.value}:${event.sequence}")

    private fun opaqueToken(prefix: String, value: String): String =
        prefix + Sha256.digestHex(value.toByteArray(Charsets.UTF_8)).take(24)

    private fun isLikelyCode(text: String): Boolean =
        text.isNotBlank() && CODE_PATTERN.containsMatchIn(text)

    private fun boolean(body: JsonObject, key: String): Boolean {
        val value = body[key] as? JsonPrimitive ?: throw Problem(400, "$key must be true or false")
        if (value.isString || value.content !in setOf("true", "false")) {
            throw Problem(400, "$key must be true or false")
        }
        return value.content == "true"
    }

    private fun retentionDays(body: JsonObject): Int? {
        val value = body["days"] ?: throw Problem(400, "days must be a positive number or null")
        if (value is JsonNull) return null
        val primitive = value as? JsonPrimitive ?: throw Problem(400, "days must be a positive number or null")
        if (primitive.isString) throw Problem(400, "days must be a positive number or null")
        val days = primitive.content.toIntOrNull() ?: throw Problem(400, "days must be a positive number or null")
        if (days <= 0) throw Problem(400, "days must be a positive number or null")
        return days
    }

    @Synchronized
    private fun allowRequest(address: String): Boolean {
        val now = System.nanoTime()
        val window = TimeUnit.MINUTES.toNanos(1)
        requests.entries.removeIf { now - it.value.first >= window }
        val old = requests[address]
        if (old == null && requests.size >= 128) return false
        if (old != null && old.second >= 240) return false
        requests[address] = (old?.first ?: now) to ((old?.second ?: 0) + 1)
        return true
    }
    private fun requirePost(exchange: HttpExchange) { if (exchange.requestMethod != "POST") throw Problem(405, "POST required") }
    private fun requireGet(exchange: HttpExchange) { if (exchange.requestMethod != "GET") throw Problem(405, "GET required") }
    private fun json(exchange: HttpExchange, status: Int, value: JsonObject) =
        bytes(exchange, status, "application/json; charset=utf-8", value.toString().toByteArray(Charsets.UTF_8))
    private fun bytes(exchange: HttpExchange, status: Int, type: String, data: ByteArray) {
        exchange.responseHeaders.set("Content-Type", type)
        exchange.sendResponseHeaders(status, data.size.toLong())
        exchange.responseBody.use { it.write(data) }
    }

    companion object {
        private const val MAX_BODY = 1_000_000
        private const val HISTORY_LIMIT = 50
        private const val COOKIE = "__Host-qlipbod"
        private fun urlHost(host: String) = if (':' in host) "[$host]" else host

        // Mirrors the Android Clipboard tab's conservative code heuristic. Ordinary prose that
        // starts with a common word stays Text; only commands, declarations, or operators count.
        private val CODE_PATTERN = Regex(
            listOf(
                """^\s*(?:\./)?(?:git|gradle|gradlew|npm|pnpm|yarn|docker|kubectl|curl|ssh|sudo|make|cargo|python3?|kotlinc?|java|node|adb|grep|rg|sed|awk|cd|ls|cat|echo)\s+\S""",
                """\$\s+\S""",
                """&&|\|\||=>|::|->|==|!=|[{}]""",
                """^\s*(?:fun\s+[A-Za-z_]\w*\s*\(|val\s+[A-Za-z_]\w*\s*(?::|=)|var\s+[A-Za-z_]\w*\s*(?::|=)|(?:class|object|interface)\s+[A-Za-z_]\w*|def\s+[A-Za-z_]\w*\s*\(|import\s+[A-Za-z_][\w.]*|package\s+[A-Za-z_][\w.]*|(?:function|fn)\s+[A-Za-z_]\w*\s*\(|pub\s+fn\b|SELECT\s+.+\s+FROM\b|INSERT\s+INTO\b|UPDATE\s+\w+\s+SET\b|DELETE\s+FROM\b)""",
                """</?[A-Za-z][A-Za-z0-9-]*(?:\s[^>]*)?>""",
            ).joinToString("|"),
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
        )
    }
}
