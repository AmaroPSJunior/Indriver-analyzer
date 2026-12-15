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

    @Test fun protectionRevalidationRequiresExplicitRateAndPreservesDiscordantSignals() {
        assertFalse(RegionDismissPolicy.allowedByRate(true, 4.0, null, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 5.0, null, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, null, 2.0, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, Double.NaN, null, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 0.0, null, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 2.0, null, Double.NaN))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 2.0, 3.10, 4.0))
        assertFalse(RegionDismissPolicy.allowedByRate(true, 3.99, 4.0, 4.0))
        assertTrue(RegionDismissPolicy.allowedByRate(true, 2.0, 2.03, 4.0))
        assertTrue(RegionDismissPolicy.allowedByRate(true, 2.0, null, 4.0))
        assertTrue(RegionDismissPolicy.allowedByRate(false, null, null, 4.0))
    }

    @Test fun holdAfterSuccessOrFailureUntilCompleteFreshListProvesTargetDisappeared() {
        val ledger = RegionDismissPolicy.AttemptLedger<String>()
        assertTrue(ledger.mayAttempt(null, 1000))
        ledger.recordAttempt("A", 1000)
        assertFalse(ledger.mayAttempt(listOf("A", "B"), 2000))
        assertFalse(ledger.mayAttempt(listOf("B", "A"), 3000))
        assertFalse(ledger.mayAttempt(null, 4000))
        assertFalse(ledger.mayAttempt(listOf("B"), 1000))
        assertFalse(ledger.mayAttempt(listOf("B"), 3500))
        assertTrue(ledger.mayAttempt(listOf("B"), 5000))
        ledger.recordAttempt("B", 5000)
        assertFalse(ledger.mayAttempt(listOf("B", "C"), 6000))
        assertTrue(ledger.mayAttempt(listOf("A", "C"), 7000))
    }
}
