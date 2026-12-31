package com.example.brain

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks the last 5 execution durations per action key and computes their median
 * so Capitán can decide when to announce progress before/during slow actions.
 */
object ActionLatencyTracker {
    private const val WINDOW_SIZE = 5
    const val UPFRONT_THRESHOLD_MS = 2_000L
    const val SILENCE_WAIT_MS = 1_500L

    private val history = ConcurrentHashMap<String, ArrayDeque<Long>>()

    fun record(actionKey: String, durationMs: Long) {
        if (actionKey.isBlank() || durationMs < 0L) return
        val deque = history.getOrPut(actionKey) { ArrayDeque(WINDOW_SIZE) }
        synchronized(deque) {
            if (deque.size >= WINDOW_SIZE) {
                deque.removeFirst()
            }
            deque.addLast(durationMs)
        }
    }

    fun medianMs(actionKey: String): Long? {
        val deque = history[actionKey] ?: return null
        val sorted = synchronized(deque) {
            if (deque.isEmpty()) return null
            deque.sorted()
        }
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2L
        }
    }

    fun shouldAnnounceUpfront(
        actionKey: String,
        thresholdMs: Long = UPFRONT_THRESHOLD_MS
    ): Boolean {
        val median = medianMs(actionKey) ?: return false
        return median > thresholdMs
    }

    fun resetForTest() {
        history.clear()
    }
}
