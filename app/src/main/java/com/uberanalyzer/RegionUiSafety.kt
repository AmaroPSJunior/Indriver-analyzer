package com.uberanalyzer

import com.uberanalyzer.service.RegionPoint

internal object RegionUiSafety {
    fun usableActivationFix(ageMs: Long, accuracyMeters: Double?): Boolean =
        ageMs in 0..10_000L && accuracyMeters != null &&
            accuracyMeters.isFinite() && accuracyMeters in 0.0..50.0

    enum class CenterSource { SAVED, CURRENT_GPS, LAST_KNOWN, APPROXIMATE }
    data class MarkerFix(val point: RegionPoint, val timeMs: Long, val gps: Boolean, val approximate: Boolean, val requiresFinePermission: Boolean)
    data class RegionCenter(val point: RegionPoint, val source: CenterSource)

    fun recordMarker(
        lat: Double, lng: Double, timeMs: Long, accuracy: Double?, gps: Boolean, mock: Boolean, finePermission: Boolean
    ): MarkerFix? {
        if (mock || timeMs <= 0 || lat !in -90.0..90.0 || lng !in -180.0..180.0 ||
            (lat == 0.0 && lng == 0.0)) return null
        return MarkerFix(RegionPoint(lat, lng), timeMs, gps, !gps || !usableActivationFix(0, accuracy), gps || finePermission)
    }

    fun encodeLastMarker(fix: MarkerFix) =
        "${fix.point.latitude},${fix.point.longitude},${fix.timeMs},${fix.gps},${fix.approximate},${fix.requiresFinePermission}"

    fun decodeLastMarker(encoded: String?): MarkerFix? {
        val parts = encoded?.split(',') ?: return null
        if (parts.size != 6) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lng = parts[1].toDoubleOrNull() ?: return null
        val time = parts[2].toLongOrNull() ?: return null
        val gps = parts[3].toBooleanStrictOrNull() ?: return null
        val approximate = parts[4].toBooleanStrictOrNull() ?: return null
        val finePermission = parts[5].toBooleanStrictOrNull() ?: return null
        return recordMarker(lat, lng, time, if (approximate) null else 0.0, gps, mock = false, finePermission = finePermission)
    }

    fun pickRegionCenter(
        saved: RegionPoint?, recentGps: MarkerFix?, displayed: MarkerFix?, stored: MarkerFix?, fine: Boolean, coarse: Boolean
    ): RegionCenter? {
        if (saved != null) return RegionCenter(saved, CenterSource.SAVED)
        if (!fine && !coarse) return null
        if (fine && recentGps?.gps == true && !recentGps.approximate) return RegionCenter(recentGps.point, CenterSource.CURRENT_GPS)
        val last = sequenceOf(displayed, stored).filterNotNull().firstOrNull { fine || !it.requiresFinePermission } ?: return null
        return RegionCenter(last.point, if (last.approximate) CenterSource.APPROXIMATE else CenterSource.LAST_KNOWN)
    }

    fun matchesHouse(
        normalizedInput: String,
        normalizedStreet: String,
        normalizedNumber: String?,
        normalizedContext: List<String> = emptyList()
    ): Boolean {
        if (normalizedStreet.isBlank() || normalizedNumber.isNullOrBlank()) return false
        val house = "$normalizedStreet $normalizedNumber"
        if (normalizedInput == house) return true
        if (!normalizedInput.startsWith("$house ")) return false
        var remainder = normalizedInput.removePrefix("$house ")
        val names = normalizedContext.filter(String::isNotBlank).distinct().sortedByDescending(String::length)
        while (remainder.isNotEmpty()) {
            val match = names.firstOrNull { remainder == it || remainder.startsWith("$it ") }
                ?: return false
            remainder = remainder.removePrefix(match).trimStart()
        }
        return true
    }

    fun <T, Key> preferredCandidate(
        candidates: List<T>,
        identity: (T) -> Key,
        isVerified: (T) -> Boolean
    ): Pair<T, Boolean>? {
        val exact = candidates.filter(isVerified).distinctBy(identity).singleOrNull()
        return exact?.let { it to true } ?: candidates.firstOrNull()?.let { it to false }
    }
}
