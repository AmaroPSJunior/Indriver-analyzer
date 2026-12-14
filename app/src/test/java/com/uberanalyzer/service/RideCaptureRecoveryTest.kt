package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import org.junit.Assert.*
import org.junit.Test

class RideCaptureRecoveryTest {
    private fun ride(
        id: String, row: Int? = 200, fare: Double = 20.0, origin: String = "Rua dos Ipês, 45",
        destination: String = "Rua do Sol, 80"
    ) = InDriverRide(id = id, price = fare, pickupAddress = origin, dropoffAddress = destination,
        screenRowY = row, screenPriceTop = row?.minus(10), screenPriceBottom = row?.plus(10))

    @Test fun positionedFallbackWinsOverTextWhenOcrFindsNothing() {
        val node = ride("node")
        var flattened = false
        assertEquals(listOf(node), RideCaptureRecovery.resolve(emptyList(), listOf(node)) {
            flattened = true
            listOf(ride("text", row = null))
        })
        assertFalse(flattened)
    }

    @Test fun uniqueMatchingNodeCompletesDisplayWithoutAllowingAGesture() {
        val result = RideCaptureRecovery.resolve(listOf(ride("ocr", destination = "")),
            listOf(ride("node", row = 206))) { emptyList() }.single()
        assertEquals("Rua do Sol, 80", result.dropoffAddress)
        assertNull(result.screenRowY)
    }

    @Test fun neverBorrowsAddressFromOtherRowsOrConflictingEvidence() {
        val incomplete = ride("ocr", destination = "")
        val alternatives = listOf(
            listOf(ride("other", row = 230)),
            listOf(ride("other", fare = 21.0)),
            listOf(ride("other", origin = "Rua Outra, 90")),
            listOf(ride("a"), ride("b", destination = "Rua da Lua, 96"))
        )
        for (nodes in alternatives) {
            assertEquals(listOf(incomplete), RideCaptureRecovery.resolve(listOf(incomplete), nodes) { emptyList() })
        }
    }
}
