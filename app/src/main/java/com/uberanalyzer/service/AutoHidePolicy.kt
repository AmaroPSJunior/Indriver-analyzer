package com.uberanalyzer.service

/** Decide the entire visible batch, but allow only one removal per fresh scan. */
internal object AutoHidePolicy {
    /** The app serializes/displays R$/km to two decimal places; a displayed equality is eligible. */
    fun isBelowThreshold(rate: Double, minimum: Double): Boolean =
        rate.isFinite() && rate > 0.0 && minimum.isFinite() && minimum > 0.0 &&
            String.format(java.util.Locale.US, "%.2f", rate).toDouble() <
                String.format(java.util.Locale.US, "%.2f", minimum).toDouble()

    fun rejectedPositions(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size,
        maxPositions: Int = 3): List<Int> {
        if (visibleRideCount <= 0 || !minimum.isFinite() || minimum <= 0.0) return emptyList()
        return earningsPerKm.take(maxPositions.coerceIn(1, 4)).mapIndexedNotNull { index, rate ->
            index.takeIf { isBelowThreshold(rate, minimum) }
        }
    }

    fun firstBelowMinimum(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size): Int? =
        rejectedPositions(earningsPerKm, minimum, visibleRideCount).firstOrNull()
}
