package com.uberanalyzer.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RideDetectionRegressionTest {
    private val pickup = "Rua dos Ipês, 45"
    private val firstDestination = "Rua do Sol, 80"
    private val secondDestination = "Rua da Lua, 96"

    @Test fun sameFareAndPickupDoNotCollapseDifferentDestinations() {
        val rides = RideParser.parseInDriverList(
            "R$ 20 | 2 km | 5 km | $pickup | $firstDestination | Oferecer | " +
                "R$ 20 | 2 km | 5 km | $pickup | $secondDestination"
        )
        assertEquals(listOf(firstDestination, secondDestination), rides.map { it.dropoffAddress })
    }

    @Test fun aMissingRateBadgeDoesNotMergeTwoFareBoundaries() {
        val rides = RideParser.parseInDriverList(
            "R$ 1,90/km | R$ 20 | $pickup | $firstDestination | R$ 30 | $pickup | $secondDestination"
        )
        assertEquals(listOf(20.0, 30.0), rides.map { it.price })
        assertEquals(listOf(firstDestination, secondDestination), rides.map { it.dropoffAddress })
    }

    @Test fun aCompleteCardDoesNotBorrowAddressAfterAnActionSeparator() {
        val text = listOf("R$ 20", pickup, firstDestination, "Oferecer", "Rua de Outra Oferta, 21", secondDestination)
        val lines = text.mapIndexed { i, value -> RideCardLayout.Line(value, 100, 10 + 30 * i, 330, 30 + 30 * i) }
        val first = RideCardLayout.group(lines).first().map { lines[it].text }
        assertFalse(first.contains(secondDestination))
        assertEquals(firstDestination, RideParser.parseInDriverList(first.joinToString(" | ")).single().dropoffAddress)
    }

    @Test fun explicitDestinationIsNotPromotedToPickup() {
        assertEquals("" to firstDestination, RideAddressParser.extract(listOf("Destino", firstDestination)))
        assertEquals("" to firstDestination, RideAddressParser.extract(listOf("Desembarque: $firstDestination")))
        val ride = RideParser.parseInDriverList("R$ 20 | Destino | $firstDestination").single()
        assertEquals("", ride.pickupAddress)
        assertEquals(firstDestination, ride.dropoffAddress)
    }

    @Test fun aSingleUnlabeledAddressDoesNotProvePickupOrDestination() {
        assertEquals("" to "", RideAddressParser.extract(listOf(firstDestination)))
    }

    @Test fun explicitPickupAndDestinationWorkWithASeparateLabel() {
        assertEquals(pickup to firstDestination, RideAddressParser.extract(listOf("Origem: $pickup", "Destino", firstDestination)))
    }
}
