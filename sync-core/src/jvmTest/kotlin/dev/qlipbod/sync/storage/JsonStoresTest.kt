package dev.qlipbod.sync.storage

import dev.qlipbod.sync.TestIdentity
import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.crypto.Sha256
import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.sync.trust.TrustStore
import dev.qlipbod.sync.history.ClipHistory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JsonStoresTest {

    private fun tempFile(name: String): File =
        File.createTempFile("qlipbod-test-$name", ".json").apply { deleteOnExit() }

    private fun fp(seed: String) = Fingerprint.ofDigest(Sha256.digest(seed.encodeToByteArray()))

    @Test
    fun `trust store persists to disk and reloads`() {
        val file = tempFile("trust")
        val store = TrustStore(JsonTrustStorage(file))
        val peer = store.add(fp("peer-a"), "Keres' Pixel")

        val reloaded = TrustStore(JsonTrustStorage(file))
        assertTrue(reloaded.isTrusted(peer.fingerprint))
        assertEquals("Keres' Pixel", reloaded.find(peer.fingerprint)?.label)
    }

    @Test
    fun `corrupt trust file loads as empty store instead of crashing`() {
        val file = tempFile("corrupt")
        file.writeText("{not json at all")

        val store = TrustStore(JsonTrustStorage(file))
        assertEquals(0, store.all().size)
    }

    @Test
    fun `history persists to disk and reloads in order`() {
        val file = tempFile("history")
        val history = ClipHistory(capacity = 50, storage = JsonHistoryStorage(file))
        history.record(SyncEvent(origin = DeviceId("a"), sequence = 1, payload = "first"))
        history.record(SyncEvent(origin = DeviceId("b"), sequence = 1, payload = "second"))

        val reloaded = ClipHistory(capacity = 50, storage = JsonHistoryStorage(file))
        assertEquals(2, reloaded.size())
        assertEquals(listOf("second", "first"), reloaded.recent().map { it.payload })
    }

    @Test
    fun `corrupt history file loads as empty history instead of crashing`() {
        val file = tempFile("corrupt-history")
        file.writeText("garbage!!!")
        assertEquals(0, ClipHistory(storage = JsonHistoryStorage(file)).size())
    }

    /**
     * The store still boots empty (never boot-loop on bad JSON), but the unreadable file
     * must not sit where the next save overwrites it — that turns a recoverable corruption
     * into a permanently orphaned pairing list (plan §13).
     */
    @Test
    fun `corrupt trust file is kept as a quarantine copy instead of being overwritten`() {
        val file = tempFile("quarantine-trust")
        file.writeText("{not json at all")

        assertEquals(0, TrustStore(JsonTrustStorage(file)).all().size)

        assertTrue(!file.exists(), "the unreadable file must be moved before a save can clobber it")
        val kept = StateQuarantine.find(file)
        assertEquals(1, kept.size)
        assertEquals("{not json at all", kept.single().readText())
    }

    @Test
    fun `quarantine keeps every corrupt generation rather than replacing earlier evidence`() {
        val file = tempFile("quarantine-generations")
        file.writeText("first corruption")
        JsonTrustStorage(file).load()
        file.writeText("second corruption")
        JsonTrustStorage(file).load()

        val kept = StateQuarantine.find(file)
        assertEquals(2, kept.size)
        assertEquals(setOf("first corruption", "second corruption"), kept.map { it.readText() }.toSet())
    }

    @Test
    fun `corrupt history file is quarantined too`() {
        val file = tempFile("quarantine-history")
        file.writeText("garbage!!!")

        assertEquals(0, ClipHistory(storage = JsonHistoryStorage(file)).size())

        assertEquals(1, StateQuarantine.find(file).size)
    }

    @Test
    fun `a healthy or absent file is never quarantined`() {
        val absent = tempFile("not-yet-written").apply { delete() }
        assertEquals(0, TrustStore(JsonTrustStorage(absent)).all().size)
        assertTrue(StateQuarantine.find(absent).isEmpty())

        val healthy = tempFile("healthy")
        JsonTrustStorage(healthy).save(listOf(TrustedPeer(fp("peer-a"), "laptop", 0L)))
        assertEquals(1, TrustStore(JsonTrustStorage(healthy)).all().size)
        assertTrue(StateQuarantine.find(healthy).isEmpty())
    }

    @Test
    fun `quarantine reports the file, the kept copy, and a payload-free reason`() {
        val file = tempFile("quarantine-report")
        file.writeText("""{"payload":"hunter2" """)
        val reports = mutableListOf<QuarantinedState>()

        JsonTrustStorage(file, reports::add).load()

        val report = reports.single()
        assertEquals(file, report.file)
        assertTrue(report.backup.name.startsWith("${file.name}${StateQuarantine.MARKER}"))
        assertTrue(report.reason.isNotBlank())
        // Production diagnostics must never echo clip content back to the terminal.
        assertTrue(!report.reason.contains("hunter2"))
    }

    @Test
    fun `history deletion, clearing, and pruning persist to disk`() {
        val file = tempFile("history-mutations")
        fun history() = ClipHistory(capacity = 50, storage = JsonHistoryStorage(file))
        val history = history()
        history.record(SyncEvent(origin = DeviceId("a"), sequence = 1, payload = "deleted", sentAtMillis = 50L))
        history.record(SyncEvent(origin = DeviceId("a"), sequence = 2, payload = "keep", sentAtMillis = 500L))
        history.record(SyncEvent(origin = DeviceId("b"), sequence = 3, payload = "unknown age"))
        history.record(SyncEvent(origin = DeviceId("b"), sequence = 4, payload = "stale", sentAtMillis = 100L))

        assertTrue(history.delete(DeviceId("a"), 1))
        assertEquals(listOf("stale", "unknown age", "keep"), history().recent().map { it.payload })

        assertEquals(1, history().pruneBefore(300L), "pruning must remove timestamped old entries after reload")
        assertEquals(setOf("keep", "unknown age"), history().recent().map { it.payload }.toSet())

        assertEquals(2, history().clear())
        assertEquals(0, history().size())
    }
}
