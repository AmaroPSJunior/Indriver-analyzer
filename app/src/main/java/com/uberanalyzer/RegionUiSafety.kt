package com.uberanalyzer

internal object RegionUiSafety {
    fun usableActivationFix(ageMs: Long, accuracyMeters: Double?): Boolean =
        ageMs in 0..10_000L && accuracyMeters != null &&
            accuracyMeters.isFinite() && accuracyMeters in 0.0..50.0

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
