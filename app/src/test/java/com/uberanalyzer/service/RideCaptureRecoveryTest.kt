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

    @Test fun currentPositionedRowsRecoverAnEntireCardOmittedByOcr() {
        fun positioned(id: String, i: Int, y: Int, fare: Double) =
            ride(id, row = y, fare = fare, origin = "Rua Origem $id, 45", destination = "Rua Destino $id, 80").copy(
                screenListIndex = i, regionOriginalRowIndex = i, regionCaptureComplete = true,
                regionIdentityUnique = true, farePositionVerified = true, screenPriceLeft = 20, screenPriceRight = 80
            )
        val a = positioned("A", 0, 200, 13.0)
        val b = positioned("B", 1, 400, 28.0)
        val c = positioned("C", 2, 600, 35.0)
        val nodes = listOf(a,b,c)
        // The parser compressed C to index 1, but its price geometry still locates it at row 2.
        for (ocr in listOf(listOf(a), listOf(a,c.copy(screenListIndex=1,regionOriginalRowIndex=1)))) {
            val recovered = RideCaptureRecovery.resolve(ocr,nodes) { emptyList() }
            assertEquals(listOf(13.0,28.0,35.0), recovered.map { it.price })
        }
    }

    @Test fun internalIncompleteRowsCannotCorroborateWholeQueue() {
        val a=ride("A").copy(regionIdentityUnique=true, farePositionVerified=true,
            screenListIndex=0,regionOriginalRowIndex=0,screenPriceLeft=20,screenPriceRight=80,regionCaptureComplete=false)
        assertFalse(RideCaptureRecovery.agrees(listOf(a),listOf(a)))
    }
}
