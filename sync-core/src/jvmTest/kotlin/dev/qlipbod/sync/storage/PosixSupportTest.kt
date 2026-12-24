package dev.qlipbod.sync.storage

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class PosixSupportTest {
    @Test
    fun `state storage works when the platform cannot query a file store`() {
        val original = PosixSupport.probe
        val dir = createTempDirectory("qlipbod-no-filestore").toFile()
        // Android's java.nio.file implementation throws for getFileStore; that must not
        // stop the shared storage layer from writing state or opening its owner lock.
        PosixSupport.probe = { throw UnsupportedOperationException("getFileStore") }
        try {
            SecureFiles.directory(dir)
            val file = File(dir, "state.json")
            SecureFiles.write(file, "hello")
            assertEquals("hello", file.readText())
            StateDirectoryLock.acquire(dir).use { }
            val identity = FileIdentityStorage(dir).loadOrCreate()
            assertEquals(identity.fingerprint.hex, FileIdentityStorage(dir).load()?.fingerprint?.hex)
        } finally {
            PosixSupport.probe = original
            dir.deleteRecursively()
        }
    }
}
