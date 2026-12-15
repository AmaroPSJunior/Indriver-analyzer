package com.uberanalyzer

internal object RegionUiSafety {
    fun canEdit(ageMs: Long, accuracy: Double, speed: Double?, speedAccuracy: Double?): Boolean =
        ageMs in 0..10_000L && accuracy.isFinite() && accuracy in 0.0..50.0 &&
            speed != null && speed.isFinite() && speed >= 0.0 &&
            speedAccuracy != null && speedAccuracy.isFinite() && speedAccuracy >= 0.0 &&
            speed + speedAccuracy <= 0.5

    fun matchesHouse(normalizedInput: String, normalizedStreet: String, normalizedNumber: String?): Boolean =
        normalizedStreet.isNotBlank() && !normalizedNumber.isNullOrBlank() &&
            normalizedInput == "$normalizedStreet $normalizedNumber"
}
