package dev.qlipbod.app.linux.daemon

import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.SyncEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Daemon clipboard-plane contract (plan §8, §9) — no sockets here:
 * - a new user copy surfaced by [SyncDaemon.poll] reaches the engine exactly once
 * - boot-time clipboard content is never re-synced
 * - a network-applied clip is written to the clipboard, and the resulting
 *   OS-level clipboard echo is suppressed (never rebroadcast)
 * - clipboard read failures degrade to "no change" instead of crashing the daemon
 */
class SyncDaemonTest {

    @Test
    fun `manual browser input publishes once without exposing the boot clipboard`() {
        val clipboard = FakeClipboard("private boot")
        val daemon = newTestDaemon("desktop", clipboard, trustFor("desktop"))
        try {
            kotlin.test.assertNull(daemon.sharedClip())
            daemon.publishManualClip("from phone")
            assertEquals("from phone", clipboard.value)
            assertEquals("from phone", daemon.sharedClip()?.text)
            assertEquals(1, daemon.broadcastLog.size)
            assertFalse(daemon.poll())
            kotlin.test.assertFails { daemon.publishManualClip("x".repeat(1_000_001)) }
            assertEquals("from phone", clipboard.value)
            assertEquals(1, daemon.broadcastLog.size)
        } finally { daemon.close() }
    }

    @Test
    fun `manual input size preflight includes full width sequence before touching clipboard`() {
        val identity = TestIdentity("desktop")
        val codec = dev.qlipbod.sync.protocol.FrameCodec
        val overhead = codec.encodeFrame(SyncEvent(origin = identity.deviceId, sequence = 1, payload = "")).size - codec.HEADER_BYTES
        val borderline = "x".repeat(codec.DEFAULT_MAX_FRAME_BYTES - overhead)
        val clipboard = FakeClipboard("unchanged")
        val daemon = dev.qlipbod.sync.daemon.SyncDaemon(identity, trustFor("desktop"),
            dev.qlipbod.sync.engine.InMemoryMonotonicClock(Long.MAX_VALUE - 10),
            dev.qlipbod.sync.history.ClipHistory(), clipboard)
        try {
            kotlin.test.assertFails { daemon.publishManualClip(borderline) }
            assertEquals("unchanged", clipboard.value)
            kotlin.test.assertNull(daemon.sharedClip())
        } finally { daemon.close() }
    }

    @Test
    fun `resuming does not broadcast clipboard content copied while paused`() {
        var paused = false
        val clipboard = FakeClipboard("boot")
        val daemon = dev.qlipbod.sync.daemon.SyncDaemon(
            identity = TestIdentity("alpha"), trustStore = trustFor("alpha"),
            clock = dev.qlipbod.sync.engine.InMemoryMonotonicClock(),
            history = dev.qlipbod.sync.history.ClipHistory(), clipboard = clipboard,
            recordDiagnostics = true, isPaused = { paused },
        )
        try {
            paused = true
            clipboard.value = "secret copied while paused"
            assertFalse(daemon.poll())
            paused = false
            assertFalse(daemon.poll(), "resuming must reset the baseline, never send the paused clip")
            assertTrue(daemon.broadcastLog.isEmpty())
            clipboard.value = "safe new copy"
            assertTrue(daemon.poll())
            assertEquals("safe new copy", daemon.broadcastLog.single().payload)
        } finally { daemon.close() }
    }

    @Test
    fun `policy generation catches pause and resume between clipboard polls`() {
        var policy = "first"
        val clipboard = FakeClipboard("boot")
        val daemon = dev.qlipbod.sync.daemon.SyncDaemon(
            identity = TestIdentity("alpha"), trustStore = trustFor("alpha"),
            clock = dev.qlipbod.sync.engine.InMemoryMonotonicClock(),
            history = dev.qlipbod.sync.history.ClipHistory(), clipboard = clipboard,
            recordDiagnostics = true, policyToken = { policy },
        )
        try {
            // Both control commands completed before the next native notification/poll.
            clipboard.value = "paused secret"
            policy = "resumed generation"
            assertFalse(daemon.poll())
            assertTrue(daemon.broadcastLog.isEmpty())
            clipboard.value = "safe new copy"
            assertTrue(daemon.poll())
        } finally { daemon.close() }
    }

