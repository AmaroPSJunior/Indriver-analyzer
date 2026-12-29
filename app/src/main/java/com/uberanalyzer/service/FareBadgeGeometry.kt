package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideCardLayout
import com.uberanalyzer.parser.RideParser
import kotlin.math.abs

/** Extra evidence for the direct path: a container description or a badge on
 * another card cannot authorize a gesture without the normal capture recovery. */
internal object FareBadgeGeometry {
    private fun compact(line: RideCardLayout.Line, windowHeight: Int): Boolean =
        line.right > line.left && line.bottom - line.top in 1..(windowHeight / 12).coerceAtLeast(1)

    fun compactPrice(ride: InDriverRide, lines: List<RideCardLayout.Line>, windowHeight: Int): RideCardLayout.Line? =
        lines.singleOrNull { line ->
            line.left == ride.screenPriceLeft && line.top == ride.screenPriceTop &&
                line.right == ride.screenPriceRight && line.bottom == ride.screenPriceBottom &&
                compact(line, windowHeight) &&
                RideParser.directFareLabel(line.text)?.price?.let { abs(it - ride.price) < 0.005 } == true
        }

    fun proves(ride: InDriverRide, lines: List<RideCardLayout.Line>, windowHeight: Int): Boolean {
        val rate = FareDismissEvidence.knownRate(ride) ?: return false
        val price = compactPrice(ride, lines, windowHeight) ?: return false
        val rates = lines.mapNotNull { line ->
            val label = RideParser.directFareLabel(line.text) ?: return@mapNotNull null
            val displayedRate = label.rate ?: return@mapNotNull null
            if (!compact(line, windowHeight)) return@mapNotNull null
            if (line == price) return@mapNotNull displayedRate
            // A separate badge belongs to the same fare row only when adjacent.
            if (label.price != null) return@mapNotNull null
            val smallerHeight = minOf(line.bottom - line.top, price.bottom - price.top)
            val overlap = minOf(line.bottom, price.bottom) - maxOf(line.top, price.top)
            val gap = maxOf(line.left - price.right, price.left - line.right)
            displayedRate.takeIf { overlap * 2 >= smallerHeight &&
                gap in 0..(price.bottom - price.top) * 4 }
        }
        return rates.singleOrNull() == rate
    }
}
