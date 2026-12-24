package dev.qlipbod.sync.daemon

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.io.path.createTempDirectory

/**
 * `status` must be able to answer "is a peer connected right now?" without asking the
 * daemon to open a control port (plan §13). The daemon publishes a small heartbeat file
 * instead: fingerprints and counters only, never a payload. These tests pin the two
 * properties the CLI depends on — a stale heartbeat is never presented as live, and a
 * half-written file is ignored rather than quarantined (it is regenerated, not evidence).
 */
class LiveStatusTest {

    private fun tempFile(): File =
        File(createTempDirectory("live-status").toFile(), "runtime-status.json")

    private fun status(heartbeat: Long = 1_000L) = LiveStatus(
        daemonFingerprint = "a".repeat(64),
        syncPort = 4343,
        paused = false,
        connections = listOf(
            LiveConnection(
                fingerprint = "b".repeat(64),
                connectedSinceEpochMillis = 500L,
                lastActivityEpochMillis = 900L,
                lastReceivedAtEpochMillis = 900L,
                lastSentAtEpochMillis = 800L,
            ),
            // A session with no clip traffic yet must round-trip as "no activity", not as 0.
            LiveConnection(fingerprint = "c".repeat(64), connectedSinceEpochMillis = 700L),
        ),
        heartbeatEpochMillis = heartbeat,
    )

    @Test
    fun `live status round-trips sessions, activity, and heartbeat`() {
        val store = LiveStatusStore(tempFile())

        store.write(status())

        assertEquals(status(), store.read())
    }

    @Test
    fun `a missing live status is unknown rather than an error`() {
        assertNull(LiveStatusStore(tempFile()).read())
    }

    @Test
    fun `an unparseable live status is ignored instead of quarantined`() {
        val file = tempFile()
        file.writeText("""{"daemonFingerprint": """)

        assertNull(LiveStatusStore(file).read())

        // The file is rewritten on the next heartbeat; keeping a copy would accumulate junk.
        assertTrue(file.parentFile.listFiles()!!.none { it.name.contains("corrupt") })
    }

    @Test
    fun `a heartbeat older than the freshness window is stale`() {
        val fresh = status(heartbeat = 1_000L)

        assertTrue(!fresh.isStale(nowEpochMillis = 1_000L + LiveStatus.STALE_AFTER_MS))
        assertTrue(fresh.isStale(nowEpochMillis = 1_000L + LiveStatus.STALE_AFTER_MS + 1))
        assertEquals(LiveStatus.STALE_AFTER_MS - 1_000L, fresh.ageMs(LiveStatus.STALE_AFTER_MS))
        assertEquals(0L, fresh.ageMs(0L), "a clock that went backwards reports age zero, never a negative")
    }

    @Test
    fun `writer heartbeats immediately, refreshes, and removes the file on close`() {
        val file = tempFile()
        val store = LiveStatusStore(file)
        var heartbeats = 0L
        val writer = LiveStatusWriter(store, intervalMs = 20) {
            heartbeats += 1
            status(heartbeat = heartbeats).copy(syncPort = heartbeats.toInt())
        }

        writer.start()
        try {
            assertTrue(file.isFile, "the first heartbeat must be written before start() returns")
            awaitCondition { store.read()?.syncPort ?: 0 > 1 }
        } finally {
            writer.close()
        }

        assertTrue(!file.exists(), "a clean shutdown must not leave a heartbeat that looks live")
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out awaiting condition" }
            Thread.sleep(5)
        }
    }
}
