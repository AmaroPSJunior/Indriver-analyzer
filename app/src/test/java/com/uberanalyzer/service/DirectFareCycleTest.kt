package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class DirectFareCycleTest {
    @Test fun repeatedCheapOffersCannotStarveNormalProjection() {
        val cycle = DirectFareCycle()
        repeat(4) {
            assertTrue(cycle.mayAttemptDirect())
            cycle.requireProjection()
            assertFalse(cycle.mayAttemptDirect())
            cycle.onProjection(false)
            assertFalse(cycle.mayAttemptDirect())
            cycle.onProjection(true)
            assertTrue(cycle.mayAttemptDirect())
        }
    }

    @Test fun unavailableNodeBadgesBackOffButOcrRemainsAllowed() {
        val cycle = DirectFareCycle()
        assertTrue(cycle.mayReadNodes(1000))
        cycle.onNodeRead(1000, false)
        assertTrue(cycle.mayReadNodes(1200))
        cycle.onNodeRead(1200, false)
        assertFalse(cycle.mayReadNodes(2000))
        assertTrue(cycle.mayAttemptDirect())
        assertTrue(cycle.mayReadNodes(4200))
        cycle.onNodeRead(4200, true)
        cycle.onNodeRead(4300, false)
        assertTrue(cycle.mayReadNodes(4400))
    }
}
