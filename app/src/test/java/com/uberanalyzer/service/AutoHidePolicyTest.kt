package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoHidePolicyTest {
    @Test fun rejectsLastRideWhenKnownBelowMinimum() {
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.0), 2.0))
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.0, 1.5), 2.0))
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.5), 2.0))
    }

    @Test fun paddedPositionsDoNotCountAsVisibleRides() {
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.0, 0.0, 0.0), 2.0, 1))
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.0, 0.0, 1.5), 2.0, 2))
    }

    @Test fun consecutiveFreshRemovalsCanEmptyQueue() {
        val queue = mutableListOf(1.0, 1.2, 1.5)
        repeat(5) { AutoHidePolicy.firstBelowMinimum(queue, 2.0)?.let { queue.removeAt(it) } }
        assertEquals(emptyList<Double>(), queue)
    }

    @Test fun checksSecondAndThirdEvenWhenFirstMeetsMinimum() {
        assertEquals(1, AutoHidePolicy.firstBelowMinimum(listOf(3.0, 1.0, 1.5), 2.0))
        assertEquals(2, AutoHidePolicy.firstBelowMinimum(listOf(3.0, 2.0, 1.5), 2.0))
    }

    @Test fun determinesAllRejectedPositionsBeforeActingOnOne() {
        assertEquals(listOf(0, 1, 2), AutoHidePolicy.rejectedPositions(listOf(1.0, 1.2, 1.5), 2.0))
        assertEquals(listOf(1), AutoHidePolicy.rejectedPositions(listOf(2.0, 1.2, Double.NaN), 2.0))
        assertEquals(emptyList<Int>(), AutoHidePolicy.rejectedPositions(listOf(0.0, 2.0, Double.POSITIVE_INFINITY), 2.0))
    }

    @Test fun ignoresFourthRideAndAcceptsEquality() {
        assertNull(AutoHidePolicy.firstBelowMinimum(listOf(2.0, 3.0, 4.0, 1.0), 2.0))
    }

    @Test fun reevaluatesChangedValuesAndNewOrderAfterRemoval() {
        assertNull(AutoHidePolicy.firstBelowMinimum(listOf(3.0, 3.0, 3.0), 2.0))
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(1.0, 3.0, 1.5), 2.0))
        assertEquals(1, AutoHidePolicy.firstBelowMinimum(listOf(3.0, 1.5, 4.0), 2.0))
        assertEquals(0, AutoHidePolicy.firstBelowMinimum(listOf(3.0, 3.0, 3.0), 4.0))
    }

    @Test fun incompleteReadingsNeverTriggerRemoval() {
        assertNull(AutoHidePolicy.firstBelowMinimum(listOf(0.0, Double.NaN, Double.POSITIVE_INFINITY), 2.0))
        assertNull(AutoHidePolicy.firstBelowMinimum(emptyList(), 2.0))
    }
    @Test fun displayedEqualityIsPreservedWithFloatSettings() {
        org.junit.Assert.assertFalse(AutoHidePolicy.isBelowThreshold(2.4, 2.4f.toDouble()))
        org.junit.Assert.assertFalse(AutoHidePolicy.isBelowThreshold(3.6, 3.6f.toDouble()))
        org.junit.Assert.assertTrue(AutoHidePolicy.isBelowThreshold(2.39, 2.4f.toDouble()))
        org.junit.Assert.assertFalse(AutoHidePolicy.isBelowThreshold(2.41, 2.4f.toDouble()))
    }
    @Test fun fourthOnlyWithExplicitProofAndDisplayedEquality() {
        assertEquals(listOf(1, 2), AutoHidePolicy.rejectedPositions(listOf(2.5, 2.4, 2.3, 2.2), 2.5))
        assertEquals(listOf(1, 2, 3), AutoHidePolicy.rejectedPositions(listOf(2.499999, 2.4, 2.3, 2.2), 2.5, 4, 4))
        assertEquals(listOf(0, 1, 2), AutoHidePolicy.rejectedPositions(listOf(3.0, 3.5, 3.9, 4.0), 4.0, 4, 4))
    }
}
