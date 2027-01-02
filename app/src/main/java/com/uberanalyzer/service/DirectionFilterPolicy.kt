package com.uberanalyzer.service

import kotlin.math.*

internal data class DirectionPoint(val latitude: Double, val longitude: Double) {
    fun isValid() = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        (latitude != 0.0 || longitude != 0.0)
}

internal data class DirectionFix(val point: DirectionPoint, val accuracyMeters: Double, val capturedMs: Long)

internal enum class DirectionVerdict { TOWARD, AWAY, UNKNOWN }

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
    ): DirectionVerdict {
        if (current == null || !usable(current, nowMs) || target?.isValid() != true ||
            pickup?.isValid() != true || dropoff?.isValid() != true) return DirectionVerdict.UNKNOWN
        val gain = distanceMeters(current.point, target) - distanceMeters(dropoff, target)
        val margin = max(MIN_MARGIN_M, current.accuracyMeters)
        return when {
            gain > margin -> DirectionVerdict.TOWARD
            gain < -margin -> DirectionVerdict.AWAY
            else -> DirectionVerdict.UNKNOWN
        }
    }

    fun definitive(verdict: DirectionVerdict):Boolean=verdict!=DirectionVerdict.UNKNOWN
    fun <K> hasUnresolved(candidates:List<K>,evaluated:List<K>):Boolean =
        candidates.any{it !in evaluated}

    fun canDismiss(verdict: DirectionVerdict, protected: Boolean) =
        verdict == DirectionVerdict.AWAY && !protected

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
