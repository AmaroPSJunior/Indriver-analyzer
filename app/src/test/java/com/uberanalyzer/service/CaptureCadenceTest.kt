package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureCadenceTest {
    @Test fun activeFiltersDoNotWaitForIdleCadence() {
        assertEquals(450L, CaptureCadence.nextDelay(1400L, 1000L, 0L, true))
        assertEquals(1100L, CaptureCadence.nextDelay(1400L, 1000L, 0L, false))
    }

    @Test fun gestureMustStillSettleBeforeNewRead() {
        assertEquals(650L, CaptureCadence.nextDelay(2000L, 1000L, 2650L, true))
        assertEquals(0L, CaptureCadence.nextDelay(2650L, 1000L, 2650L, true))
    }

    @Test fun activeCadenceAndGestureSettlingBothApply() {
        assertEquals(750L, CaptureCadence.nextDelay(1100L, 1000L, 1750L, true))
        assertEquals(0L, CaptureCadence.nextDelay(1900L, 1000L, 1750L, true))
    }
}
