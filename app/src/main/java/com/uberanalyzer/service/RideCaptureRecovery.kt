package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import kotlin.math.abs

internal object RideCaptureRecovery {
    fun hasBothAddresses(ride: InDriverRide): Boolean =
        RideAddressParser.isAddress(ride.pickupAddress) && !RideAddressParser.isApproximate(ride.pickupAddress) &&
            RideAddressParser.isAddress(ride.dropoffAddress) && !RideAddressParser.isApproximate(ride.dropoffAddress)

    /** Two independent readers must agree on identity, order and price geometry.
     * An empty/missing reader is not whole-queue evidence. */
    fun agrees(ocr: List<InDriverRide>, nodes: List<InDriverRide>): Boolean =
        RideVisualQueue.coherent(ocr, requireComplete=false) && RideVisualQueue.coherent(nodes, requireComplete=false) &&
            ocr.size == nodes.size && ocr.zip(nodes).all { (a,b) ->
                RideVisualQueue.key(a)==RideVisualQueue.key(b) && RideVisualQueue.samePosition(a,b)
            }

    fun compatibleSubset(subset: List<InDriverRide>, reference: List<InDriverRide>): Boolean =
        subset.all { row -> reference.count { compatible(row,it) } == 1 } &&
            reference.all { row -> subset.count { compatible(it,row) } <= 1 }

    private fun compatible(ocr: InDriverRide, node: InDriverRide): Boolean {
        if (!RideVisualQueue.samePosition(ocr,node) || abs(ocr.price-node.price)>=0.005) return false
        fun agreesIfKnown(a: String,b: String) = a.isBlank() || RideSelection.normalize(a)==RideSelection.normalize(b)
        return agreesIfKnown(ocr.pickupAddress,node.pickupAddress) && agreesIfKnown(ocr.dropoffAddress,node.dropoffAddress) &&
            (ocr.pickupAddress.isNotBlank() || ocr.dropoffAddress.isNotBlank())
    }

    fun resolve(
        ocr: List<InDriverRide>, positionedNodes: List<InDriverRide>, flatText: () -> List<InDriverRide>
    ): List<InDriverRide> {
        if (ocr.isEmpty()) return positionedNodes.ifEmpty(flatText)
        // Recover whole cards from a coherent positioned list, not merely a
        // missing address within OCR's already recognized cards. Geometry
        // matches rows even when OCR compressed an omitted middle index.
        if (positionedNodes.size > ocr.size && RideVisualQueue.coherent(positionedNodes) &&
            compatibleSubset(ocr, positionedNodes)) {
            // The caller marks this composition read-only; never use it as a
            // fresh actionable OCR snapshot. Preserve current node geometry.
            return positionedNodes.map { node ->
                val original = ocr.singleOrNull { compatible(it,node) }
                node.copy(passengerPhoto=original?.passengerPhoto?.ifEmpty { node.passengerPhoto } ?: node.passengerPhoto,
                    regionCaptureComplete=false, selectionPriceLabelVerified=false)
            }
        }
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
