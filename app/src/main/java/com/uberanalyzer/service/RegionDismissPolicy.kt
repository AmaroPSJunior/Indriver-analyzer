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

    data class PositionedKey<T>(val key: T, val y: Int)

    class AttemptLedger<T> {
        private data class Attempt<T>(val key: T, val y: Int, val tolerancePx: Int, val capturedAt: Long)
        private var attempt: Attempt<T>? = null
        private var lastObservedAt = 0L
        val awaitingProgress: Boolean get() = attempt != null

        fun observeProgress(rows: List<PositionedKey<T>>?, nowCaptureAt: Long): Boolean {
            val pending = attempt ?: return true
            if (nowCaptureAt <= pending.capturedAt || nowCaptureAt < lastObservedAt) return false
            lastObservedAt = nowCaptureAt
            if (rows == null || rows.any { it.key == pending.key }) return false
            // Failing to recognize the card does not move the following row.
            // Require a different offer to physically occupy the old slot.
            if (rows.none { kotlin.math.abs(it.y.toLong() - pending.y) <= pending.tolerancePx }) return false
            attempt = null
            return true
        }

        fun recordAttempt(key: T, originalY: Int, tolerancePx: Int, nowCaptureAt: Long) {
            attempt = Attempt(key, originalY, tolerancePx, nowCaptureAt)
        }
    }
}
