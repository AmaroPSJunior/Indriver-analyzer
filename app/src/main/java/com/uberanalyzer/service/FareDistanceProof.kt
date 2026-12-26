package com.uberanalyzer.service

/** Distance evidence supplied by a single card, not a guessed geocoded route. */
internal object FareDistanceProof {
    fun rate(price: Double, distances: List<Double>, hasStops: Boolean, explicitlyTotalTrip: Boolean): Double? {
        if (!price.isFinite() || price <= 0.0 || distances.size != 2 ||
            distances.any { !it.isFinite() || it <= 0.0 } ||
            (hasStops && !explicitlyTotalTrip)) return null
        val total = distances[0] + distances[1]
        return (price / total).takeIf { total.isFinite() && it.isFinite() && it > 0.0 }
    }
}
