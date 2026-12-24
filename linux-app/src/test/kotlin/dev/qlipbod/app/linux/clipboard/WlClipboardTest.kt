package dev.qlipbod.app.linux.clipboard

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Process-contract tests, not a claim of real compositor support. */
class WlClipboardTest {
    @Test
    fun `Wayland commands pass payload through stdin and preserve text`() {
        val calls = mutableListOf<Pair<List<String>, String?>>()
        val clipboard = WlClipboard(runCommand = { args, input ->
            calls += args to input
            if (input == null) "clipboard text\n" else null
        })
        assertEquals("clipboard text\n", clipboard.read())
        clipboard.write("literal $(not-a-command)\n")
        assertEquals(listOf("wl-paste", "--no-newline", "--type", "text"), calls[0].first)
        assertEquals("literal $(not-a-command)\n", calls[1].second)
        assertTrue(calls[1].first.none { it.contains("literal") })
    }

    @Test
    fun `Wayland read failures degrade but write failures remain visible`() {
        val clipboard = WlClipboard(runCommand = { _, _ -> error("no compositor access") })
        assertNull(clipboard.read())
        assertFails { clipboard.write("text") }
        assertNull(WlClipboard(startWatch = { error("no data-control") }).watch {})
    }

    @Test
    fun `Wayland watch markers notify and closing terminates the process`() {
        val process = ProcessBuilder("sh", "-c", "printf '.'; exec sleep 10").start()
        val notified = CountDownLatch(1)
        val watch = assertNotNull(WlClipboard(startWatch = { process }).watch { notified.countDown() })
        watch.use {
            assertTrue(notified.await(5, TimeUnit.SECONDS))
            assertTrue(it.active)
        }
        assertFalse(watch.active)
        assertTrue(process.waitFor(2, TimeUnit.SECONDS))
    }
}
