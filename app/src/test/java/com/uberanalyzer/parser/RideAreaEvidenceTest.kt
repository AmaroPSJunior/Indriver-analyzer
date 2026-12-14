package com.uberanalyzer.parser

import org.junit.Assert.*
import org.junit.Test

class RideAreaEvidenceTest {
    private val area = "Vila das Estrelas"
    private val street = "Rua das Nuvens, 42"
    @Test fun labeledNeighborhoodPreservesBothSlotsButIsNotAStreet() {
        assertEquals(area to street, RideAddressParser.extract(listOf("Origem: $area", "Destino: $street")))
        assertFalse(RideAddressParser.isAddress(area))
    }

    @Test fun twoLabeledDistancesRecoverNeighborhoodAndStreetInTheirOwnCard() {
        val ride = RideParser.parseInDriverList("R$ 31 | $area | 1,9 km | $street | 1,0 km | 4 min.").single()
        assertEquals(area, ride.pickupAddress)
        assertEquals(street, ride.dropoffAddress)
    }

    @Test fun destinationCanAlsoBeANeighborhoodWithoutInventingAStreet() {
        val ride = RideParser.parseInDriverList("R$ 31 | $street | 1,9 km | $area | 1,0 km").single()
        assertEquals(street to area, ride.pickupAddress to ride.dropoffAddress)
    }

    @Test fun missingOrConflictingDistanceEvidenceDoesNotPromoteTheStreet() {
        assertTrue(RideParser.parseInDriverList("R$ 31 | $area | $street | 1 km").isEmpty())
        assertTrue(RideParser.parseInDriverList("R$ 31 | $area | 2 km | Vila Outra | $street | 1,0 km").isEmpty())
        assertTrue(RideParser.parseInDriverList("R$ 31 | $area | 2 km | Rua das Nuvens, 42 (Centro | 1,0 km").isEmpty())
    }

    @Test fun streetNameMayContainDigitsWithoutHavingAHouseNumber() {
        assertTrue(RideAddressParser.isStreetWithoutNumber("Rua 7 de Setembro (Centro)"))
        assertTrue(RideAddressParser.isStreetWithoutNumber("Rua 7"))
        assertTrue(RideAddressParser.isStreetWithoutNumber("R. das Nuvens (Centro)"))
        assertFalse(RideAddressParser.isStreetWithoutNumber("Rua 7, 42"))
        assertFalse(RideAddressParser.isStreetWithoutNumber("Rua das Nuvens 42 (Centro)"))
        assertFalse(RideAddressParser.isArea("Parque Ibirapuera"))
    }

    @Test fun positionedRecoveryRequiresTwoNonOverlappingRowsWithinTheCard() {
        val texts = listOf(
            RideCardLayout.Line(area, 44, 42, 260, 61),
            RideCardLayout.Line("1,9 km", 530, 43, 600, 62),
            RideCardLayout.Line(street, 44, 80, 420, 99),
            RideCardLayout.Line("1,0 km", 530, 80, 600, 100)
        )
        val none = "" to ""
        assertEquals(area to street, RideAddressParser.recoverWithPositionedRows(none, texts.reversed()))
        assertEquals(none, RideAddressParser.recoverWithPositionedRows(none, texts.dropLast(1)))
        assertEquals(none, RideAddressParser.recoverWithPositionedRows(none,
            texts + RideCardLayout.Line("Vila Outra", 44, 42, 138, 62)))
    }

    @Test fun inlineDistanceIsNeverReadAsHouseNumber() {
        assertEquals(area to street, RideAddressParser.extract(listOf("Origem: $area 2,1 km", "Destino: $street")))
        assertTrue(RideAddressParser.isApproximate("$area 2,1 km"))
        assertTrue(RideAddressParser.isApproximate("Rua das Nuvens 2,1 km"))
        assertFalse(RideAddressParser.isAddress("$area 2,1 km"))
    }
}
