package com.uberanalyzer.service

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class RegionPoint(val latitude: Double, val longitude: Double) {
    internal fun isValid() = latitude in -90.0..90.0 && longitude in -180.0..180.0
}

enum class RegionMatch { INSIDE, OUTSIDE, UNVERIFIED }

/** Classifies offers by their endpoints only; it does not act on the source application. */
object RegionRadiusPolicy {
    const val DEFAULT_RADIUS_KM = 5.0
    private const val EARTH_RADIUS_KM = 6371.0088
    private val decimal = Regex("""(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)(?:[eE][+-]?[0-9]+)?""")

    fun parseRadiusKm(input: String): Double? {
        val trimmed = input.trim()
        if (!decimal.matches(trimmed)) return null
        return trimmed.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }

    /** A null endpoint represents a missing or insufficiently precise coordinate. */
    fun evaluate(
        center: RegionPoint,
        radiusKm: Double,
        pickup: RegionPoint?,
        dropoff: RegionPoint?
    ): RegionMatch {
        if (!radiusKm.isFinite() || radiusKm <= 0.0 || !center.isValid() ||
            pickup == null || !pickup.isValid() || dropoff == null || !dropoff.isValid()
        ) return RegionMatch.UNVERIFIED

        // Tolerate floating-point rounding at the inclusive boundary only.
        val limit = radiusKm + Math.ulp(radiusKm) * 8
        return if (distanceKm(center, pickup) <= limit && distanceKm(center, dropoff) <= limit) {
            RegionMatch.INSIDE
        } else {
            RegionMatch.OUTSIDE
        }
    }

    private fun distanceKm(a: RegionPoint, b: RegionPoint): Double {
        val startLat = Math.toRadians(a.latitude)
        val endLat = Math.toRadians(b.latitude)
        val dLat = sin((endLat - startLat) / 2)
        val difference = b.longitude - a.longitude
        val longitudeDelta = when {
            difference > 180.0 -> difference - 360.0
            difference < -180.0 -> difference + 360.0
            else -> difference
        }
        val dLon = sin(Math.toRadians(longitudeDelta) / 2)
        val haversine = dLat * dLat + cos(startLat) * cos(endLat) * dLon * dLon
        return 2 * EARTH_RADIUS_KM * asin(sqrt(haversine.coerceIn(0.0, 1.0)))
    }
}
