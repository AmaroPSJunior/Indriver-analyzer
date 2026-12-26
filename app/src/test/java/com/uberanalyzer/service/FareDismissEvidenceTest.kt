package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import org.junit.Assert.*
import org.junit.Test

class FareDismissEvidenceTest {
    private fun row(index: Int, rate: Double, label: String = "row$index", fare: Double = 10.0 + index): InDriverRide =
        InDriverRide(id = label, price = fare, pickupAddress = "Rua Origem $index, 100",
            dropoffAddress = "Rua Destino $index, 200", earningsPerKm = rate,
            screenListIndex = index, regionOriginalRowIndex = index, screenRowY = 100 + index * 100,
            screenPriceLeft = 35, screenPriceRight = 95, screenPriceTop = 90 + index * 100,
            screenPriceBottom = 110 + index * 100, regionIdentityUnique = true,
            regionCaptureComplete = false, explicitRatePerKm = rate, corroboratingRatePerKm = rate,
            farePositionVerified = true, fareDismissRateKnown = true)

    @Test fun threeLowOffersRemainProvableWithFourthClippedAboveLimit() {
        val rows = listOf(row(0, 2.7), row(1, 3.2), row(2, 3.9),
            row(3, 4.6).copy(dropoffAddress = "", farePositionVerified = false))
        val prefix = FareDismissEvidence.verifiedPrefix(rows)
        assertEquals(rows.take(3), prefix)
        assertEquals(listOf(0, 1, 2), prefix.filter { FareDismissEvidence.canDismiss(it, 4.0, false, 0.0) }.map { it.screenListIndex })
        assertFalse(FareDismissEvidence.canDismiss(rows[3], 4.0, false, 0.0))
    }

    @Test fun partialDuplicateOrGapCannotAuthorizeTarget() {
        val first = row(0, 2.7)
        val ambiguous = row(3, 4.6, fare = first.price).copy(pickupAddress = first.pickupAddress, dropoffAddress = "")
        assertTrue(FareDismissEvidence.verifiedPrefix(listOf(first, row(1, 3.2), row(2, 3.9), ambiguous)).isEmpty())
        assertTrue(FareDismissEvidence.verifiedPrefix(listOf(first.copy(regionIdentityUnique = false), row(1, 3.2))).isEmpty())
        assertEquals(listOf(first), FareDismissEvidence.verifiedPrefix(listOf(first, row(1, 3.2).copy(regionOriginalRowIndex = 2), row(2, 3.9))))
        assertTrue(FareDismissEvidence.verifiedPrefix(listOf(first.copy(screenRowY = null), row(1, 3.2))).isEmpty())
        assertEquals(listOf(first), FareDismissEvidence.verifiedPrefix(listOf(first, row(1, 3.2).copy(screenPriceTop = 96, screenPriceBottom = 126, screenRowY = 110))))
    }

    @Test fun rateNeedsUniqueEvidenceAndEveryKnownRateMustBeBelowCurrentThresholds() {
        val cheap = row(0, 3.1)
        assertTrue(FareDismissEvidence.canDismiss(cheap, 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap, 3.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap, 4.0, true, 3.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap.copy(corroboratingRatePerKm = 4.5), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap.copy(fareDismissRateKnown = false), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(row(1, 4.2), 4.0, true, 4.0))
        assertTrue(FareDismissEvidence.canDismiss(cheap.copy(explicitRatePerKm = null), 4.0, false, 0.0))
    }
}
