package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class FareDistanceProofTest {
    @Test fun sumsPickupAndTripExactly() {
        val rate = FareDistanceProof.rate(32.0, listOf(2.4, 11.5), false, false)
        assertNotNull(rate)
        assertEquals(32.0 / 13.9, rate!!, 0.0000001)
        assertTrue(AutoHidePolicy.isBelowThreshold(rate, 2.5))
        assertFalse(AutoHidePolicy.isBelowThreshold(2.5, 2.5))
    }
    @Test fun ambiguousSegmentsOrMissingDistancesCannotAuthorizeFare() {
        assertNull(FareDistanceProof.rate(32.0, listOf(2.4), false, false))
        assertNull(FareDistanceProof.rate(32.0, listOf(2.4, 5.0, 6.5), true, false))
        assertNull(FareDistanceProof.rate(32.0, listOf(2.4, 11.5), true, false))
        assertNotNull(FareDistanceProof.rate(32.0, listOf(2.4, 11.5), true, true))
    }
}
