package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import kotlin.math.abs

internal object RideCaptureRecovery {
    fun hasBothAddresses(ride: InDriverRide): Boolean =
        RideAddressParser.isAddress(ride.pickupAddress) && !RideAddressParser.isApproximate(ride.pickupAddress) &&
            RideAddressParser.isAddress(ride.dropoffAddress) && !RideAddressParser.isApproximate(ride.dropoffAddress)

    fun resolve(
        ocr: List<InDriverRide>, positionedNodes: List<InDriverRide>, flatText: () -> List<InDriverRide>
    ): List<InDriverRide> {
        if (ocr.isEmpty()) return positionedNodes.ifEmpty(flatText)
        return ocr.map { partial ->
            if (hasBothAddresses(partial)) return@map partial
            val row = partial.screenRowY ?: return@map partial
            val height = (partial.screenPriceBottom ?: row) - (partial.screenPriceTop ?: row)
            val tolerance = (height / 2).coerceIn(4, 24)
            val matchingNodes = positionedNodes.filter { node ->
                node.screenRowY?.let { abs(it - row) <= tolerance } == true &&
                    partial.price.isFinite() && partial.price > 0.0 &&
                    abs(node.price - partial.price) < 0.005
            }
            val node = matchingNodes.singleOrNull()?.takeIf(::hasBothAddresses) ?: return@map partial
            val samePickup = RideAddressParser.isAddress(partial.pickupAddress) &&
                RideSelection.normalize(partial.pickupAddress) == RideSelection.normalize(node.pickupAddress)
            val sameDropoff = RideAddressParser.isAddress(partial.dropoffAddress) &&
                RideSelection.normalize(partial.dropoffAddress) == RideSelection.normalize(node.dropoffAddress)
            if (samePickup && partial.dropoffAddress.isBlank() || sameDropoff && partial.pickupAddress.isBlank()) {
                // A recovered field is useful for displaying the offer, never for tapping or dismissing it.
                partial.copy(
                    pickupAddress = partial.pickupAddress.ifBlank { node.pickupAddress },
                    dropoffAddress = partial.dropoffAddress.ifBlank { node.dropoffAddress },
                    screenRowY = null
                )
            } else partial
        }
    }
}
