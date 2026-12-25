package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class CaptureCycleTest {
    @Test fun oneActiveCaptureRetainsOnlyNewestRequest() {
        val cycle = CaptureCycle()
        val first = cycle.begin(100,90)!!
        assertNull(cycle.begin(110,105))
        cycle.requestAnother(120)
        cycle.requestAnother(117)
        assertEquals(120L,cycle.finish(first))
        val second = cycle.begin(130,120)!!
        assertTrue(second.generation > first.generation)
        assertFalse(cycle.isCurrent(first))
        assertTrue(cycle.isCurrent(second))
    }

    @Test fun staleCompletionCannotClearNewCapture() {
        val cycle = CaptureCycle()
        val first = cycle.begin(100)!!
        cycle.invalidate()
        val second = cycle.begin(200)!!
        assertNull(cycle.finish(first))
        assertTrue(cycle.isCurrent(second))
        assertNull(cycle.finish(second))
    }

    @Test fun preGestureCallbackCannotCommitEvenAfterFreshCaptureStarts() {
        val cycle = CaptureCycle()
        val beforeGesture = cycle.begin(100)!!
        cycle.requestAnother(110)
        cycle.invalidate()
        assertFalse(cycle.isCurrent(beforeGesture))
        val afterGesture = cycle.begin(130)!!
        assertFalse(cycle.isCurrent(beforeGesture))
        assertNull(cycle.finish(beforeGesture))
        assertTrue(cycle.isCurrent(afterGesture))
        assertNull(cycle.finish(afterGesture))
    }

    @Test fun pendingEventsDoNotMultiplyWork() {
        val cycle = CaptureCycle()
        val snapshot = cycle.begin(100)!!
        repeat(1000) { cycle.requestAnother(101L + it) }
        assertEquals(1100L, cycle.finish(snapshot))
        assertNull(cycle.finish(snapshot))
    }
}
