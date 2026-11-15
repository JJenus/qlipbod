package dev.qlipbod.sync.storage

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertFailsWith

class StateDirectoryLockTest {
    @Test
    fun `a second state owner is refused until the first closes`() {
        val dir = createTempDirectory("qlipbod-lock").toFile()
        try {
            StateDirectoryLock.acquire(dir).use {
                assertFailsWith<IllegalStateException> { StateDirectoryLock.acquire(dir) }
            }
            StateDirectoryLock.acquire(dir).close()
        } finally { dir.deleteRecursively() }
    }
}