    @Test
    fun `poll broadcasts a new user copy exactly once`() {
        val clipboard = FakeClipboard()
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha"))

        clipboard.value = "hello"

        assertTrue(daemon.poll(), "first poll must surface the new copy")
        assertEquals(listOf("hello"), daemon.broadcastLog.map { it.payload })
        assertEquals(1L, daemon.broadcastLog[0].sequence)

        assertFalse(daemon.poll(), "unchanged clipboard must stay silent")
        assertEquals(1, daemon.broadcastLog.size)
        assertEquals("hello", daemon.lastSeen)
        daemon.close()
    }

    @Test
    fun `clipboard content present at boot is not re-synced`() {
        val clipboard = FakeClipboard("pre-existing")
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha"))

        assertTrue(daemon.broadcastLog.isEmpty(), "boot content must not be broadcast")
        assertFalse(daemon.poll(), "boot content must not be broadcast on the first poll either")
        assertEquals("pre-existing", daemon.lastSeen)
        daemon.close()
    }

    @Test
    fun `network-applied clip is written to the clipboard and never rebroadcast`() {
        val clipboard = FakeClipboard()
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha", "beta"))
        clipboard.value = "from user"
        assertTrue(daemon.poll())
        assertEquals(1, daemon.broadcastLog.size)

        val peer = trustedPeer("beta")
        daemon.engine.onPeerMessage(peer, SyncEvent(origin = DeviceId("beta"), sequence = 1, payload = "from phone"))

        assertEquals("from phone", clipboard.value, "applied clip must reach the OS clipboard")
        assertEquals(1, clipboard.writes)
        assertEquals(1, daemon.broadcastLog.size, "peer events are never broadcast")

        // The OS clipboard now reports the value we wrote ourselves — must not re-enter the engine.
        assertFalse(daemon.poll(), "echo of our own write must be suppressed")
        assertEquals(1, daemon.broadcastLog.size, "no rebroadcast of the network-applied clip")
        assertEquals(2, daemon.engine.history.size(), "local copy + applied clip both recorded")
        daemon.close()
    }

    @Test
    fun `clipboard read failure degrades to no change`() {
        val daemon = newTestDaemon("alpha", ThrowingClipboard(), trustFor("alpha"))

        assertFalse(daemon.poll(), "a failed read must not crash the daemon")
        assertEquals(0, daemon.engine.history.size())
        daemon.close()
    }

    /** Echo suppression must expire: the same text can be a genuine later user copy (§9). */
    @Test
    fun `copying previously received text after another copy broadcasts again`() {
        val clipboard = FakeClipboard()
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha", "beta"))
        try {
            daemon.engine.onPeerMessage(
                trustedPeer("beta"),
                SyncEvent(origin = DeviceId("beta"), sequence = 1, payload = "received text"),
            )
            assertFalse(daemon.poll(), "the immediate clipboard echo must not broadcast")

            clipboard.value = "different user copy"
            assertTrue(daemon.poll())
            clipboard.value = "received text"

            assertTrue(daemon.poll(), "a later deliberate copy must not be mistaken for the old echo")
            assertEquals(listOf("different user copy", "received text"), daemon.broadcastLog.map { it.payload })
        } finally {
            daemon.close()
        }
    }

    @Test
    fun `copying the previous local text after a remote write is not lost before polling`() {
        val clipboard = FakeClipboard("previous local")
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha", "beta"))
        try {
            daemon.engine.onPeerMessage(trustedPeer("beta"),
                SyncEvent(origin = DeviceId("beta"), sequence = 1, payload = "remote"))
            clipboard.value = "previous local"
            assertTrue(daemon.poll())
            assertEquals("previous local", daemon.broadcastLog.single().payload)
        } finally {
            daemon.close()
        }
    }

    @Test
    fun `recent history is newest first and respects the requested limit`() {
        val clipboard = FakeClipboard("boot")
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha", "beta"))
        try {
            daemon.engine.onPeerMessage(
                trustedPeer("beta"),
                SyncEvent(origin = DeviceId("beta"), sequence = 1, payload = "from computer"),
            )
            clipboard.value = "from phone"
            assertTrue(daemon.poll())

            assertEquals(listOf("from phone", "from computer"), daemon.recentHistory().map { it.payload })
            assertEquals(listOf("from phone"), daemon.recentHistory(1).map { it.payload })
            assertTrue(daemon.recentHistory(0).isEmpty())
        } finally {
            daemon.close()
        }
    }
}
