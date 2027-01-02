package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class FareProjectionPruneTest {
    private fun key(n: Int) = RideSelection.Identity("Rua São João, ${n+100}", "Rua do Lago, ${n+200}", 20.0)
    private fun proof(n: Int, rate: Double = 2.0) = FareProjectionPrune.Proof(key(n), rate)

    @Test fun partialDeltaRemovesAllProvenLowRatesAndRetainsOthersInPlace() {
        val previous = (0..3).map(::key)
        val retained = FareProjectionPrune.retain(previous,
            listOf(proof(0), proof(2), proof(3, Double.NaN), proof(9)), 4.0, false, 0.0) { it }
        assertEquals(listOf(key(1), key(3)), retained)
    }

    @Test fun duplicateOrUnreadDestinationCannotPrune() {
        val previous = listOf(key(0), key(0), key(1), key(2), key(2).copy(dropoff = ""))
        assertEquals(previous, FareProjectionPrune.retain(previous,
            listOf(proof(0), proof(1), proof(1), proof(2)), 4.0, false, 0.0) { it })
    }

    @Test fun newSettingsProtectionAndDisplayedEqualityPreserveOffer() {
        val previous = listOf(key(0))
        assertEquals(previous, FareProjectionPrune.retain(previous, listOf(proof(0, 3.0)), 4.0, true, 2.5) { it })
        assertEquals(previous, FareProjectionPrune.retain(previous, listOf(proof(0, 2.4)), 2.4f.toDouble(), false, 0.0) { it })
        assertEquals(emptyList<RideSelection.Identity>(), FareProjectionPrune.retain(previous,
            listOf(proof(0, 2.3)), 2.4f.toDouble(), false, 0.0) { it })
    }

    @Test fun oldOrDuplicateGenerationAndExpiredDeltaCannotOverrideNewCapture() {
        assertTrue(FareProjectionPrune.isCurrent(110, 11, 100, 10, 120))
        assertTrue(FareProjectionPrune.isCurrent(110, 11, 110, 10, 120))
        assertFalse(FareProjectionPrune.isCurrent(110, 11, 110, 11, 120))
        assertFalse(FareProjectionPrune.isCurrent(100, 9, 110, 10, 120))
        assertFalse(FareProjectionPrune.isCurrent(110, 9, 110, 10, 120))
        assertFalse(FareProjectionPrune.isCurrent(110, 11, 100, 10, 5111))
        assertFalse(FareProjectionPrune.isCurrent(110, 11, 100, 10, 109))
    }

    @Test fun visualPruneScopeSurvivesDeliberateActionInvalidationButNotActualScopeChange() {
        var liveActionWindow:String?="window:7"
        val examined=FareProjectionPrune.Scope("min-3.00",liveActionWindow!!)
        // Successful swipe invalidates action proof, not the captured visual context.
        liveActionWindow=null
        assertFalse(examined.matches("min-3.00",liveActionWindow))
        assertTrue(examined.matches("min-3.00","window:7"))
        assertFalse(examined.matches("min-4.00","window:7"))
        assertFalse(examined.matches("min-3.00","window:8"))
    }
}
