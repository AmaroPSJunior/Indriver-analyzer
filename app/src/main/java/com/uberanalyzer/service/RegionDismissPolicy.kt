package com.uberanalyzer.service

internal object RegionDismissPolicy {
    data class Geometry(val center: RegionPoint, val radiusKm: Double)

    // UI keeps the exact configured radius; gestures require an additional 10 m
    // of clearance rather than acting on points just beyond the border.
    private const val GESTURE_MARGIN_KM = 0.010

    fun canDismiss(geometry: Geometry, pickup: RegionPoint?, dropoff: RegionPoint?): Boolean =
        RegionRadiusPolicy.evaluate(geometry.center, geometry.radiusKm + GESTURE_MARGIN_KM, pickup, dropoff) ==
            RegionMatch.OUTSIDE

    fun allowedByRate(
        protect: Boolean,
        explicit: Double?,
        corroborating: Double?,
        threshold: Double
    ): Boolean {
        if (!protect) return true
        if (explicit == null || !explicit.isFinite() || explicit <= 0 || !threshold.isFinite() ||
            threshold <= 0 || explicit >= threshold) return false
        if (corroborating == null) return true
        val tolerance = maxOf(0.05, explicit * 0.03)
        return corroborating.isFinite() && corroborating > 0 && corroborating < threshold &&
            kotlin.math.abs(explicit - corroborating) <= tolerance
    }

    class AttemptLedger<T> {
        private var blockedKey: T? = null
        private var captureAt: Long = 0L
        private var lastObservedAt: Long = 0L

        fun mayAttempt(order: List<T>?, nowCaptureAt: Long): Boolean {
            if (nowCaptureAt <= captureAt || nowCaptureAt < lastObservedAt) return false
            lastObservedAt = nowCaptureAt
            val previous = blockedKey ?: return true
            // A partial capture or reorder does not prove the swiped card left.
            if (order == null || previous in order) return false
            blockedKey = null
            return true
        }

        fun recordAttempt(key: T, nowCaptureAt: Long) {
            blockedKey = key
            captureAt = nowCaptureAt
        }
    }
}
