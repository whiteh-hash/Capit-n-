package com.example

import com.example.brain.ActionLatencyTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActionLatencyTrackerTest {

    @Before
    fun setUp() {
        ActionLatencyTracker.resetForTest()
    }

    @Test
    fun `returns null median when empty`() {
        assertNull(ActionLatencyTracker.medianMs("unknown"))
        assertFalse(ActionLatencyTracker.shouldAnnounceUpfront("unknown"))
    }

    @Test
    fun `computes rolling median of last 5 executions`() {
        ActionLatencyTracker.record("web_search", 500L)
        ActionLatencyTracker.record("web_search", 800L)
        ActionLatencyTracker.record("web_search", 2600L)
        ActionLatencyTracker.record("web_search", 2900L)
        ActionLatencyTracker.record("web_search", 3100L)
        // Sorted: [500, 800, 2600, 2900, 3100] -> median 2600 (> 2000)
        assertEquals(2600L, ActionLatencyTracker.medianMs("web_search"))
        assertTrue(ActionLatencyTracker.shouldAnnounceUpfront("web_search"))

        // Push fast executions to evict the oldest two slow-window entries and drop median <= 2000.
        ActionLatencyTracker.record("web_search", 400L)
        ActionLatencyTracker.record("web_search", 600L)
        ActionLatencyTracker.record("web_search", 700L)
        // Last 5: [2900, 3100, 400, 600, 700] -> sorted [400, 600, 700, 2900, 3100] -> median 700
        assertEquals(700L, ActionLatencyTracker.medianMs("web_search"))
        assertFalse(ActionLatencyTracker.shouldAnnounceUpfront("web_search"))
    }
}
