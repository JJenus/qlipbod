package dev.qlipbod.app.linux.web

import dev.qlipbod.sync.crypto.Hex
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.storage.SecureFiles
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Browser authorization is separate from certificate-pinned peers; never convert cookies to peer trust (§14). */
internal class BrowserAccess(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    data class Client(val id: String, val label: String, val createdAt: Long, val expiresAt: Long)

    private val sessions = linkedMapOf<String, Client>()
    private var inviteHash: String? = null
    private var inviteExpires = 0L

    init {
        if (file.exists()) {
            check(file.length() <= 64 * 1024) { "browser access file exceeds size limit" }
            val root = Json.parseToJsonElement(file.readText()) as JsonObject
            check(root["version"]?.jsonPrimitive?.content == "1") { "unsupported browser access file" }
            val clients = root["clients"] as JsonArray
            check(clients.size <= 16) { "too many stored browsers" }
            clients.forEach { value ->
                val item = value as JsonObject
                val hash = item.getValue("hash").jsonPrimitive.content
                val client = Client(item.getValue("id").jsonPrimitive.content,
                    item.getValue("label").jsonPrimitive.content, item.getValue("createdAt").jsonPrimitive.long,
                    item.getValue("expiresAt").jsonPrimitive.long)
                check(validToken(hash) && client.id.matches(Regex("[a-f0-9]{32}")) &&
                    validLabel(client.label) && client.createdAt >= 0 &&
                    client.expiresAt > client.createdAt && client.expiresAt - client.createdAt <= SESSION_MS) {
                    "corrupt browser access entry"
                }
                if (client.expiresAt > now()) sessions[hash] = client
            }
        }
    }

    @Synchronized
    fun createInvite(): String {
        val token = secret()
        inviteHash = digest(token)
        inviteExpires = now() + INVITE_MS
        return token
    }

    @Synchronized
    fun pair(invite: String, label: String): String {
        require(validLabel(label.trim())) { "use a browser name of 1–64 characters without control characters" }
        val expected = inviteHash
        check(validToken(invite) && expected != null && now() < inviteExpires &&
            MessageDigest.isEqual(digest(invite).toByteArray(), expected.toByteArray())) { "invite is invalid, used, or expired" }
        sessions.entries.removeIf { it.value.expiresAt <= now() }
        check(sessions.size < 16) { "browser limit reached; revoke an existing browser first" }
        val token = secret()
        val issued = now()
        val hash = digest(token)
        sessions[hash] = Client(secret(16), label.trim(), issued, issued + SESSION_MS)
        try { save() } catch (error: Exception) { sessions.remove(hash); throw error }
        inviteHash = null
        return token
    }

    @Synchronized
    fun authenticate(token: String?): Client? {
        if (token == null || !validToken(token)) return null
        return sessions[digest(token)]?.takeIf { it.expiresAt > now() }
    }

    @Synchronized
    fun clients(): List<Client> = sessions.values.filter { it.expiresAt > now() }

    @Synchronized
    fun revoke(id: String) {
        val old = sessions.toMap()
        sessions.entries.removeIf { it.value.id == id }
        try { save() } catch (error: Exception) { sessions.clear(); sessions.putAll(old); throw error }
    }

    @Synchronized
    fun logout(token: String?) {
        authenticate(token)?.let { revoke(it.id) }
    }

    private fun save() {
        val data = buildJsonObject {
            put("version", 1)
            put("clients", buildJsonArray {
                sessions.forEach { (hash, client) -> add(buildJsonObject {
                    put("hash", hash); put("id", client.id); put("label", client.label)
                    put("createdAt", client.createdAt); put("expiresAt", client.expiresAt)
                }) }
            })
        }
        SecureFiles.write(file, data.toString())
    }

    companion object {
        const val INVITE_MS = 5 * 60 * 1_000L
        const val SESSION_MS = 7 * 24 * 60 * 60 * 1_000L
        private val random = SecureRandom()
        fun secret(bytes: Int = 32): String = Hex.encode(ByteArray(bytes).also(random::nextBytes))
        private fun validToken(value: String) = value.length == 64 && value.all { it in "0123456789abcdef" }
        private fun validLabel(value: String) = value.isNotBlank() && value.length <= 64 && value.none { it.isISOControl() }
        private fun digest(value: String) = Sha256.digestHex(value.toByteArray(Charsets.UTF_8))
    }
}
