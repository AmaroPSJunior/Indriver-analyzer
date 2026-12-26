package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import kotlin.math.abs

/** A contiguous, individually evidenced prefix, independent of a clipped trailing card.
 * Never use this evidence to authorize address, region, manual or selection gestures. */
internal object FareDismissEvidence {
    fun verifiedPrefix(rides: List<InDriverRide>): List<InDriverRide> {
        val identities = rides.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
        val prefix = mutableListOf<InDriverRide>()
        for ((index, ride) in rides.take(3).withIndex()) {
            val y = ride.screenRowY ?: break
            val top = ride.screenPriceTop ?: break
            val bottom = ride.screenPriceBottom ?: break
            val left = ride.screenPriceLeft ?: break
            val right = ride.screenPriceRight ?: break
            if (ride.regionOriginalRowIndex != index || ride.screenListIndex != index ||
                !ride.regionIdentityUnique || !ride.farePositionVerified ||
                !RideCaptureRecovery.hasBothAddresses(ride) || !ride.price.isFinite() || ride.price <= 0.0 ||
                right <= left || bottom <= top || y !in top..bottom ||
                prefix.lastOrNull()?.let { prior -> prior.screenPriceBottom!! >= top || prior.screenRowY!! >= y } == true ||
                RideSelection.findUnique(identities[index], identities) != index) break
            // A partial card with the same fare and unknown or matching pickup might
            // be a duplicate of this offer. Never treat the unread address as distinct.
            val ambiguousPartial = rides.withIndex().any { (otherIndex, other) ->
                otherIndex != index && other.price.isFinite() && abs(other.price - ride.price) < 0.005 &&
                    !RideCaptureRecovery.hasBothAddresses(other) &&
                    (!RideAddressParser.isAddress(other.pickupAddress) || RideAddressParser.isApproximate(other.pickupAddress) ||
                        RideSelection.normalize(other.pickupAddress) == RideSelection.normalize(ride.pickupAddress))
            }
            if (ambiguousPartial) break
            prefix.add(ride)
        }
        return prefix
    }

    /** Explicit displayed rate, or the two-distance fallback, with conservative disagreement handling. */
    fun canDismiss(ride: InDriverRide, minimum: Double, protect: Boolean, protectRate: Double): Boolean {
        if (!ride.fareDismissRateKnown || !ride.farePositionVerified || !minimum.isFinite() || minimum <= 0.0 ||
            (protect && (!protectRate.isFinite() || protectRate <= 0.0))) return false
        val limit = if (protect) minOf(minimum, protectRate) else minimum
        fun rejected(rate: Double): Boolean = rate.isFinite() && rate > 0.0 && rate < limit
        val primary = ride.explicitRatePerKm ?: ride.corroboratingRatePerKm ?: return false
        if (!rejected(primary) || !rejected(ride.earningsPerKm)) return false
        // If independent evidence suggests this could be eligible, err on the side of retention.
        return ride.corroboratingRatePerKm?.let(::rejected) ?: true
    }
}
