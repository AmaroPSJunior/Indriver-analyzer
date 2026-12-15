package com.uberanalyzer

import com.uberanalyzer.service.RegionPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionUiSafetyTest {
    @Test fun activationChecksOnlySpatialQualityAndFreshness() {
        assertTrue(RegionUiSafety.usableActivationFix(500, 15.0))
        assertTrue(RegionUiSafety.usableActivationFix(10_000, 50.0))
        assertFalse(RegionUiSafety.usableActivationFix(10_001, 15.0))
        assertFalse(RegionUiSafety.usableActivationFix(-1, 15.0))
        assertFalse(RegionUiSafety.usableActivationFix(500, 50.1))
        assertFalse(RegionUiSafety.usableActivationFix(500, null))
        assertFalse(RegionUiSafety.usableActivationFix(500, Double.NaN))
    }

    @Test fun regionActivationPrefersSavedThenFreshGpsThenDisplayedAndLastRecorded() {
        val center = RegionPoint(-23.3, -46.3)
        val fresh = RegionUiSafety.recordMarker(-23.4, -46.4, 20_000, 15.0, gps = true, mock = false, finePermission = false)!!
        val shown = RegionUiSafety.recordMarker(-23.5, -46.5, 10_000, 80.0, gps = false, mock = false, finePermission = false)!!
        val restored = RegionUiSafety.decodeLastMarker(RegionUiSafety.encodeLastMarker(shown))
        assertEquals(shown, restored)
        assertEquals(center, RegionUiSafety.pickRegionCenter(center, fresh, shown, restored, fine = false, coarse = false)?.point)
        assertEquals(fresh.point, RegionUiSafety.pickRegionCenter(null, fresh, shown, restored, fine = true, coarse = true)?.point)
        assertEquals(RegionUiSafety.CenterSource.APPROXIMATE,
            RegionUiSafety.pickRegionCenter(null, null, shown, null, fine = false, coarse = true)?.source)
        assertEquals(shown.point, RegionUiSafety.pickRegionCenter(null, null, null, restored, fine = false, coarse = true)?.point)
        assertEquals(RegionUiSafety.CenterSource.LAST_KNOWN,
            RegionUiSafety.pickRegionCenter(null, null, null, fresh, fine = true, coarse = true)?.source)
        assertNull(RegionUiSafety.pickRegionCenter(null, null, shown, restored, fine = false, coarse = false))
        assertNull(RegionUiSafety.pickRegionCenter(null, fresh, null, fresh, fine = false, coarse = true))
        val capturedWithFine = RegionUiSafety.recordMarker(-23.5, -46.5, 10_000, 20.0, gps = false, mock = false, finePermission = true)!!
        val storedPreciseProvider = RegionUiSafety.decodeLastMarker(RegionUiSafety.encodeLastMarker(capturedWithFine))
        assertEquals(capturedWithFine, storedPreciseProvider)
        assertNull(RegionUiSafety.pickRegionCenter(null, null, capturedWithFine, storedPreciseProvider, fine = false, coarse = true))
        assertEquals(shown.point, RegionUiSafety.pickRegionCenter(null, null, shown, storedPreciseProvider, fine = false, coarse = true)?.point)
        assertNull(RegionUiSafety.pickRegionCenter(null, null, null, null, fine = true, coarse = true))
    }

    @Test fun neverRecordMockMissingOrInvalidPointsFromTheMarker() {
        assertNull(RegionUiSafety.recordMarker(-23.5, -46.5, 1000, 10.0, gps = true, mock = true, finePermission = true))
        assertNull(RegionUiSafety.recordMarker(Double.NaN, -46.5, 1000, 10.0, gps = true, mock = false, finePermission = false))
        assertNull(RegionUiSafety.recordMarker(-23.5, 181.0, 1000, 10.0, gps = true, mock = false, finePermission = false))
        assertNull(RegionUiSafety.recordMarker(-23.5, -46.5, 0, 10.0, gps = true, mock = false, finePermission = false))
        assertNull(RegionUiSafety.decodeLastMarker("corrupted"))
        assertNull(RegionUiSafety.decodeLastMarker("NaN,-46.5,123,true,false,true"))
    }

    @Test fun streetAndNumberMustMatchBeforeUsingAResultForRegion() {
        assertTrue(RegionUiSafety.matchesHouse("rua das nuvens 42", "rua das nuvens", "42"))
        assertFalse(RegionUiSafety.matchesHouse("rua das nuvens 42", "rua das nuvens", null))
        assertFalse(RegionUiSafety.matchesHouse("rua das nuvens 42", "rua das nuvens", "45"))
        assertFalse(RegionUiSafety.matchesHouse("rua das nuvens 42", "rua sao paulo", "42"))
        assertFalse(RegionUiSafety.matchesHouse("rua 7", "rua", "7a"))
    }

    @Test fun neighborhoodAndCityTokensDisambiguateMatchingHouseNumbers() {
        val context = listOf("vila matilde", "sao paulo", "sp")
        assertTrue(RegionUiSafety.matchesHouse("rua x 123 vila matilde", "rua x", "123", context))
        assertTrue(RegionUiSafety.matchesHouse("rua x 123 vila matilde sao paulo sp", "rua x", "123", context))
        assertFalse(RegionUiSafety.matchesHouse("rua x 123 vila matilde", "rua x", "123", listOf("vila carrão", "sao paulo")))
        assertFalse(RegionUiSafety.matchesHouse("rua x 123 vila matilde", "rua x", "123", listOf("sao paulo")))
        assertFalse(RegionUiSafety.matchesHouse("rua x 1234 vila matilde", "rua x", "123", context))
    }

    @Test fun preferAUniqueExactCandidateOverTheFirstGenericCandidate() {
        val candidates = listOf("generic", "exact")
        assertTrue(RegionUiSafety.preferredCandidate(candidates, { it }, { it == "exact" }) == ("exact" to true))
        assertTrue(RegionUiSafety.preferredCandidate(candidates, { it }, { true }) == ("generic" to false))
        assertTrue(RegionUiSafety.preferredCandidate(candidates, { it }, { false }) == ("generic" to false))
    }
}
