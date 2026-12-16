package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionFilterPolicyTest {
    private val target = DirectionPoint(-23.53, -46.53)
    private val current = DirectionFix(DirectionPoint(-23.53, -46.63), 20.0, 10_000L)
    private val pickup = DirectionPoint(-23.53, -46.629)
    private val closer = DirectionPoint(-23.53, -46.58)
    private val farther = DirectionPoint(-23.53, -46.64)
    private val now = 11_000L

    @Test fun showsPartialProgressAndDoesNotRequireExactDestination() {
        assertEquals(DirectionVerdict.TOWARD, DirectionFilterPolicy.evaluate(current, target, pickup, closer, now))
        assertEquals(DirectionVerdict.TOWARD, DirectionFilterPolicy.evaluate(current, target, pickup, target, now))
    }

    @Test fun rejectsDropoffFartherFromTargetThanPickupEvenIfItImprovesOnCurrent() {
        val result = DirectionFilterPolicy.evaluate(current, target, DirectionPoint(-23.53, -46.57), closer, now)
        assertEquals(DirectionVerdict.AWAY, result)
    }

    @Test fun rejectsLargePickupDetourEvenIfDropoffIsAtTarget() {
        assertEquals(DirectionVerdict.AWAY, DirectionFilterPolicy.evaluate(
            current, target, DirectionPoint(-23.53, -46.69), target, now
        ))
    }

    @Test fun classifiesRoadDetourUsingDirectAndViaDurationAndKeepsFallbackExplicit() {
        fun compare(viaSeconds: Double) = DirectionFilterPolicy.assess(
            current, target, pickup, closer, now, DirectionRoadTimes(600.0, viaSeconds, 560.0, 300.0)
        )
        assertEquals(DirectionVerdict.TOWARD, compare(690.0).verdict)
        assertEquals(DirectionVerdict.ALTERNATIVE, compare(840.0).verdict)
        assertEquals(DirectionVerdict.AWAY, compare(1_100.0).verdict)
        assertEquals(DirectionVerdict.AWAY, DirectionFilterPolicy.assess(
            current, target, pickup, closer, now, DirectionRoadTimes(600.0, 690.0, 260.0, 340.0)
        ).verdict)
        assertEquals(DirectionVerdict.ALTERNATIVE, DirectionFilterPolicy.assess(
            current, target, pickup, closer, now, DirectionRoadTimes(600.0, 690.0, null, 340.0)
        ).verdict)
        assertEquals(null, compare(Double.NaN).road)
        assertEquals(null, DirectionFilterPolicy.assess(current, target, pickup, closer, now, null).road)
    }

    @Test fun uncertaintyAndMissingOrStaleCoordinatesNeverDismiss() {
        val cases = listOf(
            DirectionFilterPolicy.evaluate(current, target, current.point, current.point, now),
            DirectionFilterPolicy.evaluate(current, target, current.point, DirectionPoint(-23.53, -46.63005), now),
            DirectionFilterPolicy.evaluate(current, target, pickup, null, now),
            DirectionFilterPolicy.evaluate(current, target, null, farther, now),
            DirectionFilterPolicy.evaluate(null, target, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, null, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, target, pickup, farther, 60_000L),
            DirectionFilterPolicy.evaluate(current.copy(accuracyMeters = 300.0), target, pickup, farther, now),
            DirectionFilterPolicy.evaluate(current, target, pickup, DirectionPoint(Double.NaN, 0.0), now)
        )
        assertTrue(cases.all { it == DirectionVerdict.UNKNOWN })
    }

    @Test fun pinKeepsCoordinatesAndRejectsInvalidValues() {
        assertEquals(target, DirectionFilterPolicy.pointFromKey(DirectionFilterPolicy.pinKey(target)!!))
        assertEquals(null, DirectionFilterPolicy.pointFromKey("Rua de Exemplo, 123"))
        assertEquals(null, DirectionFilterPolicy.pointFromKey("map-pin:91.0,-46.53"))
        assertEquals(null, DirectionFilterPolicy.pinKey(DirectionPoint(0.0, 0.0)))
    }
}
