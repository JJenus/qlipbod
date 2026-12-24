package dev.qlipbod.app.linux.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Password-manager and OTP copies never leave the device (plan §9/§10.4). */
class SensitiveClipTest {
    @Test
    fun `a clip the platform marks sensitive is not broadcast and later normal copies still sync`() {
        val idA = wireIdentity("sens-a")
        val idB = wireIdentity("sens-b")
        val aClip = FakeClipboard()
        val bClip = FakeClipboard()
        val daemonA = newWireDaemon(idA, aClip, wireTrust(idA, idB))
        val daemonB = newWireDaemon(idB, bClip, wireTrust(idA, idB))
        try {
            link(daemonA, daemonB)

            aClip.sensitive = true
            aClip.value = "correct horse battery staple"
            assertFalse(daemonA.poll(), "a sensitive clip must not be sent")
            Thread.sleep(300)
            assertEquals(null, bClip.value, "the peer must never see the sensitive text")
            assertEquals(0, daemonA.broadcastLog.size)

            aClip.sensitive = false
            aClip.value = "an ordinary note"
            assertTrue(daemonA.poll())
            await { bClip.value == "an ordinary note" }
            assertEquals(1, daemonA.broadcastLog.size)
        } finally {
            daemonB.close()
            daemonA.close()
        }
    }

    @Test
    fun `the same sensitive text is not retried on every poll`() {
        val id = wireIdentity("sens-c")
        val clip = FakeClipboard()
        val daemon = newWireDaemon(id, clip, wireTrust())
        try {
            clip.sensitive = true
            clip.value = "otp 123456"
            assertFalse(daemon.poll())
            assertFalse(daemon.poll())
            assertEquals(0, daemon.broadcastLog.size)
        } finally {
            daemon.close()
        }
    }

    @Test
    fun `when the user opts in a sensitive clip is synced like any other and turning it off stops it again`() {
        val idA = wireIdentity("sens-d")
        val idB = wireIdentity("sens-e")
        val aClip = FakeClipboard()
        val bClip = FakeClipboard()
        var allowed = true
        val daemonA = newWireDaemon(idA, aClip, wireTrust(idA, idB), allowSensitive = { allowed })
        val daemonB = newWireDaemon(idB, bClip, wireTrust(idA, idB))
        try {
            link(daemonA, daemonB)
            aClip.sensitive = true
            aClip.value = "hunter2-opted-in"
            assertTrue(daemonA.poll(), "an opted-in sensitive clip must be sent")
            await { bClip.value == "hunter2-opted-in" }

            allowed = false
            aClip.value = "hunter3-opted-out"
            assertFalse(daemonA.poll())
            Thread.sleep(300)
            assertEquals("hunter2-opted-in", bClip.value)
        } finally {
            daemonB.close()
            daemonA.close()
        }
    }
}
