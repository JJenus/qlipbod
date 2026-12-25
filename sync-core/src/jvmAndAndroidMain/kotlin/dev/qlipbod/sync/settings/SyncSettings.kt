package dev.qlipbod.sync.settings

import dev.qlipbod.sync.storage.SecureFiles
import java.io.File

/**
 * User-controlled sync switches, stored as `key=value` lines in an owner-only file next to the other state. The daemon and
 * the CLI/app only share the file, so a change takes effect on a running daemon within [CACHE_MILLIS] without a restart.
 *
 * [syncSensitive] is off by default: clips the platform marks as secret (password managers, one-time codes) stay on the
 * device (plan §10.4). Turning it on is an explicit decision to let those clips travel to every paired device.
 *
 * [engineeringMode] is off by default and exposes technical identifiers/diagnostics only inside the app's engineering
 * screen (ui-architecture §8).
 *
 * [historyRetentionDays] is how long timestamped clipboard history stays on this device; `null` means forever and the
 * default is [DEFAULT_HISTORY_RETENTION_DAYS]. Entries without a timestamp are never pruned.
 */
class SyncSettings(
    private val file: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var cachedSensitive = false
    @Volatile private var loadedAt = Long.MIN_VALUE
    @Volatile private var cachedEngineeringMode = false
    @Volatile private var loadedEngineeringAt = Long.MIN_VALUE
    @Volatile private var cachedHistoryRetentionDays: Int? = DEFAULT_HISTORY_RETENTION_DAYS
    @Volatile private var loadedHistoryRetentionAt = Long.MIN_VALUE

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

    /** Whether technical details and diagnostics are shown. Default false; also false when the file is unreadable. */
    val engineeringMode: Boolean
        get() {
            val now = nowMillis()
            if (loadedEngineeringAt == Long.MIN_VALUE || now - loadedEngineeringAt >= CACHE_MILLIS || now < loadedEngineeringAt) {
                cachedEngineeringMode = read()[KEY_ENGINEERING_MODE] == "true"
                loadedEngineeringAt = now
            }
            return cachedEngineeringMode
        }

    /** Days timestamped history stays on this device; null means forever. Default [DEFAULT_HISTORY_RETENTION_DAYS]. */
    val historyRetentionDays: Int?
        get() {
            val now = nowMillis()
            if (loadedHistoryRetentionAt == Long.MIN_VALUE || now - loadedHistoryRetentionAt >= CACHE_MILLIS || now < loadedHistoryRetentionAt) {
                cachedHistoryRetentionDays = parseRetentionDays(read()[KEY_HISTORY_RETENTION_DAYS])
                loadedHistoryRetentionAt = now
            }
            return cachedHistoryRetentionDays
        }

    @Synchronized
    fun setSyncSensitive(enabled: Boolean) {
        write(KEY_SYNC_SENSITIVE, enabled)
        cachedSensitive = enabled
        loadedAt = nowMillis()
    }

    @Synchronized
    fun setEngineeringMode(enabled: Boolean) {
        write(KEY_ENGINEERING_MODE, enabled)
        cachedEngineeringMode = enabled
        loadedEngineeringAt = nowMillis()
    }

    @Synchronized
    fun setHistoryRetentionDays(days: Int?) {
        require(days == null || days > 0) { "history retention days must be positive or null (forever)" }
        write(KEY_HISTORY_RETENTION_DAYS, days?.toString() ?: RETENTION_FOREVER)
        cachedHistoryRetentionDays = days
        loadedHistoryRetentionAt = nowMillis()
    }

    private fun write(key: String, value: Boolean) {
        write(key, value.toString())
    }

    private fun write(key: String, value: String) {
        val values = read().toMutableMap()
        values[key] = value
        file.parentFile?.mkdirs()
        SecureFiles.write(file, values.entries.joinToString("") { "${it.key}=${it.value}\n" })
    }

    private fun parseRetentionDays(raw: String?): Int? = when {
        raw == null -> DEFAULT_HISTORY_RETENTION_DAYS
        raw.equals(RETENTION_FOREVER, ignoreCase = true) -> null
        else -> raw.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_HISTORY_RETENTION_DAYS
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
        const val DEFAULT_HISTORY_RETENTION_DAYS = 30
        private const val KEY_SYNC_SENSITIVE = "syncSensitive"
        private const val KEY_ENGINEERING_MODE = "engineeringMode"
        private const val KEY_HISTORY_RETENTION_DAYS = "historyRetentionDays"
        private const val RETENTION_FOREVER = "forever"
    }
}
