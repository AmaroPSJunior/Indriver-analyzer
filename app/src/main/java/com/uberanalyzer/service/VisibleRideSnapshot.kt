package com.uberanalyzer.service

/** Only complete captures may prune routes. One blank OCR frame is never authoritative. */
internal class VisibleRideSnapshot<T, W> {
    private var lastCaptureAt = 0L
    private var emptyCaptureAt = 0L
    private var window: W? = null

    fun accept(keys: List<T>, complete: Boolean, capturedAt: Long, visibleWindow: W?): List<T>? {
        if (capturedAt <= lastCaptureAt) return null
        lastCaptureAt = capturedAt
        if (visibleWindow == null || visibleWindow != window) emptyCaptureAt = 0L
        window = visibleWindow
        if (visibleWindow == null || !complete || keys.distinct().size != keys.size) {
            emptyCaptureAt = 0L
            return null
        }
        if (keys.isNotEmpty()) {
            emptyCaptureAt = 0L
            return keys
        }
        val confirmed = emptyCaptureAt > 0L && capturedAt - emptyCaptureAt in 250L..5000L
        emptyCaptureAt = capturedAt
        return if (confirmed) emptyList() else null
    }
}

/** A completed Android gesture is not proof that its card actually left the list. */
internal class ValueDismissProgress<T> {
    private var pending: Pair<T, Long>? = null
    fun record(key: T, capturedAt: Long) { pending = key to capturedAt }
    fun observe(keys: List<T>, complete: Boolean, capturedAt: Long): Boolean {
        val attempt = pending ?: return true
        if (!complete || capturedAt <= attempt.second || attempt.first in keys) return false
        pending = null
        return true
    }
}

/** Finish the original rejected offers before processing newly arrived cards. */
internal class ValueDismissBatch<T> {
    private val pending = mutableListOf<T>()
    fun next(rejected: List<T>, complete: Boolean): T? {
        if (!complete) return null
        pending.retainAll(rejected.toSet())
        if (pending.isEmpty()) pending.addAll(rejected.distinct())
        return pending.firstOrNull()
    }
}
