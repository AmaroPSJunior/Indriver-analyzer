package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class RegionDismissPolicyTest {
    private val center = RegionPoint(0.0, 0.0)
    private val region = RegionDismissPolicy.Geometry(center, 5.0)
    private val inside = RegionPoint(0.0, 0.01)
    private val outside = RegionPoint(0.0, 0.1)
    private val borderline = RegionPoint(0.0, 5.005 / 111.19508023)

    @Test fun requireBothExactEndpointsAndOneClearlyOutside() {
        assertTrue(RegionDismissPolicy.canDismiss(region, inside, outside))
        assertTrue(RegionDismissPolicy.canDismiss(region, outside, inside))
        assertFalse(RegionDismissPolicy.canDismiss(region, inside, center))
        assertFalse(RegionDismissPolicy.canDismiss(region, inside, borderline))
        assertFalse(RegionDismissPolicy.canDismiss(region, null, outside))
    }

    @Test fun protectionRevalidationFailsClosedForHighOrUnknownRate() {
        assertFalse(RegionDismissPolicy.allowedByRate(true, 4.0, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 5.0, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, Double.NaN, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 0.0, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 2.0, Double.NaN))
        assertTrue(RegionDismissPolicy.allowedByRate(true, 2.0, 4.0))
        assertTrue(RegionDismissPolicy.allowedByRate(false, Double.NaN, 4.0))
    }

    @Test fun holdAfterSuccessOrFailureUntilFreshListAdvancesAndTargetDisappears() {
        val ledger = RegionDismissPolicy.AttemptLedger<String>()
        assertTrue(ledger.mayAttempt("A", listOf("A", "B"), 1000))
        ledger.recordAttempt("A", listOf("A", "B"), 1000)
        assertFalse(ledger.mayAttempt("B", listOf("A", "B"), 3000))
        assertFalse(ledger.mayAttempt("A", listOf("B", "A"), 3000))
        assertFalse(ledger.mayAttempt("B", listOf("B"), 1000))
        assertTrue(ledger.mayAttempt("B", listOf("B"), 3000))
        assertTrue(ledger.mayAttempt("A", listOf("A", "B"), 5000))
    }

    @Test fun anotherAttemptDoesNotUnlockAStillVisibleCancelledTarget() {
        val ledger = RegionDismissPolicy.AttemptLedger<String>()
        ledger.recordAttempt("A", listOf("A", "B"), 1000)
        assertTrue(ledger.mayAttempt("B", listOf("B", "A"), 2000))
        ledger.recordAttempt("B", listOf("B", "A"), 2000)
        assertFalse(ledger.mayAttempt("A", listOf("A"), 3000))
        assertTrue(ledger.mayAttempt("C", listOf("C"), 4000))
        assertTrue(ledger.mayAttempt("A", listOf("C", "A"), 5000))
    }
}
