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
}
