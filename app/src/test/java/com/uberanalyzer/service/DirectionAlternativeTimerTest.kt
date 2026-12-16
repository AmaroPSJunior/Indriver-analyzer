package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class DirectionAlternativeTimerTest {
    @Test fun onlyFirstVisibleRenderStartsAndRefreshCannotRestart() {
        val timer = DirectionAlternativeTimer()
        timer.resetIfChanged("target")
        assertNull(timer.deadline("offer", 20))
        assertTrue(timer.visible("offer", 1_000L))
        assertTrue(timer.visible("offer", 10_000L))
        assertEquals(21_000L, timer.deadline("offer", 20))
        assertFalse(timer.expire("offer", 20_999L, 20))
        assertTrue(timer.expire("offer", 21_000L, 20))
        assertTrue(timer.isExpired("offer"))
        assertFalse(timer.visible("offer", 21_001L))
        assertFalse(timer.expire("offer", 30_000L, 20))
    }

    @Test fun onlySustainedAbsenceLetsSimilarNewOfferStartAgain() {
        val timer = DirectionAlternativeTimer()
        timer.resetIfChanged("target")
        timer.visible("offer", 1_000L)
        timer.expire("offer", 21_000L, 20)
        timer.observeOffers(emptySet(), 22_000L)
        timer.observeOffers(setOf("offer"), 23_000L)
        assertTrue(timer.isExpired("offer"))
        timer.observeOffers(emptySet(), 30_000L)
        timer.observeOffers(emptySet(), 33_000L)
        assertFalse(timer.isExpired("offer"))
        assertTrue(timer.visible("offer", 35_000L))
        assertEquals(55_000L, timer.deadline("offer", 20))
    }

    @Test fun selectingAlternativePreservesItAcrossRedraw() {
        val timer = DirectionAlternativeTimer()
        timer.resetIfChanged("target")
        timer.visible("offer", 1_000L)
        assertTrue(timer.keep("offer", 2_000L))
        assertTrue(timer.visible("offer", 30_000L))
        assertNull(timer.deadline("offer", 20))
        assertFalse(timer.expire("offer", 31_000L, 20))
    }

    @Test fun replacementOrInvisibleOfferCannotUseAnotherDeadline() {
        val timer = DirectionAlternativeTimer()
        timer.resetIfChanged("target")
        timer.visible("offer A", 5_000L)
        timer.visible(null, 8_000L)
        assertFalse(timer.expire("offer A", 30_000L, 20))
        timer.visible("offer B", 30_000L)
        assertFalse(timer.expire("offer A", 31_000L, 20))
        assertEquals(50_000L, timer.deadline("offer B", 20))
        timer.resetIfChanged("other target")
        assertNull(timer.deadline("offer B", 20))
    }
}
