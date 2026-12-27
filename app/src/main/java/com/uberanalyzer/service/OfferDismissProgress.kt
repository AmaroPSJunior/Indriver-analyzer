package com.uberanalyzer.service

/** A gesture attempt is never repeated on an old or ambiguous slot. */
internal class OfferDismissProgress<K, W> {
    data class Row<K>(val key: K, val y: Int)
    private data class Attempt<K, W>(val key: K, val window: W, val y: Int, val tolerance: Int, val capture: Long, val viewportEpoch: Long, val allowPartialPrefix: Boolean)
    private data class Observation<K, W>(val window: W, val rows: List<Row<K>>, val capture: Long, val viewportEpoch: Long, val completeList: Boolean, val absenceProofComplete: Boolean)
    private var pending: Attempt<K, W>? = null
    private var observation: Observation<K, W>? = null
    private var idleObservation: Observation<K, W>? = null
    private var lastObservedAt = 0L
    private data class AttemptCount<W>(val window: W, val count: Int, val viewportEpoch: Long)
    private val attempts = mutableMapOf<K, AttemptCount<W>>()
    @Synchronized fun canAttempt(key: K): Boolean = !awaitingProgress && (attempts[key]?.count ?: 0) < 2
    val awaitingProgress: Boolean @Synchronized get() = pending != null

    @Synchronized fun record(key: K, window: W, y: Int, tolerance: Int, capture: Long, viewportEpoch: Long = 0L, allowPartialPrefix: Boolean = false) {
        idleObservation = null
        attempts[key] = AttemptCount(window, (attempts[key]?.count ?: 0) + 1, viewportEpoch)
        pending = Attempt(key, window, y, tolerance, capture, viewportEpoch, allowPartialPrefix)
        observation = null
        lastObservedAt = capture
    }

    /** Partial input must be a freshly proven, contiguous fare prefix; it never proves disappearance. */
    @Synchronized fun observe(window: W, rows: List<Row<K>>?, capture: Long, viewportEpoch: Long = 0L, completeList: Boolean = true, absenceProofComplete: Boolean = true): Boolean {
        val attempt = pending
        if (capture <= (attempt?.capture ?: 0L) || capture <= lastObservedAt) return attempt == null
        lastObservedAt = capture
        if ((!completeList && attempt?.allowPartialPrefix != true) || rows.isNullOrEmpty() ||
            rows.map { it.key }.distinct().size != rows.size ||
            !rows.zipWithNext().all { (a,b) -> a.y < b.y }) {
            observation = null
            idleObservation = null
            return attempt == null
        }
        val keys = rows.map { it.key }
        fun stable(previous: Observation<K, W>?): Boolean = previous != null &&
            window == previous.window && viewportEpoch == previous.viewportEpoch && completeList == previous.completeList && absenceProofComplete == previous.absenceProofComplete && capture > previous.capture &&
            previous.rows.map { it.key } == keys && previous.rows.zip(rows).all { (a, b) ->
                kotlin.math.abs(a.y - b.y) <= (attempt?.tolerance ?: 8)
            }
        if (attempt == null) {
            // A previously failed key can become eligible again only after two
            // complete stable lists corroborate its disappearance.
            val priorIdle = idleObservation
            if (stable(priorIdle)) {
                attempts.entries.removeAll { it.value.window == window && it.value.viewportEpoch == viewportEpoch && it.key !in keys }
            }
            idleObservation = Observation(window, rows, capture, viewportEpoch, completeList, absenceProofComplete)
            return true
        }
        idleObservation = null
        val prior = observation
        val same = rows.singleOrNull { it.key == attempt.key }
        if (same != null) {
            // A failed or cancelled gesture must not freeze the entire queue.
            // Retry only after two complete fresh observations of the same key in the same slot.
            if (stable(prior)) {
                // Reordered rows may recover only with two stable full captures.
                // A different window/viewport must not authorize repeating the old action.
                if (window != attempt.window || viewportEpoch != attempt.viewportEpoch)
                    attempts[attempt.key] = AttemptCount(attempt.window, 2, attempt.viewportEpoch)
                pending = null
                observation = null
                return true
            }
            observation = Observation(window, rows, capture, viewportEpoch, completeList, absenceProofComplete)
            return false
        }
        if (window == attempt.window && viewportEpoch == attempt.viewportEpoch && rows.any { kotlin.math.abs(it.y - attempt.y) <= attempt.tolerance }) {
            retirePending(attempt.key, completeList && viewportEpoch == attempt.viewportEpoch)
            return true
        }
        if ((completeList || absenceProofComplete) && stable(prior)) {
            if (window == attempt.window) retirePending(attempt.key, completeList && viewportEpoch == attempt.viewportEpoch)
            else {
                // A newly opened/rotated window is not evidence that the old offer was removed.
                // Retire only the pending action; retain its attempt count.
                pending = null
                observation = null
            }
            return true
        }
        observation = Observation(window, rows, capture, viewportEpoch, completeList, absenceProofComplete)
        return false
    }

    private fun retirePending(key: K, confirmedRemoved: Boolean) {
        if (confirmedRemoved) attempts.remove(key)
        pending = null
        observation = null
    }

    @Synchronized fun confirmEmptyForWindow(window: W) {
        // A different application window cannot prove that the attempted offer left.
        attempts.entries.removeAll { it.value.window == window }
        if (pending?.window == window) {
            pending = null
            observation = null
        }
        idleObservation = null
    }

    @Synchronized fun confirmEmpty() {
        attempts.clear()
        idleObservation = null
        pending = null
        observation = null
    }
}
