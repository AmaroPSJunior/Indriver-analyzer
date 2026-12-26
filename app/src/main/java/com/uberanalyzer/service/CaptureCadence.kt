package com.uberanalyzer.service

/** Bound the read cadence while an exclusion filter is active. Timing alone never authorizes a gesture. */
internal object CaptureCadence {
    const val ACTIVE_INTERVAL_MS = 850L
    const val BACKGROUND_INTERVAL_MS = 1500L
    const val POST_GESTURE_SETTLE_MS = 650L

    /** Async address/region proof needs a longer stable capture interval. */
    fun fast(valueEnabled: Boolean, asyncProofEnabled: Boolean, awaitingProgress: Boolean, staleCount: Int): Boolean =
        staleCount < 2 && (awaitingProgress || (valueEnabled && !asyncProofEnabled))

    fun afterCommit(staleCount: Int, hasRides: Boolean, confirmedEmpty: Boolean): Int =
        if (hasRides || confirmedEmpty) 0 else staleCount

    fun interval(activeFilter: Boolean): Long =
        if (activeFilter) ACTIVE_INTERVAL_MS else BACKGROUND_INTERVAL_MS

    fun nextDelay(now: Long, lastScan: Long, settleUntil: Long, activeFilter: Boolean): Long =
        (maxOf(lastScan + interval(activeFilter), settleUntil) - now).coerceAtLeast(0L)
}
