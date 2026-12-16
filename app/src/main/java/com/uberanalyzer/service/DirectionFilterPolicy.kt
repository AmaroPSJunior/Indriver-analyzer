package com.uberanalyzer.service

import kotlin.math.*

internal data class DirectionPoint(val latitude: Double, val longitude: Double) {
    fun isValid() = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        (latitude != 0.0 || longitude != 0.0)
}

internal data class DirectionFix(val point: DirectionPoint, val accuracyMeters: Double, val capturedMs: Long)

internal enum class DirectionVerdict { TOWARD, ALTERNATIVE, AWAY, UNKNOWN }

internal data class DirectionRoadTimes(
    val directSeconds: Double, val viaSeconds: Double,
    val pickupToTargetSeconds: Double?, val dropoffToTargetSeconds: Double?
) {
    fun valid() = directSeconds.isFinite() && directSeconds > 0 && viaSeconds.isFinite() && viaSeconds > 0
    fun extraSeconds() = (viaSeconds - directSeconds).coerceAtLeast(0.0)
    fun tripProgressSeconds(): Double? {
        val pickup = pickupToTargetSeconds ?: return null
        val dropoff = dropoffToTargetSeconds ?: return null
        return (pickup - dropoff).takeIf { pickup.isFinite() && pickup >= 0 && dropoff.isFinite() && dropoff >= 0 }
    }
}

internal data class DirectionAssessment(
    val verdict: DirectionVerdict, val gainMeters: Double = 0.0, val road: DirectionRoadTimes? = null,
    val alternativeRank: Double = Double.POSITIVE_INFINITY
)

internal object DirectionFilterPolicy {
    private const val MAX_FIX_AGE_MS = 20_000L
    private const val MAX_FIX_ERROR_M = 250.0
    private const val MIN_MARGIN_M = 25.0
    private const val PIN_PREFIX = "map-pin:"

    fun usable(fix: DirectionFix?, nowMs: Long): Boolean =
        fix != null && fix.point.isValid() && fix.capturedMs > 0 &&
            nowMs - fix.capturedMs in 0..MAX_FIX_AGE_MS &&
            fix.accuracyMeters.isFinite() && fix.accuracyMeters in 0.0..MAX_FIX_ERROR_M

    fun evaluate(
        current: DirectionFix?, target: DirectionPoint?, pickup: DirectionPoint?,
        dropoff: DirectionPoint?, nowMs: Long
    ): DirectionVerdict = assess(current, target, pickup, dropoff, nowMs, null).verdict

    fun assess(
        current: DirectionFix?, target: DirectionPoint?, pickup: DirectionPoint?,
        dropoff: DirectionPoint?, nowMs: Long, roadTimes: DirectionRoadTimes?
    ): DirectionAssessment {
        if (current == null || !usable(current, nowMs) || target?.isValid() != true ||
            pickup?.isValid() != true || dropoff?.isValid() != true) return DirectionAssessment(DirectionVerdict.UNKNOWN)
        val base = distanceMeters(current.point, target)
        val remaining = distanceMeters(dropoff, target)
        val gain = base - remaining
        val pickupProgress = base - distanceMeters(pickup, target)
        val tripProgress = gain - pickupProgress
        val pickupDistance = distanceMeters(current.point, pickup)
        val margin = max(MIN_MARGIN_M, current.accuracyMeters)
        if (gain < -margin || tripProgress < -margin) return DirectionAssessment(DirectionVerdict.AWAY)
        if (gain <= margin || tripProgress <= margin) return DirectionAssessment(DirectionVerdict.UNKNOWN)
        // Geographic lower bounds only, not a predicted ETA. Guard outward pickup independently
        // from net progress so a far-away pickup cannot become strong just because dropoff is close.
        if (pickupDistance > (base * 0.55).coerceIn(1_400.0, 4_000.0) ||
            pickupProgress < -(base * 0.30).coerceIn(500.0, 2_000.0)) return DirectionAssessment(DirectionVerdict.AWAY)
        val road = roadTimes?.takeIf { it.valid() }
        val extra = road?.extraSeconds()
        val tripRoadProgress = road?.tripProgressSeconds()
        if (tripRoadProgress != null && tripRoadProgress < -60.0) return DirectionAssessment(DirectionVerdict.AWAY)
        if (road != null && extra != null && extra > min(720.0, max(360.0, road.directSeconds * 0.55))) {
            return DirectionAssessment(DirectionVerdict.AWAY)
        }
        val geographicExtra = (pickupDistance + distanceMeters(pickup, dropoff) + remaining - base).coerceAtLeast(0.0)
        val strong = gain >= max(250.0, base * 0.10) &&
            pickupDistance <= (base * 0.24).coerceIn(750.0, 2_200.0) &&
            pickupProgress >= -(base * 0.16).coerceIn(350.0, 900.0) &&
            (if (road != null && extra != null) tripRoadProgress != null && tripRoadProgress >= -30.0 &&
                extra <= min(300.0, max(120.0, road.directSeconds * 0.22))
            else geographicExtra <= max(400.0, base * 0.20))
        return if (strong) DirectionAssessment(DirectionVerdict.TOWARD, gain, road)
        else DirectionAssessment(DirectionVerdict.ALTERNATIVE, gain, road,
            extra ?: 1_000.0 + geographicExtra / 5.0)
    }

    fun closeEnoughForRoadProof(a: DirectionPoint, b: DirectionPoint) = distanceMeters(a, b) <= 75.0

    private fun distanceMeters(a: DirectionPoint, b: DirectionPoint): Double {
        val start = Math.toRadians(a.latitude)
        val end = Math.toRadians(b.latitude)
        val dLat = (end - start) / 2
        val dLon = Math.toRadians(b.longitude - a.longitude) / 2
        val h = sin(dLat).pow(2) + cos(start) * cos(end) * sin(dLon).pow(2)
        return 12_742_000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun pinKey(point: DirectionPoint): String? =
        if (point.isValid()) "$PIN_PREFIX${point.latitude},${point.longitude}" else null

    fun pointFromKey(value: String): DirectionPoint? {
        if (!value.startsWith(PIN_PREFIX)) return null
        val parts = value.removePrefix(PIN_PREFIX).split(',')
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        return DirectionPoint(lat, lon).takeIf { it.isValid() }
    }
}
