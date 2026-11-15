package dev.qlipbod.sync.storage

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions

/** One state owner prevents concurrent daemons from reusing sequences or losing trust writes (§4/§7). */
class StateDirectoryLock private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    override fun close() {
        try { lock.release() } finally { channel.close() }
    }

    companion object {
        fun acquire(directory: File): StateDirectoryLock {
            SecureFiles.directory(directory)
            val path = File(directory, "runtime.lock").toPath()
            val attributes = if (Files.getFileStore(directory.toPath()).supportsFileAttributeView("posix"))
                arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            else emptyArray()
            val channel = FileChannel.open(path, setOf(CREATE, WRITE), *attributes)
            try {
                val lock = channel.tryLock() ?: error("data directory is in use; stop qlipbod before pairing or changing trust")
                return StateDirectoryLock(channel, lock)
            } catch (error: Exception) {
                channel.close()
                throw IllegalStateException("data directory is in use or cannot be locked", error)
            }
        }
    }
}
