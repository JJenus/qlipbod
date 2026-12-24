package dev.qlipbod.app.linux.clipboard

import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinuxClipboardTest {
    @Test
    fun `Wayland is selected explicitly instead of silently monitoring Xwayland only`() {
        assertIs<WlClipboard>(linuxClipboard(mapOf("WAYLAND_DISPLAY" to "wayland-0", "DISPLAY" to ":0")) { true })
        assertIs<XClipClipboard>(linuxClipboard(mapOf("DISPLAY" to ":0")) { true })
    }

    @Test
    fun `missing Wayland tools produce an actionable startup error`() {
        val error = assertFailsWith<IllegalStateException> {
            linuxClipboard(mapOf("WAYLAND_DISPLAY" to "wayland-0")) { false }
        }
        assertTrue(error.message!!.contains("wl-clipboard"))
    }
}
