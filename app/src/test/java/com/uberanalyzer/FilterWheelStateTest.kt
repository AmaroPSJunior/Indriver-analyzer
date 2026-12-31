package com.uberanalyzer

import org.junit.Assert.*
import org.junit.Test

class FilterWheelStateTest {
    @Test fun moneyDraftChangesOnlyOnScrollAndReopensSavedValue() {
        val draft = FilterWheelState(2.5, 2, 2.0)
        assertEquals("2,50", draft.formatted())
        draft.step(true,25); draft.step(false,1)
        assertEquals("3,75",draft.formatted())
        assertEquals(2.5,FilterWheelState(2.5,2,2.0).value(),0.0)
        assertEquals(3.75,FilterWheelState(draft.value(),2,2.0).value(),0.0)
    }
    @Test fun existingHighPrecisionAndLargeRadiusAreNotClamped() {
        assertEquals(25000.1234567,FilterWheelState(25000.1234567,3,5.0).value(),0.0)
        val region=FilterWheelState(25000.001,3,5.0)
        region.step(true,1); assertEquals(25000.002,region.value(),0.0)
        assertEquals(0.00000000000001,FilterWheelState(0.00000000000001,3,5.0).value(),0.0)
    }
    @Test fun fractionsWrapAndWholeNeverNegative() {
        val draft=FilterWheelState(0.0,2,2.0)
        draft.step(false,-1); assertEquals(0.0,draft.value(),0.0)
        draft.step(true,-1); assertEquals("0,99",draft.formatted())
        draft.step(true,1); assertEquals("0,00",draft.formatted())
    }
}
