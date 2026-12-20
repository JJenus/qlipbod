package dev.qlipbod.sync.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ResolveRetryTrackerTest {
    @Test
    fun `attempts count up to the limit and then stop for good`() {
        val tracker = ResolveRetryTracker(3)
        assertEquals(listOf(1, 2, 3), List(3) { tracker.nextAttempt("svc") })
        // the old code restarted counting here and retried forever
        repeat(50) { assertNull(tracker.nextAttempt("svc")) }
    }

    @Test
    fun `forgetting a name lets a service that reappears retry again`() {
        val tracker = ResolveRetryTracker(2)
        repeat(5) { tracker.nextAttempt("svc") }
        assertNull(tracker.nextAttempt("svc"))
        tracker.forget("svc")
        assertEquals(1, tracker.nextAttempt("svc"))
    }

    @Test
    fun `names are tracked independently`() {
        val tracker = ResolveRetryTracker(1)
        assertEquals(1, tracker.nextAttempt("a"))
        assertNull(tracker.nextAttempt("a"))
        assertEquals(1, tracker.nextAttempt("b"))
    }
}
