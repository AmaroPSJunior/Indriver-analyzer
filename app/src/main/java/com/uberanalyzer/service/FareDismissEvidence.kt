package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import kotlin.math.abs

/** Individual complete fare identities within a structurally verified visible prefix.
 * Never use this evidence to authorize address, region, manual or selection gestures. */
internal object FareDismissEvidence {
    fun identity(ride: InDriverRide) = RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price)

    fun verifiedRows(rides: List<InDriverRide>): List<InDriverRide> {
        val identities = rides.map(::identity)
        val result = mutableListOf<InDriverRide>()
        var previousBottom: Int? = null
        var previousY: Int? = null
        val limit = if (rides.size >= 4 && rides.all { it.regionCaptureComplete }) 4 else 3
        for ((index, ride) in rides.take(limit).withIndex()) {
            val y = ride.screenRowY ?: break
            val top = ride.screenPriceTop ?: break
            val bottom = ride.screenPriceBottom ?: break
            val left = ride.screenPriceLeft ?: break
            val right = ride.screenPriceRight ?: break
            // Missing/removed clusters or overlapping fare geometry invalidate later slots.
            if (ride.regionOriginalRowIndex != index || ride.screenListIndex != index ||
                !ride.farePositionVerified || !ride.price.isFinite() || ride.price <= 0.0 ||
                right <= left || bottom <= top || y !in top..bottom ||
                previousBottom?.let { it >= top } == true || previousY?.let { it >= y } == true) break
            previousBottom = bottom
            previousY = y
            // An unrelated unread address must not delay another independently proven row.
            if (!ride.regionIdentityUnique || !RideCaptureRecovery.hasBothAddresses(ride) ||
                RideSelection.findUnique(identities[index], identities) != index) continue
            // A partial card with the same fare and unknown or matching pickup might
            // be a duplicate of this offer. Never treat unread addresses as distinct.
            val ambiguousPartial = rides.withIndex().any { (otherIndex, other) ->
                otherIndex != index && other.price.isFinite() && abs(other.price - ride.price) < 0.005 &&
                    !RideCaptureRecovery.hasBothAddresses(other) &&
                    (!RideAddressParser.isAddress(other.pickupAddress) || RideAddressParser.isApproximate(other.pickupAddress) ||
                        RideSelection.normalize(other.pickupAddress) == RideSelection.normalize(ride.pickupAddress))
            }
            if (!ambiguousPartial) result.add(ride)
        }
        return result
    }

    /** For absence-only progress proofs, require a complete contiguous identity prefix. */
    fun completePrefix(rows: List<InDriverRide>): List<InDriverRide> =
        rows.withIndex().takeWhile { (index, row) -> row.regionOriginalRowIndex == index }.map { it.value }

    /** Only the original card's uniquely recognized R$/km badge is authoritative.
     * Calculated display values and missing or ambiguous badges never authorize this filter. */
    fun knownRate(ride: InDriverRide): Double? =
        if (!ride.fareDismissRateKnown) null else
            ride.explicitRatePerKm?.takeIf { it.isFinite() && it > 0.0 }

    /** Re-read the same badge, never a calculated distance rate. */
    fun sameRateEvidence(first: InDriverRide, second: InDriverRide): Boolean {
        val firstRate = knownRate(first) ?: return false
        return firstRate == knownRate(second)
    }

    fun rejectedRows(rides: List<InDriverRide>, minimum: Double, protect: Boolean, protectRate: Double): List<InDriverRide> =
        verifiedRows(rides).filter { canDismiss(it, minimum, protect, protectRate) }

    /** Direct actions require an unchanged current screen, not the ordinary OCR grace period. */
    fun freshForDirectAction(observedAt: Long, now: Long, invalidatedAt: Long,
        observedEpoch: Long, currentEpoch: Long, observedRevision: Long, currentRevision: Long): Boolean =
        observedAt > 0L && now >= observedAt && now - observedAt <= 750L &&
            invalidatedAt <= observedAt && observedEpoch == currentEpoch && observedRevision == currentRevision

    fun canDismiss(ride: InDriverRide, minimum: Double, protect: Boolean, protectRate: Double): Boolean {
        if (!ride.farePositionVerified || !minimum.isFinite() || minimum <= 0.0 ||
            (protect && (!protectRate.isFinite() || protectRate <= 0.0))) return false
        val rate = knownRate(ride) ?: return false
        val limit = if (protect) minOf(minimum, protectRate) else minimum
        return AutoHidePolicy.isBelowThreshold(rate, limit)
    }

    /** Match the original queued identity again; the previous screen index is never retained. */
    fun findRejected(identity: RideSelection.Identity, rides: List<InDriverRide>,
        minimum: Double, protect: Boolean, protectRate: Double): InDriverRide? {
        val index = RideSelection.findUnique(identity, rides.map { this.identity(it) }) ?: return null
        val row = rides.getOrNull(index) ?: return null
        return row.takeIf { candidate -> verifiedRows(rides).any { it === candidate } &&
            canDismiss(candidate, minimum, protect, protectRate) }
    }
}
