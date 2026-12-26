package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class StaleVisualAdmissionTest {
    @Test fun repeatedContentEventsCanDisplayCorroboratedOffers() {
        val policy = StaleVisualAdmission<String, String, Int>()
        assertFalse(policy.observe("w", listOf("a","b"), listOf(100,200), 1000,2000,1,1).show)
        val next = policy.observe("w", listOf("a","b"), listOf(100,200), 2500,3500,1,1)
        assertTrue(next.show)
        assertFalse(next.showPositions)
    }
    @Test fun scrollingRequiresTwoStablePostScrollObservations() {
        val policy = StaleVisualAdmission<String, String, Int>()
        policy.observe("w", listOf("a","b"), listOf(100,200), 1000,2000,1,2)
        val next = policy.observe("w", listOf("a","b"), listOf(150,250), 2500,3500,2,3)
        assertFalse(next.show)
        assertFalse(next.showPositions)
        assertFalse(policy.observe("w", listOf("b","c"), listOf(100,200), 4000,5000,3,4).show)
        assertFalse(policy.observe("w", listOf("b","c"), listOf(100,200), 5500,6500,4,4).show)
        val settled = policy.observe("w", listOf("b","c"), listOf(100,200), 7000,8000,4,4)
        assertTrue(settled.show)
        assertFalse(settled.showPositions)
    }
    @Test fun emptyExpiredDuplicateOrDifferentWindowCannotAuthorizeDisplay() {
        val policy = StaleVisualAdmission<String, String, Int>()
        policy.observe("w", listOf("a"), listOf(100), 1000,2000,1,1)
        assertFalse(policy.observe("other", listOf("a"), listOf(100), 2500,3500,1,1).show)
        assertFalse(policy.observe("other", emptyList(), emptyList(), 4000,5000,1,1).show)
        assertFalse(policy.observe("other", listOf("a"), listOf(100), 5000,9001,1,1).show)
        assertFalse(policy.observe("other", listOf("a","a"), listOf(100,200), 10000,11000,1,1).show)
    }
}
