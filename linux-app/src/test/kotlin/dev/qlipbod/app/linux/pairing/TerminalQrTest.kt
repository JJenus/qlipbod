package dev.qlipbod.app.linux.pairing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TerminalQrTest {
    @Test
    fun `the QR is a square grid of half block cells with explicit black and white colors`() {
        val lines = TerminalQr.render("qlipbod://pair?v=1&k=ABCDEFGHIJ").lines()
        assertTrue(lines.size >= 15, "a version 3+ code with a quiet zone needs at least 15 text rows, got ${lines.size}")
        val widths = lines.map { line -> line.count { it == '\u2580' } }.toSet()
        assertEquals(1, widths.size, "every row must have the same number of cells")
        // two QR rows per text row: columns are about twice the text rows
        assertTrue(widths.single() >= lines.size * 2 - 3 && widths.single() <= lines.size * 2 + 1)
        assertTrue(lines.all { it.contains("\u001b[30;") || it.contains("\u001b[97;") })
        assertTrue(lines.all { it.endsWith("\u001b[0m") })
    }

    @Test
    fun `different input renders a different code and the same input renders the same`() {
        assertEquals(TerminalQr.render("same"), TerminalQr.render("same"))
        assertTrue(TerminalQr.render("one") != TerminalQr.render("two"))
    }
}
