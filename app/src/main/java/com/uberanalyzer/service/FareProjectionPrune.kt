package com.uberanalyzer.service

/** Removal-only partial evidence. Never adds or reorders, never treats a missing row as absent. */
internal object FareProjectionPrune {
    /** Immutable visual-only context of the fare examination. A successful
     * gesture deliberately invalidates its actionable accessibility snapshot. */
    data class Scope(val filterKey: String, val windowKey: String) {
        fun matches(filter: String?,window: String?) = filterKey==filter && windowKey==window
    }

    data class Proof(val identity: RideSelection.Identity, val rate: Double)

    fun isCurrent(captureAt: Long, generation: Long, latestAt: Long, latestGeneration: Long, now: Long): Boolean =
        captureAt > 0L && generation > 0L && now >= captureAt && now - captureAt <= 5000L &&
            (captureAt > latestAt || (captureAt == latestAt && generation > latestGeneration))

    fun <T> retain(previous: List<T>, proofs: List<Proof>, minimum: Double, protect: Boolean,
        protectRate: Double, identity: (T) -> RideSelection.Identity): List<T> {
        if (proofs.isEmpty() || !minimum.isFinite() || minimum <= 0.0 ||
            (protect && (!protectRate.isFinite() || protectRate <= 0.0))) return previous
        val limit = if (protect) minOf(minimum, protectRate) else minimum
        val previousKeys = previous.map(identity)
        val proofKeys = proofs.map { it.identity }
        val rejected = proofs.mapIndexedNotNull { index, proof ->
            if (RideSelection.findUnique(proof.identity, proofKeys) != index ||
                !AutoHidePolicy.isBelowThreshold(proof.rate, limit)) null
            else RideSelection.findUnique(proof.identity, previousKeys)
        }.toSet()
        return if (rejected.isEmpty()) previous else previous.filterIndexed { index, _ -> index !in rejected }
    }
}
