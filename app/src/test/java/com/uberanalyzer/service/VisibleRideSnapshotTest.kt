package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class VisibleRideSnapshotTest {
    @Test fun completeReplacementIsDeliveredWithoutWaitingForRouteAnalysis() {
        val snapshots = VisibleRideSnapshot<String, String>()
        assertEquals(listOf("a", "b", "c"), snapshots.accept(listOf("a", "b", "c"), true, 1000L, "window"))
        assertEquals(listOf("c", "new"), snapshots.accept(listOf("c", "new"), true, 1400L, "window"))
    }

    @Test fun partialOrDuplicateReadingCannotRemoveValidRoutes() {
        val snapshots = VisibleRideSnapshot<String, String>()
        assertNull(snapshots.accept(listOf("a"), false, 1000L, "window"))
        assertNull(snapshots.accept(listOf("a", "a"), true, 1400L, "window"))
    }

    @Test fun emptyReadingNeedsTwoFreshCapturesInSameVisibleWindow() {
        val snapshots = VisibleRideSnapshot<String, String>()
        assertNull(snapshots.accept(emptyList(), true, 1000L, "window"))
        assertNull(snapshots.accept(emptyList(), true, 1000L, "window"))
        assertEquals(emptyList<String>(), snapshots.accept(emptyList(), true, 1400L, "window"))
        assertNull(snapshots.accept(emptyList(), true, 1800L, null))
        assertNull(snapshots.accept(emptyList(), true, 2200L, "other-window"))
    }

    @Test fun disappearanceIsConfirmedBeforeNextValueGesture() {
        val progress = ValueDismissProgress<String>()
        progress.record("b", 1000L)
        assertFalse(progress.observe(listOf("a", "b"), true, 1400L))
        assertFalse(progress.observe(listOf("a"), false, 1800L))
        assertFalse(progress.observe(listOf("a"), true, 1000L))
        assertTrue(progress.observe(listOf("a"), true, 2200L))
    }

    @Test fun finishesOriginalBatchBeforeConsideringReplacementCards() {
        val batch = ValueDismissBatch<String>()
        assertEquals("c", batch.next(listOf("c", "b", "a"), true))
        assertEquals("b", batch.next(listOf("new", "b", "a"), true))
        assertEquals("a", batch.next(listOf("newer", "new", "a"), true))
        assertEquals("newest", batch.next(listOf("newest", "newer", "new"), true))
    }

    @Test fun rechecksChangedFilterResultsAndNeverConsumesPartialBatch() {
        val batch = ValueDismissBatch<String>()
        assertEquals("c", batch.next(listOf("c", "b", "a"), true))
        assertNull(batch.next(listOf("new"), false))
        assertEquals("a", batch.next(listOf("new", "a"), true))
    }
}
