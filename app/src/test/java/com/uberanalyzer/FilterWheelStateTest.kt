package com.uberanalyzer

import org.junit.Assert.*
import org.junit.Test

class FilterWheelStateTest {
    @Test fun fareUsesTwoSingleDigitsAndSavesTenths() {
        val draft = FilterWheelState.forFare(2.5)
        assertEquals("2", draft.label(false, 0))
        assertEquals("5", draft.label(true, 0))
        assertEquals("2,50", draft.formatted())
        draft.step(true, 2)
        draft.step(false, 1)
        assertEquals(3.7, draft.value(), 0.0)
        assertEquals("3,70", draft.formatted())
        assertEquals("7", FilterWheelState.forFare(draft.value()).label(true, 0))
    }

    @Test fun fareBoundsWholeAndWrapsTenthsWithoutChangingWhole() {
        val draft = FilterWheelState.forFare(0.0)
        draft.step(false,-1)
        assertEquals(0.0, draft.value(),0.0)
        assertEquals("",draft.label(false,-1))
        draft.step(true,-1)
        assertEquals("9",draft.label(true,0))
        assertEquals("0,90",draft.formatted())
        draft.step(true,1)
        assertEquals("0,00",draft.formatted())
        draft.step(false,100)
        assertEquals("9",draft.label(false,0))
        assertEquals("",draft.label(false,1))
        assertEquals(9.0,draft.value(),0.0)
    }

    @Test fun legacyFareIsRoundedOrClampedInDraftOnly() {
        val old = 2.35
        val rounded = FilterWheelState.forFare(old)
        assertEquals(2.4,rounded.value(),0.0)
        assertTrue(rounded.adjustedLegacyValue)
        assertEquals(2.35,old,0.0)
        assertEquals(9.9,FilterWheelState.forFare(25000.1234567).value(),0.0)
        assertEquals(2.0,FilterWheelState.forFare(Double.NaN).value(),0.0)
        assertFalse(FilterWheelState.forFare(2.5).adjustedLegacyValue)
    }

    @Test fun regionEveryOpeningDefaultsToFiveAndBoundsAreOneToFifteen() {
        val draft = FilterWheelState.forRegion()
        assertEquals("5",draft.formatted())
        assertEquals("5",draft.label(false,0))
        assertEquals("",draft.label(true,0))
        draft.step(true,1)
        assertEquals(5.0,draft.value(),0.0)
        draft.step(false,100)
        assertEquals(15.0,draft.value(),0.0)
        assertEquals("15",draft.label(false,0))
        assertEquals("",draft.label(false,1))
        assertEquals(5.0,FilterWheelState.forRegion().value(),0.0)
        draft.step(false,-100)
        assertEquals(1.0,draft.value(),0.0)
        assertEquals("",draft.label(false,-1))
    }
}
