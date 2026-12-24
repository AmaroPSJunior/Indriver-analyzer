package com.uberanalyzer.service

/** Evaluate all three visible positions together; gestures require fresh screen evidence. */
internal object AutoHidePolicy {
    fun firstBelowMinimum(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size): Int? =
        allBelowMinimum(earningsPerKm, minimum, visibleRideCount).lastOrNull()

    fun allBelowMinimum(earningsPerKm: List<Double>, minimum: Double, visibleRideCount: Int = earningsPerKm.size): List<Int> {
        if (visibleRideCount <= 0 || !minimum.isFinite() || minimum <= 0.0) return emptyList()
        return earningsPerKm.take(3).indices.filter { index ->
            val rate = earningsPerKm[index]
            rate.isFinite() && rate > 0.0 && rate < minimum
        }.reversed() // Bottom first keeps the other captured rows in place.
    }
}
