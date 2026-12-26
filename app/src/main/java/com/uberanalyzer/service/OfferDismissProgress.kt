package com.uberanalyzer.service

/** A gesture attempt is never repeated on an old or ambiguous slot. */
internal class OfferDismissProgress<K, W> {
    data class Row<K>(val key: K, val y: Int)
    private data class Attempt<K, W>(val key: K, val window: W, val y: Int, val tolerance: Int, val capture: Long, val viewportEpoch: Long)
    private data class Observation<K, W>(val window: W, val rows: List<K>, val capture: Long, val viewportEpoch: Long)
    private var pending: Attempt<K, W>? = null
    private var observation: Observation<K, W>? = null
    private var idleObservation: Observation<K, W>? = null
    private var lastObservedAt = 0L
    private data class AttemptCount<W>(val window: W, val count: Int, val viewportEpoch: Long)
    private val attempts = mutableMapOf<K, AttemptCount<W>>()
    @Synchronized fun canAttempt(key: K): Boolean = !awaitingProgress && (attempts[key]?.count ?: 0) < 2
    val awaitingProgress: Boolean @Synchronized get() = pending != null

    @Synchronized fun record(key: K, window: W, y: Int, tolerance: Int, capture: Long, viewportEpoch: Long = 0L) {
        idleObservation = null
        attempts[key] = AttemptCount(window, (attempts[key]?.count ?: 0) + 1, viewportEpoch)
        pending = Attempt(key, window, y, tolerance, capture, viewportEpoch)
        observation = null
        lastObservedAt = capture
    }

    /** Caller supplies rows only for a complete, uniquely identified fresh capture. */
    @Synchronized fun observe(window: W, rows: List<Row<K>>?, capture: Long, viewportEpoch: Long = 0L): Boolean {
        val attempt = pending
        if (capture <= (attempt?.capture ?: 0L) || capture <= lastObservedAt) return attempt == null
        lastObservedAt = capture
        if (rows.isNullOrEmpty() ||
            rows.map { it.key }.distinct().size != rows.size ||
            !rows.zipWithNext().all { (a,b) -> a.y < b.y }) {
            observation = null
            idleObservation = null
            return attempt == null
        }
        val keys = rows.map { it.key }
        if (attempt == null) {
            // A previously failed key can become eligible again only after two
            // complete stable lists corroborate its disappearance.
            val priorIdle = idleObservation
            if (priorIdle != null && window == priorIdle.window && keys == priorIdle.rows && viewportEpoch == priorIdle.viewportEpoch) {
                attempts.entries.removeAll { it.value.window == window && it.value.viewportEpoch == viewportEpoch && it.key !in keys }
            }
            idleObservation = Observation(window, keys, capture, viewportEpoch)
            return true
        }
        idleObservation = null
        val prior = observation
        val same = rows.singleOrNull { it.key == attempt.key }
        if (same != null) {
            // A failed or cancelled gesture must not freeze the entire queue.
            // Retry only after two complete fresh observations of the same key in the same slot.
            if (window != attempt.window || viewportEpoch != attempt.viewportEpoch || kotlin.math.abs(same.y - attempt.y) > attempt.tolerance) {
                observation = null
                return false
            }
            if (prior != null && window == prior.window && keys == prior.rows && viewportEpoch == prior.viewportEpoch && capture > prior.capture) {
                pending = null
                observation = null
                return true
            }
            observation = Observation(window, keys, capture, viewportEpoch)
            return false
        }
        if (window == attempt.window && rows.any { kotlin.math.abs(it.y - attempt.y) <= attempt.tolerance }) {
            clearConfirmedAttempt(attempt.key, viewportEpoch == attempt.viewportEpoch)
            return true
        }
        if (prior != null && window == prior.window && keys == prior.rows && viewportEpoch == prior.viewportEpoch && capture > prior.capture) {
            if (window == attempt.window) clearConfirmedAttempt(attempt.key, viewportEpoch == attempt.viewportEpoch)
            else {
                // A newly opened/rotated window is not evidence that the old offer was removed.
                // Retire only the pending action; retain its attempt count.
                pending = null
                observation = null
            }
            return true
        }
        observation = Observation(window, keys, capture, viewportEpoch)
        return false
    }

    private fun clearConfirmedAttempt(key: K, sameViewport: Boolean) {
        if (sameViewport) attempts.remove(key)
        pending = null
        observation = null
    }

    @Synchronized fun confirmEmptyForWindow(window: W) {
        // A different application window cannot prove that the attempted offer left.
        if (pending != null && pending?.window != window) return
        confirmEmpty()
    }

    @Synchronized fun confirmEmpty() {
        attempts.clear()
        idleObservation = null
        pending = null
        observation = null
    }
}
