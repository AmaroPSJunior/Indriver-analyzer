package com.uberanalyzer.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegionRadiusPolicyTest {
    private val center = RegionPoint(0.0, 0.0)
    private val near = RegionPoint(0.0, 0.02)
    private val far = RegionPoint(0.0, 0.06)

    @Test fun defaultAndDecimalRadii() {
        assertEquals(5.0, RegionRadiusPolicy.DEFAULT_RADIUS_KM, 0.0)
        assertEquals(0.25, RegionRadiusPolicy.parseRadiusKm(" 0,25 ")!!, 0.0)
        assertEquals(2.5, RegionRadiusPolicy.parseRadiusKm("2.5")!!, 0.0)
        assertEquals(25000.0, RegionRadiusPolicy.parseRadiusKm("25000")!!, 0.0)
        assertEquals(0.5, RegionRadiusPolicy.parseRadiusKm(",5")!!, 0.0)
    }

    @Test fun rejectsInvalidRadii() {
        listOf("", "0", "-1", "NaN", "Infinity", "1,2.3", "1 000", "0x1p0", "1d", "1e999").forEach {
            assertNull(it, RegionRadiusPolicy.parseRadiusKm(it))
        }
    }

    @Test fun requiresPickupAndDropoffInsideRegardlessOfOrder() {
        assertEquals(RegionMatch.INSIDE, RegionRadiusPolicy.evaluate(center, 5.0, near, center))
        assertEquals(RegionMatch.OUTSIDE, RegionRadiusPolicy.evaluate(center, 5.0, near, far))
        assertEquals(RegionMatch.OUTSIDE, RegionRadiusPolicy.evaluate(center, 5.0, far, near))
    }

    @Test fun inclusiveBoundaryAndAntimeridian() {
        val boundary = RegionPoint(0.0, Math.toDegrees(5.0 / 6371.0088))
        assertEquals(RegionMatch.INSIDE, RegionRadiusPolicy.evaluate(center, 5.0, boundary, center))
        assertEquals(RegionMatch.OUTSIDE, RegionRadiusPolicy.evaluate(center, 4.99, boundary, center))
        val east = RegionPoint(0.0, 179.99)
        val west = RegionPoint(0.0, -179.99)
        assertEquals(RegionMatch.INSIDE, RegionRadiusPolicy.evaluate(east, 5.0, east, west))
    }

    @Test fun unknownOrInvalidPointDoesNotBecomeOutside() {
        assertEquals(RegionMatch.UNVERIFIED, RegionRadiusPolicy.evaluate(center, 5.0, null, far))
        assertEquals(RegionMatch.UNVERIFIED, RegionRadiusPolicy.evaluate(center, 5.0, center, null))
        assertEquals(RegionMatch.UNVERIFIED, RegionRadiusPolicy.evaluate(center, 5.0, RegionPoint(91.0, 0.0), far))
        assertEquals(RegionMatch.UNVERIFIED, RegionRadiusPolicy.evaluate(RegionPoint(Double.NaN, 0.0), 5.0, center, far))
        assertEquals(RegionMatch.UNVERIFIED, RegionRadiusPolicy.evaluate(center, Double.POSITIVE_INFINITY, center, far))
    }
}
