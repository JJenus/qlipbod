package dev.qlipbod.sync.storage

import java.nio.file.Files
import java.nio.file.Path

/**
 * POSIX permissions are best-effort hardening for the persisted identity/trust state (§13).
 * Android's `java.nio.file` provider throws `UnsupportedOperationException` from
 * `getFileStore`, so a failed probe must degrade to "no POSIX view" rather than fail boot.
 * Atomic replacement in [SecureFiles] remains mandatory regardless of this answer.
 */
internal object PosixSupport {
    /** Overridable so tests can simulate a platform without file-store metadata. */
    internal var probe: (Path) -> Boolean = { path ->
        Files.getFileStore(path).supportsFileAttributeView("posix")
    }

    fun supports(path: Path): Boolean = runCatching { probe(path) }.getOrDefault(false)
}
