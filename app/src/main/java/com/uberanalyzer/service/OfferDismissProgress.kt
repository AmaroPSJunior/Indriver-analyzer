package com.uberanalyzer.service

/** A gesture attempt is never repeated on an old or ambiguous slot. */
internal class OfferDismissProgress<K, W> {
    data class Row<K>(val key: K, val y: Int)
    private data class Attempt<K, W>(val key: K, val window: W, val y: Int, val tolerance: Int, val capture: Long)
    private data class Observation<K, W>(val window: W, val rows: List<K>, val capture: Long)
    private var pending: Attempt<K, W>? = null
    private var observation: Observation<K, W>? = null
    private var lastObservedAt = 0L
    private val attempts = mutableMapOf<K, Int>()
    @Synchronized fun canAttempt(key: K): Boolean = !awaitingProgress && (attempts[key] ?: 0) < 2
    val awaitingProgress: Boolean @Synchronized get() = pending != null

    @Synchronized fun record(key: K, window: W, y: Int, tolerance: Int, capture: Long) {
        attempts[key] = (attempts[key] ?: 0) + 1
        pending = Attempt(key, window, y, tolerance, capture)
        observation = null
        lastObservedAt = capture
    }

    /** Caller supplies rows only for a complete, uniquely identified fresh capture. */
    @Synchronized fun observe(window: W, rows: List<Row<K>>?, capture: Long): Boolean {
        val attempt = pending ?: return true
        if (capture <= attempt.capture || capture <= lastObservedAt) return false
        lastObservedAt = capture
        if (rows.isNullOrEmpty() ||
            rows.map { it.key }.distinct().size != rows.size ||
            !rows.zipWithNext().all { (a,b) -> a.y < b.y }) {
            observation = null
            return false
        }
        val keys = rows.map { it.key }
        val prior = observation
        val same = rows.singleOrNull { it.key == attempt.key }
        if (same != null) {
            // A failed or cancelled gesture must not freeze the entire queue.
            // Retry only after two complete fresh observations of the same key in the same slot.
            if (window != attempt.window || kotlin.math.abs(same.y - attempt.y) > attempt.tolerance) {
                observation = null
                return false
            }
            if (prior != null && window == prior.window && keys == prior.rows && capture > prior.capture) {
                pending = null
                observation = null
                return true
            }
            observation = Observation(window, keys, capture)
            return false
        }
        if (window == attempt.window && rows.any { kotlin.math.abs(it.y - attempt.y) <= attempt.tolerance }) {
            clearConfirmedAttempt(attempt.key)
            return true
        }
        if (prior != null && window == prior.window && keys == prior.rows && capture > prior.capture) {
            clearConfirmedAttempt(attempt.key)
            return true
        }
        observation = Observation(window, keys, capture)
        return false
    }

    private fun clearConfirmedAttempt(key: K) {
        attempts.remove(key)
        pending = null
        observation = null
    }

    @Synchronized fun confirmEmpty() {
        attempts.clear()
        pending = null
        observation = null
    }
}
