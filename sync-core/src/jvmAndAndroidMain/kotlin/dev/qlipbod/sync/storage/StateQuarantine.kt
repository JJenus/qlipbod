package dev.qlipbod.sync.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/**
 * A state file that could not be parsed, plus the copy kept beside it. Nothing in the
 * clipboard payload is echoed: [reason] carries only the failure class, because a
 * serialization message can quote the bytes being decoded (plan §9 diagnostics).
 */
data class QuarantinedState(val file: File, val backup: File, val reason: String)

/**
 * Corrupt JSON still loads as an empty store so a bad write never boot-loops the daemon
 * (plan §13). That courtesy used to cost the evidence: the next save replaced the
 * unreadable file, so a truncated `trust.json` silently became "no devices are paired",
 * with nothing left to restore. Moving the file aside first keeps the only copy, makes a
 * later save write into a clean path, and gives the CLI something to report.
 *
 * Quarantine is best-effort: if the move fails, the store still loads empty.
 */
object StateQuarantine {
    const val MARKER = ".corrupt-"

    fun quarantine(file: File, error: Throwable, now: Long = System.currentTimeMillis()): QuarantinedState? {
        if (!file.isFile) return null
        val parent = file.absoluteFile.parentFile ?: return null
        var backup = File(parent, file.name + MARKER + now)
        var attempt = 1
        while (backup.exists()) backup = File(parent, file.name + MARKER + now + "-" + attempt++)
        return runCatching {
            Files.move(file.toPath(), backup.toPath(), ATOMIC_MOVE)
            QuarantinedState(file, backup, "JSON decode failed: ${error.javaClass.simpleName}")
        }.getOrNull()
    }

    /** Quarantined copies of [file] still on disk, oldest first. */
    fun find(file: File): List<File> =
        (file.absoluteFile.parentFile?.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.startsWith(file.name + MARKER) }
            .sortedBy { it.name }
}
