package dev.qlipbod.sync.storage

import dev.qlipbod.sync.engine.WinnerStorage
import java.io.File
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** A corrupt winner must not silently permit stale clipboard writes after reboot (plan §7). */
class JsonWinnerStorage(private val file: File) : WinnerStorage {
    override fun load(): String? {
        if (!file.exists()) return null
        check(file.length() <= 4096) { "winner metadata exceeds size limit" }
        return Json.decodeFromString(String.serializer(), file.readText()).also(::validate)
    }

    override fun save(orderKey: String) {
        validate(orderKey)
        SecureFiles.write(file, Json.encodeToString(String.serializer(), orderKey))
    }

    private fun validate(key: String) {
        check(key.length in 22..1024 && key[20] == '|' &&
            key.take(20).all { it in '0'..'9' } &&
            key.take(20).toLongOrNull()?.let { it in 1 until Long.MAX_VALUE } == true) {
            "corrupt winner ordering metadata"
        }
    }
}
