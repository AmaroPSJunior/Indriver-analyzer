package com.uberanalyzer.service

/** A gesture attempt is never repeated on an old or ambiguous slot. */
internal class OfferDismissProgress<K, W> {
    data class Row<K>(val key: K, val y: Int)
    private data class Attempt<K, W>(val key: K, val window: W, val y: Int, val tolerance: Int, val capture: Long)
    private data class Observation<K, W>(val window: W, val rows: List<K>, val capture: Long)
    private var pending: Attempt<K, W>? = null
    private var observation: Observation<K, W>? = null
    private var lastObservedAt = 0L
    val awaitingProgress: Boolean @Synchronized get() = pending != null

    @Synchronized fun record(key: K, window: W, y: Int, tolerance: Int, capture: Long) {
        pending = Attempt(key, window, y, tolerance, capture)
        observation = null
        lastObservedAt = capture
    }

    /** Caller supplies rows only for a complete, uniquely identified fresh capture. */
    @Synchronized fun observe(window: W, rows: List<Row<K>>?, capture: Long): Boolean {
        val attempt = pending ?: return true
        if (capture <= attempt.capture || capture <= lastObservedAt) return false
        lastObservedAt = capture
        if (rows.isNullOrEmpty() || rows.any { it.key == attempt.key } ||
            rows.map { it.key }.distinct().size != rows.size ||
            !rows.zipWithNext().all { (a,b) -> a.y < b.y }) {
            observation = null
            return false
        }
        if (window == attempt.window && rows.any { kotlin.math.abs(it.y - attempt.y) <= attempt.tolerance }) {
            confirmEmpty()
            return true
        }
        val keys = rows.map { it.key }
        val prior = observation
        if (prior != null && window == prior.window && keys == prior.rows && capture > prior.capture) {
            confirmEmpty()
            return true
        }
        observation = Observation(window, keys, capture)
        return false
    }

    @Synchronized fun confirmEmpty() {
        pending = null
        observation = null
    }
}
