package dev.qlipbod.app.linux.clipboard

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasswordManagerHintTest {
    private val withHint = "TARGETS\nUTF8_STRING\n${PasswordManagerHint.TARGET}\n"
    private val withoutHint = "TARGETS\nUTF8_STRING\nSTRING\n"

    @Test
    fun `a clip tagged secret by a password manager is sensitive`() {
        assertTrue(PasswordManagerHint.isSecret({ withHint }, { "secret\n" }))
    }

    @Test
    fun `a clip without the hint is ordinary`() {
        assertFalse(PasswordManagerHint.isSecret({ withoutHint }, { error("must not be read") }))
    }

    @Test
    fun `a hint with another value is not treated as secret`() {
        assertFalse(PasswordManagerHint.isSecret({ withHint }, { "something-else" }))
    }

    @Test
    fun `a hint that cannot be read is treated as secret rather than leaked`() {
        assertTrue(PasswordManagerHint.isSecret({ withHint }, { null }))
        assertTrue(PasswordManagerHint.isSecret({ withHint }, { throw IllegalStateException("boom") }))
    }

    @Test
    fun `a failed target listing says nothing and is ordinary`() {
        assertFalse(PasswordManagerHint.isSecret({ null }, { "secret" }))
        assertFalse(PasswordManagerHint.isSecret({ throw IllegalStateException("no X server") }, { "secret" }))
    }

    @Test
    fun `the X11 adapter asks xclip for the targets and the hint of the CLIPBOARD selection`() {
        val calls = mutableListOf<List<String>>()
        val clipboard = XClipClipboard { args, _ ->
            calls += args
            if ("TARGETS" in args) withHint else "secret"
        }
        assertTrue(clipboard.isSensitive())
        assertTrue(calls.all { "clipboard" in it }, "must never look at PRIMARY: $calls")
        assertTrue(calls.any { it.last() == PasswordManagerHint.TARGET })
    }

    @Test
    fun `the Wayland adapter lists types and reads the hint with wl-paste`() {
        val calls = mutableListOf<List<String>>()
        val clipboard = WlClipboard(runCommand = { args, _ ->
            calls += args
            if ("--list-types" in args) withHint else "secret"
        })
        assertTrue(clipboard.isSensitive())
        assertTrue(calls.any { "--list-types" in it })
        assertTrue(calls.all { it.first() == "wl-paste" })
    }
}
