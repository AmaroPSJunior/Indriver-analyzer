package com.uberanalyzer.service

/** Decide the entire visible batch, but allow only one removal per fresh scan. */
internal object AutoHidePolicy {
    fun rejectedPositions(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size): List<Int> {
        if (visibleRideCount <= 0 || !minimum.isFinite() || minimum <= 0.0) return emptyList()
        return earningsPerKm.take(3).mapIndexedNotNull { index, rate ->
            index.takeIf { rate.isFinite() && rate > 0.0 && rate < minimum }
        }
    }

    fun firstBelowMinimum(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size): Int? =
        rejectedPositions(earningsPerKm, minimum, visibleRideCount).firstOrNull()
}
