package dev.qlipbod.sync.history

import dev.qlipbod.sync.InMemoryHistoryStorage
import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.EventType
import dev.qlipbod.sync.protocol.SyncEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Clip history is the bounded, deduplicated record of synced clips (see plan §7/§12). */
class ClipHistoryTest {

    private fun event(origin: String, seq: Long, payload: String = "p$origin-$seq") = SyncEvent(
        origin = DeviceId(origin),
        sequence = seq,
        payload = payload,
    )

    @Test
    fun `history is bounded by capacity with fifo eviction`() {
        val history = ClipHistory(capacity = 3)
        history.record(event("a", 1))
        history.record(event("a", 2))
        history.record(event("a", 3))
        history.record(event("a", 4))

        assertEquals(3, history.size())
        assertFalse(history.contains(DeviceId("a"), 1), "oldest entry must be evicted")
        assertTrue(history.contains(DeviceId("a"), 4))
    }

    @Test
    fun `duplicate event is not recorded twice`() {
        val history = ClipHistory(capacity = 10)
        val e = event("a", 5)
        assertTrue(history.record(e))
        assertFalse(history.record(e), "same (origin, seq) must dedupe")
        assertEquals(1, history.size())
    }

    @Test
    fun `recent returns newest first`() {
        val history = ClipHistory(capacity = 10)
        history.record(event("a", 1))
        history.record(event("b", 2))
        assertEquals(2, history.recent().size)
        assertEquals(DeviceId("b"), history.recent()[0].origin)
        assertEquals(2L, history.recent()[0].sequence)
    }

    @Test
    fun `history persists through storage round trip`() {
        val storage = InMemoryHistoryStorage()
        val history = ClipHistory(capacity = 5, storage = storage)
        history.record(event("a", 1))
        history.record(event("b", 2))

        val reloaded = ClipHistory(capacity = 5, storage = storage)
        assertEquals(2, reloaded.size())
        assertTrue(reloaded.contains(DeviceId("b"), 2))
        assertEquals(listOf("b", "a"), reloaded.recent().map { it.origin.value })
    }

    @Test
    fun `record returns false when storage-backed and duplicate`() {
        val storage = InMemoryHistoryStorage()
        val history = ClipHistory(capacity = 5, storage = storage)
        val e = event("a", 1)
        history.record(e)
        assertFalse(history.record(e))
    }

    @Test
    fun `search matches payload case-insensitively newest first and respects limit`() {
        val history = ClipHistory(capacity = 10)
        history.record(event("a", 1, "Hello World"))
        history.record(event("b", 2, "hello there"))
        history.record(event("a", 3, "other text"))

        assertEquals(listOf("hello there", "Hello World"), history.search("HELLO").map { it.payload })
        assertEquals(listOf("hello there"), history.search("hello", limit = 1).map { it.payload })
        assertEquals(history.recent(), history.search("   "))
        assertTrue(history.search("hello", limit = 0).isEmpty())
        assertTrue(history.search("missing").isEmpty())
    }

    @Test
    fun `search never matches sensitive entries by hidden payload`() {
        val history = ClipHistory(capacity = 10)
        history.record(event("a", 1, "visible password policy"))
        history.record(event("a", 2, "hunter2-secret").copy(sensitive = true))

        assertEquals(listOf("visible password policy"), history.search("password").map { it.payload })
        assertTrue(history.search("hunter2").isEmpty())
        assertEquals(2, history.recent().size, "sensitive entries remain visible in recent history")
    }

    @Test
    fun `delete removes one entry and persists the remaining history`() {
        val storage = InMemoryHistoryStorage()
        val history = ClipHistory(capacity = 5, storage = storage)
        history.record(event("a", 1))
        history.record(event("b", 2))

        assertTrue(history.delete(DeviceId("a"), 1))
        assertFalse(history.delete(DeviceId("a"), 1), "deleting an absent entry reports false")
        val reloaded = ClipHistory(capacity = 5, storage = storage)
        assertEquals(1, reloaded.size())
        assertFalse(reloaded.contains(DeviceId("a"), 1))
        assertTrue(reloaded.contains(DeviceId("b"), 2))
    }

    @Test
    fun `clear removes every entry and persists an empty history`() {
        val storage = InMemoryHistoryStorage()
        val history = ClipHistory(capacity = 5, storage = storage)
        history.record(event("a", 1))
        history.record(event("b", 2))

        assertEquals(2, history.clear())
        assertEquals(0, history.clear(), "clearing an empty history removes nothing")
        assertEquals(0, history.size())
        assertEquals(0, ClipHistory(capacity = 5, storage = storage).size())
    }

    @Test
    fun `pruneBefore removes only timestamped entries older than the cutoff`() {
        val storage = InMemoryHistoryStorage()
        val history = ClipHistory(capacity = 10, storage = storage)
        history.record(event("a", 1, "expired").copy(sentAtMillis = 100L))
        history.record(event("a", 2, "boundary").copy(sentAtMillis = 200L))
        history.record(event("a", 3, "unknown age"))
        history.record(event("a", 4, "fresh").copy(sentAtMillis = 300L))

        assertEquals(1, history.pruneBefore(200L))
        assertEquals(3, history.size())
        assertFalse(history.contains(DeviceId("a"), 1))
        assertTrue(history.contains(DeviceId("a"), 2), "entry exactly at the cutoff is kept")
        assertTrue(history.contains(DeviceId("a"), 3), "unknown age is kept")
        assertTrue(history.contains(DeviceId("a"), 4))
        val reloaded = ClipHistory(capacity = 10, storage = storage)
        assertEquals(listOf(4L, 3L, 2L), reloaded.recent().map { it.sequence })
        assertEquals(0, history.pruneBefore(50L))
    }
}
