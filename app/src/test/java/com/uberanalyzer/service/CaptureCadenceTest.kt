package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureCadenceTest {
    @Test fun activeFiltersDoNotWaitForIdleCadence() {
        assertEquals(50L, CaptureCadence.nextDelay(1400L, 1000L, 0L, true))
        assertEquals(0L, CaptureCadence.nextDelay(1450L, 1000L, 0L, true))
        assertEquals(1100L, CaptureCadence.nextDelay(1400L, 1000L, 0L, false))
    }

    @Test fun gestureMustStillSettleBeforeNewRead() {
        val settleUntil = 2000L + CaptureCadence.POST_GESTURE_SETTLE_MS
        assertEquals(400L, CaptureCadence.nextDelay(2000L, 1000L, settleUntil, true))
        assertEquals(1L, CaptureCadence.nextDelay(settleUntil - 1, 1000L, settleUntil, true))
        assertEquals(0L, CaptureCadence.nextDelay(settleUntil, 1000L, settleUntil, true))
    }

    @Test fun activeCadenceAndGestureSettlingBothApply() {
        // The settling deadline is later than the active cadence deadline (1450).
        assertEquals(650L, CaptureCadence.nextDelay(1100L, 1000L, 1750L, true))
        assertEquals(1L, CaptureCadence.nextDelay(1749L, 1000L, 1750L, true))
        assertEquals(0L, CaptureCadence.nextDelay(1750L, 1000L, 1750L, true))
        // The active cadence deadline wins when settling finishes earlier.
        assertEquals(350L, CaptureCadence.nextDelay(1100L, 1000L, 1400L, true))
        assertEquals(1L, CaptureCadence.nextDelay(1449L, 1000L, 1400L, true))
        assertEquals(0L, CaptureCadence.nextDelay(1450L, 1000L, 1400L, true))
    }
    @Test fun asynchronousProofHasTimeToReturnBeforeNextNormalRead() {
        val active = CaptureCadence.fast(valueEnabled = true, asyncProofEnabled = true,
            awaitingProgress = false, staleCount = 0)
        assertEquals(false, active)
        assertEquals(500L, CaptureCadence.nextDelay(2000L, 1000L, 0L, active))
        assertEquals(false, CaptureCadence.fast(false, true, false, 0))
        assertEquals(true, CaptureCadence.fast(true, false, false, 0))
        assertEquals(true, CaptureCadence.fast(false, true, true, 0))
        assertEquals(false, CaptureCadence.fast(false, false, false, 0))
    }

    @Test fun twoStaleCapturesBackOffUntilValidCommitOrGesture() {
        assertEquals(true, CaptureCadence.fast(true, false, false, 1))
        assertEquals(false, CaptureCadence.fast(true, false, false, 2))
        assertEquals(false, CaptureCadence.fast(true, false, true, 3))
        assertEquals(true, CaptureCadence.fast(true, false, true, 0))
    }
    @Test fun failedOcrCannotResetStaleBackoff() {
        assertEquals(2, CaptureCadence.afterCommit(2, false, false))
        assertEquals(0, CaptureCadence.afterCommit(2, true, false))
        assertEquals(0, CaptureCadence.afterCommit(2, false, true))
    }
}
