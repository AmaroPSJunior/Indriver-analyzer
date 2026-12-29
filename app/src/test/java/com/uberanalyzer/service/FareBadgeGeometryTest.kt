package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideCardLayout
import org.junit.Assert.*
import org.junit.Test

class FareBadgeGeometryTest {
    private val row = InDriverRide(id = "A", price = 24.0, explicitRatePerKm = 2.1,
        fareDismissRateKnown = true, farePositionVerified = true,
        screenPriceLeft = 20, screenPriceTop = 100, screenPriceRight = 92, screenPriceBottom = 136)
    private val price = RideCardLayout.Line("R$ 24", 20, 100, 92, 136)
    private val badge = RideCardLayout.Line("R$ 2,1/km", 104, 111, 188, 134)

    @Test fun individualPriceAndAdjacentBadgeOrCombinedLabelProveSource() {
        assertTrue(FareBadgeGeometry.proves(row, listOf(price, badge), 800))
        assertTrue(FareBadgeGeometry.proves(row, listOf(price.copy(text = "R$ 24 R$ 2,1/km")), 800))
    }

    @Test fun aggregateDescriptionAndLargeContainerNeverProveSwipeGeometry() {
        val aggregate = price.copy(text = "R$ 24 R$ 2,1/km Rua Origem, 10 Rua Destino, 20")
        assertFalse(FareBadgeGeometry.proves(row, listOf(aggregate), 800))
        val large = price.copy(text = "R$ 24 R$ 2,1/km", bottom = 400)
        assertFalse(FareBadgeGeometry.proves(row.copy(screenPriceBottom = 400), listOf(large), 800))
    }

    @Test fun adjacentCardMissingOrAmbiguousBadgeNeverProvesRate() {
        assertFalse(FareBadgeGeometry.proves(row, listOf(price, badge.copy(top = 280, bottom = 303)), 800))
        assertFalse(FareBadgeGeometry.proves(row, listOf(price, badge.copy(text = "R$ 3/km")), 800))
        assertFalse(FareBadgeGeometry.proves(row, listOf(price, badge, badge.copy(left = 190, right = 260)), 800))
        assertFalse(FareBadgeGeometry.proves(row, listOf(price), 800))
    }
}
