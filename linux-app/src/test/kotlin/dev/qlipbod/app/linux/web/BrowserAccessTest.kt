package dev.qlipbod.app.linux.web

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserAccessTest {
    @Test
    fun `single use invitations create revocable sessions without storing bearer secrets`() {
        val dir = createTempDirectory("qlipbod-browser-access").toFile()
        try {
            var now = 1_000L
            val file = File(dir, "clients.json")
            val access = BrowserAccess(file) { now }
            val invite = access.createInvite()
            assertNull(access.authenticate(invite))
            val token = access.pair(invite, "Phone")
            assertEquals("Phone", access.authenticate(token)?.label)
            assertFails { access.pair(invite, "Other browser") }
            assertFalse(file.readText().contains(token))
            assertFalse(file.readText().contains(invite))
            assertNotNull(BrowserAccess(file) { now }.authenticate(token))
            access.revoke(access.clients().single().id)
            assertNull(access.authenticate(token))
            val expiredInvite = access.createInvite()
            now += 301_000
            assertFails { access.pair(expiredInvite, "Too late") }
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `expired sessions and corrupt persistent access fail closed`() {
        val dir = createTempDirectory("qlipbod-browser-access").toFile()
        try {
            var now = 1_000L
            val file = File(dir, "clients.json")
            val access = BrowserAccess(file) { now }
            val token = access.pair(access.createInvite(), "Phone")
            now += 8L * 24 * 60 * 60 * 1_000
            assertNull(access.authenticate(token))
            file.writeText("corrupt")
            assertFails { BrowserAccess(file) }
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `invalid labels do not consume invitations and session capacity is bounded`() {
        val dir = createTempDirectory("qlipbod-browser-access").toFile()
        try {
            val access = BrowserAccess(File(dir, "clients.json"))
            val invite = access.createInvite()
            assertFails { access.pair(invite, "bad\nlabel") }
            assertNotNull(access.authenticate(access.pair(invite, "Valid")))
            repeat(15) { access.pair(access.createInvite(), "Browser $it") }
            assertEquals(16, access.clients().size)
            assertFails { access.pair(access.createInvite(), "Over capacity") }
            assertTrue(access.clients().all { it.expiresAt > it.createdAt })
        } finally { dir.deleteRecursively() }
    }
}
