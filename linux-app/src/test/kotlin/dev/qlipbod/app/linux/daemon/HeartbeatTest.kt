package dev.qlipbod.app.linux.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Dead-peer detection without a wire change (docs/seamless-sync-plan.md): silence on a heartbeating link ends it. */
class HeartbeatTest {
    @Test
    fun `peers that heartbeat learn about each other and the heartbeat never reaches the clipboard`() {
        val idA = wireIdentity("hb-a")
        val idB = wireIdentity("hb-b")
        val aClip = FakeClipboard()
        val bClip = FakeClipboard()
        val a = newWireDaemon(idA, aClip, wireTrust(idA, idB), heartbeatIntervalMs = 100)
        val b = newWireDaemon(idB, bClip, wireTrust(idA, idB), heartbeatIntervalMs = 100)
        try {
            link(a, b)
            await { a.heartbeatSeen(idB.fingerprint) && b.heartbeatSeen(idA.fingerprint) }
            Thread.sleep(400)
            assertEquals(0, aClip.writes)
            assertEquals(0, bClip.writes)
            assertNull(aClip.value)
            assertNull(bClip.value)
            assertTrue(a.isConnected(idB.fingerprint) && b.isConnected(idA.fingerprint))
        } finally {
            b.close()
            a.close()
        }
    }

    @Test
    fun `a heartbeating peer that goes silent is closed so it can reconnect`() {
        val idA = wireIdentity("hb-c")
        val idB = wireIdentity("hb-d")
        val a = newWireDaemon(idA, FakeClipboard(), wireTrust(idA, idB), heartbeatIntervalMs = 100, deadAfterMs = 500)
        // B announces itself once at connect, then never again: it behaves like a peer that vanished.
        val b = newWireDaemon(idB, FakeClipboard(), wireTrust(idA, idB), heartbeatIntervalMs = 3_600_000)
        try {
            link(a, b)
            await { a.heartbeatSeen(idB.fingerprint) }
            await(10_000) { !a.isConnected(idB.fingerprint) }
        } finally {
            b.close()
            a.close()
        }
    }

    @Test
    fun `a peer that never heartbeats is not closed for being quiet`() {
        val idA = wireIdentity("hb-e")
        val idB = wireIdentity("hb-f")
        val a = newWireDaemon(idA, FakeClipboard(), wireTrust(idA, idB), heartbeatIntervalMs = 100, deadAfterMs = 300)
        val b = newWireDaemon(idB, FakeClipboard(), wireTrust(idA, idB), heartbeatsEnabled = false)
        try {
            link(a, b)
            Thread.sleep(1_500)
            assertFalse(a.heartbeatSeen(idB.fingerprint))
            assertTrue(a.isConnected(idB.fingerprint), "an older peer must not be dropped for being idle")
        } finally {
            b.close()
            a.close()
        }
    }

    @Test
    fun `unpair removes trust and closes the live connection`() {
        val idA = wireIdentity("hb-g")
        val idB = wireIdentity("hb-h")
        val a = newWireDaemon(idA, FakeClipboard(), wireTrust(idA, idB))
        val b = newWireDaemon(idB, FakeClipboard(), wireTrust(idA, idB))
        try {
            link(a, b)
            assertTrue(a.unpair(idB.fingerprint))
            assertFalse(a.trustStore.isTrusted(idB.fingerprint))
            await { !a.isConnected(idB.fingerprint) && !b.isConnected(idA.fingerprint) }
            assertFalse(a.unpair(idB.fingerprint), "a second unpair finds nothing")
        } finally {
            b.close()
            a.close()
        }
    }

    @Test
    fun `dropConnections closes every link so remembered addresses can reconnect over a new network`() {
        val idA = wireIdentity("hb-i")
        val idB = wireIdentity("hb-j")
        val a = newWireDaemon(idA, FakeClipboard(), wireTrust(idA, idB))
        val b = newWireDaemon(idB, FakeClipboard(), wireTrust(idA, idB))
        try {
            link(a, b)
            a.dropConnections()
            await { !a.isConnected(idB.fingerprint) && !b.isConnected(idA.fingerprint) }
            assertTrue(a.trustStore.isTrusted(idB.fingerprint), "dropping connections must not forget the pairing")
        } finally {
            b.close()
            a.close()
        }
    }
}
