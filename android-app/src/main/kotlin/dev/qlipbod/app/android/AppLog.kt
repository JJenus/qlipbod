package dev.qlipbod.app.android

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Rolling, payload-free diagnostics (docs/seamless-sync-plan.md, "Diagnostics"). Every line is mirrored to
 * logcat under the tag `Qlipbod` and appended to `files/qlipbod/logs/qlipbod.log`, so a failed test can be
 * explained from `scripts/adb/qlipbod-adb.sh collect` without a debugger.
 *
 * Hard rules: never log clipboard text, never log a pairing link or secret, and cut fingerprints with [fp].
 * Events use stable `area:name` identifiers (`pair:ok`, `nsd:found`, `conn:dial`) so they can be grepped.
 */
object AppLog {
    private const val TAG = "Qlipbod"
    private const val MAX_BYTES = 512 * 1024L
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "qlipbod-log").apply { isDaemon = true } }
    @Volatile private var file: File? = null

    fun init(directory: File) {
        runCatching {
            directory.mkdirs()
            file = File(directory, "qlipbod.log")
        }
    }

    /** Shorten a fingerprint for display and logs; the full value is a trust anchor, not a secret, but is noisy. */
    fun fp(hex: String): String = hex.take(12)

    /** Newest [limit] lines of the rolling log, for the engineering screen only. */
    fun recentLines(limit: Int = 100): List<String> {
        val target = file ?: return emptyList()
        return runCatching {
            if (!target.isFile) emptyList() else target.readLines().takeLast(limit.coerceAtLeast(0))
        }.getOrDefault(emptyList())
    }

    fun i(event: String, detail: String = "") = write(Log.INFO, "I", event, detail)

    fun w(event: String, detail: String = "") = write(Log.WARN, "W", event, detail)

    fun e(event: String, detail: String = "") = write(Log.ERROR, "E", event, detail)

    private fun write(priority: Int, level: String, event: String, detail: String) {
        val line = if (detail.isEmpty()) event else "$event $detail"
        Log.println(priority, TAG, line)
        val target = file ?: return
        val stamp = timestamp(System.currentTimeMillis())
        executor.execute {
            runCatching {
                if (target.length() > MAX_BYTES) {
                    val old = File(target.parentFile, target.name + ".1")
                    old.delete()
                    target.renameTo(old)
                }
                target.appendText("$stamp $level $line\n")
            }
        }
    }

    private fun timestamp(epochMillis: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(epochMillis))
    }
}
