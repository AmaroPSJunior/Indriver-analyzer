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

    @Test fun holdAfterSuccessOrFailureUntilCompleteFreshListShowsPhysicalReplacement() {
        val ledger = RegionDismissPolicy.AttemptLedger<String>()
        fun row(key: String, y: Int) = RegionDismissPolicy.PositionedKey(key, y)
        ledger.recordAttempt("A", originalY = 120, tolerancePx = 12, nowCaptureAt = 1000)
        assertTrue(ledger.awaitingProgress)
        assertFalse(ledger.observeProgress(listOf(row("A",120), row("B",240)), 2000))
        assertFalse(ledger.observeProgress(listOf(row("B",120), row("A",240)), 3000))
        assertFalse(ledger.observeProgress(null, 4000))
        // A's fare was not read, but B and C are still at their old physical positions.
        assertFalse(ledger.observeProgress(listOf(row("B",240), row("C",360)), 5000))
        assertFalse(ledger.observeProgress(listOf(row("B",120)), 4500))
        assertFalse(ledger.observeProgress(listOf(row("B",120)), 1000))
        assertTrue(ledger.observeProgress(listOf(row("B",122), row("C",250)), 6000))
        assertFalse(ledger.awaitingProgress)
        ledger.recordAttempt("C", originalY = 250, tolerancePx = 12, nowCaptureAt = 6000)
        // Last row vanished but no visible replacement has yet corroborated the change.
        assertFalse(ledger.observeProgress(listOf(row("B",122)), 7000))
    }
}
