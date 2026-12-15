package com.uberanalyzer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionUiSafetyTest {
    @Test fun editingRequiresRecentAccurateEvidenceOfStandingStill() {
        assertTrue(RegionUiSafety.canEdit(500, 15.0, 0.0, 0.15))
        assertFalse(RegionUiSafety.canEdit(30_000, 15.0, 0.0, 0.15))
        assertFalse(RegionUiSafety.canEdit(500, 100.0, 0.0, 0.15))
        assertFalse(RegionUiSafety.canEdit(500, 15.0, null, null))
        assertFalse(RegionUiSafety.canEdit(500, 15.0, 0.0, 0.6))
        assertFalse(RegionUiSafety.canEdit(500, 15.0, 5.0, 0.15))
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
