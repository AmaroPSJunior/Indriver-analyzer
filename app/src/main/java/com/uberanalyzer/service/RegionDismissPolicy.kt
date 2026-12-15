package com.uberanalyzer.service

internal object RegionDismissPolicy {
    data class Geometry(val center: RegionPoint, val radiusKm: Double)

    // UI keeps the exact configured radius; gestures require an additional 10 m
    // of clearance rather than acting on points just beyond the border.
    private const val GESTURE_MARGIN_KM = 0.010

    fun canDismiss(geometry: Geometry, pickup: RegionPoint?, dropoff: RegionPoint?): Boolean =
        RegionRadiusPolicy.evaluate(geometry.center, geometry.radiusKm + GESTURE_MARGIN_KM, pickup, dropoff) ==
            RegionMatch.OUTSIDE

    fun allowedByRate(protect: Boolean, rate: Double, threshold: Double): Boolean =
        !protect || (rate.isFinite() && rate > 0 && threshold.isFinite() && threshold > 0 && rate < threshold)

    class AttemptLedger<T> {
        private val blockedKeys = mutableSetOf<T>()
        private var blockedOrder: List<T>? = null
        private var lastObservedAt = 0L
        private var captureAt: Long = 0L

        fun mayAttempt(key: T, order: List<T>, nowCaptureAt: Long): Boolean {
            if (nowCaptureAt <= captureAt || nowCaptureAt < lastObservedAt) return false
            lastObservedAt = nowCaptureAt
            if (order == blockedOrder) return false
            blockedOrder = null
            blockedKeys.retainAll(order.toSet())
            return key !in blockedKeys
        }

        fun recordAttempt(key: T, order: List<T>, nowCaptureAt: Long) {
            blockedKeys.add(key)
            blockedOrder = order.toList()
            captureAt = nowCaptureAt
        }
    }
}
