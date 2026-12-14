package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionFilterPolicyTest {
    private val target = DirectionPoint(-23.53, -46.53)
    private val current = DirectionFix(DirectionPoint(-23.53, -46.63), 20.0, 10_000L)
    private val pickup = DirectionPoint(-23.53, -46.65)
    private val closer = DirectionPoint(-23.53, -46.58)
    private val farther = DirectionPoint(-23.53, -46.64)
    private val now = 11_000L

    @Test fun showsPartialProgressAndDoesNotRequireExactDestination() {
        assertEquals(DirectionVerdict.TOWARD, DirectionFilterPolicy.evaluate(current, target, pickup, closer, now))
        assertEquals(DirectionVerdict.TOWARD, DirectionFilterPolicy.evaluate(current, target, pickup, target, now))
    }

    @Test fun usesCurrentPositionRatherThanPickupToDetectWrongDirection() {
        val result = DirectionFilterPolicy.evaluate(current, target, pickup, farther, now)
        assertEquals(DirectionVerdict.AWAY, result)
        assertTrue(DirectionFilterPolicy.canDismiss(result, protected = false))
        assertFalse(DirectionFilterPolicy.canDismiss(result, protected = true))
    }

    @Test fun uncertaintyAndMissingOrStaleCoordinatesNeverDismiss() {
        val cases = listOf(
            DirectionFilterPolicy.evaluate(current, target, pickup, current.point, now),
            DirectionFilterPolicy.evaluate(current, target, pickup, DirectionPoint(-23.53, -46.63005), now),
            DirectionFilterPolicy.evaluate(current, target, pickup, null, now),
            DirectionFilterPolicy.evaluate(current, target, null, farther, now),
            DirectionFilterPolicy.evaluate(null, target, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, null, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, target, pickup, farther, 60_000L),
            DirectionFilterPolicy.evaluate(current.copy(accuracyMeters = 300.0), target, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, target, pickup, DirectionPoint(Double.NaN, 0.0), now)
        )
        assertTrue(cases.all { it == DirectionVerdict.UNKNOWN })
        assertTrue(cases.none { DirectionFilterPolicy.canDismiss(it, protected = false) })
    }

    @Test fun pinKeepsCoordinatesAndRejectsInvalidValues() {
        assertEquals(target, DirectionFilterPolicy.pointFromKey(DirectionFilterPolicy.pinKey(target)!!))
        assertEquals(null, DirectionFilterPolicy.pointFromKey("Rua de Exemplo, 123"))
        assertEquals(null, DirectionFilterPolicy.pointFromKey("map-pin:91.0,-46.53"))
        assertEquals(null, DirectionFilterPolicy.pinKey(DirectionPoint(0.0, 0.0)))
    }
}
