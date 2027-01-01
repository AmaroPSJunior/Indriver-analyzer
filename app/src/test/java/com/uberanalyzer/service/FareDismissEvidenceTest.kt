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
        val prefix = FareDismissEvidence.verifiedRows(rows)
        assertEquals(rows.take(3), prefix)
        assertEquals(listOf(0, 1, 2), prefix.filter { FareDismissEvidence.canDismiss(it, 4.0, false, 0.0) }.map { it.screenListIndex })
        assertFalse(FareDismissEvidence.canDismiss(rows[3], 4.0, false, 0.0))
    }

    @Test fun partialDuplicateOrGapCannotAuthorizeTarget() {
        val first = row(0, 2.7)
        val ambiguous = row(3, 4.6, fare = first.price).copy(pickupAddress = first.pickupAddress, dropoffAddress = "")
        assertEquals(listOf(1, 2), FareDismissEvidence.verifiedRows(listOf(first, row(1, 3.2), row(2, 3.9), ambiguous)).map { it.screenListIndex })
        assertEquals(listOf(1), FareDismissEvidence.verifiedRows(listOf(first.copy(regionIdentityUnique = false), row(1, 3.2))).map { it.screenListIndex })
        assertEquals(listOf(first), FareDismissEvidence.verifiedRows(listOf(first, row(1, 3.2).copy(regionOriginalRowIndex = 2), row(2, 3.9))))
        assertTrue(FareDismissEvidence.verifiedRows(listOf(first.copy(screenRowY = null), row(1, 3.2))).isEmpty())
        assertEquals(listOf(first), FareDismissEvidence.verifiedRows(listOf(first, row(1, 3.2).copy(screenPriceTop = 96, screenPriceBottom = 126, screenRowY = 110))))
    }

    @Test fun onlyAuthoritativeBadgeMayRejectBelowCurrentThresholds() {
        val cheap = row(0, 3.1)
        assertTrue(FareDismissEvidence.canDismiss(cheap, 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap, 3.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap, 4.0, true, 3.0))
        assertTrue(FareDismissEvidence.canDismiss(cheap.copy(corroboratingRatePerKm = 4.5), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap.copy(fareDismissRateKnown = false), 4.0, false, 0.0))
        assertTrue(FareDismissEvidence.canDismiss(cheap.copy(corroboratingRatePerKm = null), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap.copy(explicitRatePerKm = null, corroboratingRatePerKm = null), 4.0, false, 0.0))
        assertTrue(FareDismissEvidence.canDismiss(cheap.copy(corroboratingRatePerKm = 3.6), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(row(1, 4.2).copy(corroboratingRatePerKm = 2.7), 4.0, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(row(1, 4.2), 4.0, true, 4.0))
        assertFalse(FareDismissEvidence.canDismiss(cheap.copy(explicitRatePerKm = null), 4.0, false, 0.0))
    }

    @Test fun visualRateClassificationRetainsUncertainRatesButDoesNotRequireGestureGeometry() {
        val reliable = row(0, 3.1).copy(farePositionVerified = false, screenRowY = null)
        val uncertain = row(1, 2.0).copy(fareDismissRateKnown = false)
        val protected = row(2, 4.2).copy(corroboratingRatePerKm = 2.0)
        val rates = listOf(reliable, uncertain, protected).map {
            FareDismissEvidence.knownRate(it) ?: Double.POSITIVE_INFINITY
        }
        assertEquals(listOf(0), AutoHidePolicy.rejectedPositions(rates, 4.0))
        assertFalse(FareDismissEvidence.canDismiss(reliable, 4.0, false, 0.0))
        assertNull(FareDismissEvidence.knownRate(uncertain))
        assertFalse(FareDismissEvidence.canDismiss(uncertain, 4.0, false, 0.0))
        assertEquals(4.2, FareDismissEvidence.knownRate(protected)!!, 0.0)
    }

    @Test fun corroborationPrefersIndependentBadgeReadsAndFailsClosedOnAmbiguity() {
        val badge = row(0, 3.1)
        assertTrue(FareDismissEvidence.sameRateEvidence(badge, badge.copy(corroboratingRatePerKm = 4.5)))
        assertFalse(FareDismissEvidence.sameRateEvidence(badge, badge.copy(explicitRatePerKm = 3.2)))
        assertFalse(FareDismissEvidence.sameRateEvidence(badge, badge.copy(fareDismissRateKnown = false)))
        val fallback = badge.copy(explicitRatePerKm = null)
        assertFalse(FareDismissEvidence.sameRateEvidence(badge, fallback))
        assertFalse(FareDismissEvidence.sameRateEvidence(fallback, fallback))
        assertFalse(FareDismissEvidence.sameRateEvidence(fallback, fallback.copy(corroboratingRatePerKm = 3.2)))
    }

    @Test fun independentCandidateDoesNotWaitForUnrelatedAddressOrRate() {
        val partial = row(0, 3.0).copy(dropoffAddress = "")
        val cheap = row(1, 2.1)
        val unknown = row(2, 0.0).copy(fareDismissRateKnown = false)
        val verified = FareDismissEvidence.verifiedRows(listOf(partial, cheap, unknown))
        assertEquals(listOf(1, 2), verified.map { it.screenListIndex })
        assertEquals(listOf(cheap), verified.filter { FareDismissEvidence.canDismiss(it, 4.0, false, 0.0) })
        assertTrue(FareDismissEvidence.completePrefix(verified).isEmpty())
    }

    @Test fun fourthMayEnterBatchOnlyWhenCaptureAndFourthAreProven() {
        val full = (0..3).map { row(it, if (it == 1) 4.2 else 3.1).copy(regionCaptureComplete = true) }
        assertEquals(listOf(0, 2, 3), FareDismissEvidence.verifiedRows(full).filter {
            FareDismissEvidence.canDismiss(it, 4.0, false, 0.0)
        }.map { it.screenListIndex })
        assertEquals(listOf(0, 1, 2), FareDismissEvidence.verifiedRows(full.dropLast(1) +
            full.last().copy(dropoffAddress = "")).map { it.screenListIndex })
        assertEquals(listOf(0, 1, 2), FareDismissEvidence.verifiedRows(full.map { it.copy(regionCaptureComplete = false) }).map { it.screenListIndex })
    }

    @Test fun queuedIdentityFollowsNewSlotAndNeverDismissesEligibleReplacement() {
        val low = row(0, 2.0)
        val valid = row(1, 4.5)
        val shifted = low.copy(regionOriginalRowIndex = 1, screenListIndex = 1,
            screenRowY = 200, screenPriceTop = 190, screenPriceBottom = 210)
        val replacement = valid.copy(regionOriginalRowIndex = 0, screenListIndex = 0,
            screenRowY = 100, screenPriceTop = 90, screenPriceBottom = 110)
        assertSame(shifted, FareDismissEvidence.findRejected(FareDismissEvidence.identity(low), listOf(replacement, shifted), 4.0, false, 0.0))
        assertNull(FareDismissEvidence.findRejected(FareDismissEvidence.identity(low), listOf(replacement), 4.0, false, 0.0))
        assertNull(FareDismissEvidence.findRejected(FareDismissEvidence.identity(low), listOf(replacement, shifted), 2.0, false, 0.0))
    }

    @Test fun displayedEqualityAndHighRateAreNeverDismissed() {
        for (rate in listOf(2.5, 2.499999, 2.500001, 4.0, 4.2)) {
            assertFalse(FareDismissEvidence.canDismiss(row(0, rate), 2.5, false, 0.0))
        }
        assertTrue(FareDismissEvidence.canDismiss(row(0, 2.49), 2.5, false, 0.0))
        assertFalse(FareDismissEvidence.canDismiss(row(0, 4.0), 4.0, false, 0.0))
    }

    @Test fun directCandidatesUseOnlyExplicitBadgeAndIndependentCurrentRow() {
        val unknown = row(0, 2.0).copy(explicitRatePerKm = null)
        val cheap = row(1, 2.49).copy(corroboratingRatePerKm = 9.0)
        val equal = row(2, 2.5)
        val clipped = row(3, 1.0).copy(dropoffAddress = "", farePositionVerified = false)
        val rows = listOf(unknown, cheap, equal, clipped)
        assertEquals(listOf(cheap), FareDismissEvidence.rejectedRows(rows, 2.5, false, 0.0))
        assertTrue(FareDismissEvidence.rejectedRows(rows, 2.49, false, 0.0).isEmpty())
        assertTrue(FareDismissEvidence.rejectedRows(rows, 2.5, true, 2.0).isEmpty())
    }

    @Test fun directEvidenceMustBeUnchangedAndTimely() {
        assertTrue(FareDismissEvidence.freshForDirectAction(1000, 1100, 1000, 7, 7, 12, 12))
        assertFalse(FareDismissEvidence.freshForDirectAction(1000, 1751, 1000, 7, 7, 12, 12))
        assertFalse(FareDismissEvidence.freshForDirectAction(1000, 1100, 1001, 7, 7, 12, 12))
        assertFalse(FareDismissEvidence.freshForDirectAction(1000, 1100, 1000, 7, 8, 12, 12))
        assertFalse(FareDismissEvidence.freshForDirectAction(1000, 1100, 1000, 7, 7, 12, 13))
    }

    @Test fun overlayStablePrefixSurvivesClippedReplacementUntilEnrichment() {
        val a = row(0, 3.5)
        val b = row(1, 4.2)
        val c = row(2, 3.8)
        val replacement = row(2, 4.8, label = "replacement", fare = 25.0)
            .copy(dropoffAddress = "", farePositionVerified = false)
        val ledger = com.uberanalyzer.overlay.BorderProjectionLedger()
        val scope = com.uberanalyzer.overlay.BorderProjectionLedger.Scope(7,
            com.uberanalyzer.overlay.BorderProjectionLedger.Box(0, 0, 400, 700), "no-filters")
        fun evidence(ride: InDriverRide, slot: Int) = com.uberanalyzer.overlay.BorderProjectionLedger.Evidence(
            com.uberanalyzer.overlay.BorderProjectionLedger.Identity(
                RideSelection.normalize(ride.pickupAddress), RideSelection.normalize(ride.dropoffAddress),
                kotlin.math.round(ride.price * 100).toLong()), ride.regionOriginalRowIndex, slot,
            com.uberanalyzer.overlay.BorderProjectionLedger.Box(ride.screenPriceLeft!!,
                ride.screenPriceTop!!, ride.screenPriceRight!!, ride.screenPriceBottom!!))
        ledger.replace(scope, listOf(a,b,c).mapIndexed { i,r -> evidence(r,i) }, 1000, 1050)
        val observed = listOf(a,b,replacement)
        val prefix = FareDismissEvidence.completePrefix(FareDismissEvidence.verifiedRows(observed))
        assertEquals(listOf(a,b), prefix)
        val eligible = CapturePreviewPolicy.valueEligible(prefix, false, 3.0, false, 0.0)
        assertEquals(listOf(a,b), eligible)
        val survivors = ledger.retain(scope, eligible.mapIndexed { i,r -> evidence(r,i) }, 3000, 3050)
        assertEquals(listOf(0,1), survivors.markers.map { it.slot })
        assertEquals(listOf(evidence(a,0).identity,evidence(b,1).identity),
            ledger.expire(5501).markers.map { it.evidence.identity })
    }
}
