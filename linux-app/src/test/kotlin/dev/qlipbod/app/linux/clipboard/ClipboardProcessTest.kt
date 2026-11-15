package dev.qlipbod.app.linux.clipboard

import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertTrue
import java.util.concurrent.TimeUnit

class ClipboardProcessTest {
    @Test
    fun `a child that never closes stdout cannot bypass the deadline`() {
        val started = System.nanoTime()
        assertFails { ClipboardProcess.run(listOf("sh", "-c", "sleep 10"), timeoutMs = 100) }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
    }

    @Test
    fun `a child that never consumes stdin cannot bypass the deadline`() {
        val started = System.nanoTime()
        assertFails { ClipboardProcess.run(listOf("sh", "-c", "sleep 10"), "x".repeat(1_000_000), timeoutMs = 100) }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
    }
}
