package dev.qlipbod.sync.storage

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions

/** Same-directory atomic replacement prevents torn state; owner-only files protect §4/§9 data. */
object SecureFiles {
    fun directory(dir: File) {
        Files.createDirectories(dir.toPath())
        if (Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
        }
    }

    fun write(file: File, bytes: ByteArray) {
        val parent = file.absoluteFile.parentFile
        // A storage file may be in an existing shared directory (e.g. /tmp in tests).
        // Never chmod that parent as a side effect of writing one file.
        if (!parent.exists()) directory(parent)
        val attributes = if (Files.getFileStore(parent.toPath()).supportsFileAttributeView("posix")) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else emptyArray()
        val temporary = Files.createTempFile(parent.toPath(), ".qlipbod-", ".tmp", *attributes)
        try {
            FileChannel.open(temporary, WRITE).use { channel ->
                val buffer = java.nio.ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            // Fail rather than silently downgrade to a non-atomic write on unsupported filesystems.
            Files.move(temporary, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            FileChannel.open(parent.toPath()).use { it.force(true) }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun write(file: File, text: String) = write(file, text.toByteArray(Charsets.UTF_8))
}
