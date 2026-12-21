package dev.qlipbod.sync.settings

import dev.qlipbod.sync.storage.SecureFiles
import java.io.File

/**
 * User-controlled sync switches, stored as `key=value` lines in an owner-only file next to the other state. The daemon and
 * the CLI/app only share the file, so a change takes effect on a running daemon within [CACHE_MILLIS] without a restart.
 *
 * [syncSensitive] is off by default: clips the platform marks as secret (password managers, one-time codes) stay on the
 * device (plan §10.4). Turning it on is an explicit decision to let those clips travel to every paired device.
 */
class SyncSettings(
    private val file: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var cachedSensitive = false
    @Volatile private var loadedAt = Long.MIN_VALUE

    /** Whether clips marked sensitive by the platform may be synced. Default false; also false when the file is unreadable. */
    val syncSensitive: Boolean
        get() {
            val now = nowMillis()
            if (loadedAt == Long.MIN_VALUE || now - loadedAt >= CACHE_MILLIS || now < loadedAt) {
                cachedSensitive = read()[KEY_SYNC_SENSITIVE] == "true"
                loadedAt = now
            }
            return cachedSensitive
        }

    @Synchronized
    fun setSyncSensitive(enabled: Boolean) {
        val values = read().toMutableMap()
        values[KEY_SYNC_SENSITIVE] = enabled.toString()
        file.parentFile?.mkdirs()
        SecureFiles.write(file, values.entries.joinToString("") { "${it.key}=${it.value}\n" })
        cachedSensitive = enabled
        loadedAt = nowMillis()
    }

    private fun read(): Map<String, String> = runCatching {
        if (!file.isFile) return@runCatching emptyMap<String, String>()
        file.readLines().mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq > 0) line.substring(0, eq).trim() to line.substring(eq + 1).trim() else null
        }.toMap()
    }.getOrDefault(emptyMap())

    companion object {
        const val FILE_NAME = "settings.properties"
        const val CACHE_MILLIS = 1_000L
        private const val KEY_SYNC_SENSITIVE = "syncSensitive"
    }
}
