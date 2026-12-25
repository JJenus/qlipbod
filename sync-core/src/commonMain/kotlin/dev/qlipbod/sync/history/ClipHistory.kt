package dev.qlipbod.sync.history

import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.SyncEvent

/**
 * Bounded, deduplicated record of synced clips (plan §7, §12).
 *
 * - Capacity 50 by default, FIFO eviction (the "recommended" depth chosen for v1).
 * - Deduplicated by (origin, sequence) so bounce-backs and re-received events
 *   never create duplicates.
 * - Keeping the *loser* of a conflict in history ensures nothing is silently lost.
 * - [search], [delete], [clear], and [pruneBefore] are owner-facing history capabilities
 *   backed by the same persistence seam; every mutation is written through.
 */
class ClipHistory(
    private val capacity: Int = 50,
    private val storage: HistoryStorage? = null,
) {
    // Oldest first. ArrayDeque is the multiplatform-idiomatic ring-buffer backbone.
    private val events = ArrayDeque<SyncEvent>()

    init {
        storage?.load()?.forEach { events.addLast(it) }
    }

    /** @return false when the event was already present (deduplicated). */
    fun record(event: SyncEvent): Boolean {
        if (contains(event.origin, event.sequence)) return false
        events.addLast(event)
        while (events.size > capacity) events.removeFirst()
        storage?.save(events.toList())
        return true
    }

    /** Newest first. */
    fun recent(limit: Int = capacity): List<SyncEvent> =
        events.toList().asReversed().take(limit.coerceAtLeast(0))

    /**
     * Case-insensitive payload search, newest first. Sensitive entries are never matched by
     * content so a query cannot be used as an oracle for a hidden preview.
     */
    fun search(query: String, limit: Int = capacity): List<SyncEvent> {
        val needle = query.trim()
        if (needle.isEmpty()) return recent(limit)
        return events.toList().asReversed().asSequence()
            .filter { !it.sensitive && it.payload.contains(needle, ignoreCase = true) }
            .take(limit.coerceAtLeast(0))
            .toList()
    }

    /** Delete one recorded clip; @return false when it was not present. */
    fun delete(origin: DeviceId, sequence: Long): Boolean {
        val removed = events.removeAll { it.origin == origin && it.sequence == sequence }
        if (removed) storage?.save(events.toList())
        return removed
    }

    /** Delete every recorded clip; @return how many were removed. */
    fun clear(): Int {
        val count = events.size
        if (count > 0) {
            events.clear()
            storage?.save(emptyList())
        }
        return count
    }

    /**
     * Remove entries whose timestamp is older than [cutoffMillis]. Entries without a timestamp
     * are kept because their age is unknown.
     */
    fun pruneBefore(cutoffMillis: Long): Int {
        val before = events.size
        events.removeAll { event -> event.sentAtMillis?.let { it < cutoffMillis } == true }
        val removed = before - events.size
        if (removed > 0) storage?.save(events.toList())
        return removed
    }

    fun contains(origin: DeviceId, sequence: Long): Boolean =
        events.any { it.origin == origin && it.sequence == sequence }

    fun size(): Int = events.size
}