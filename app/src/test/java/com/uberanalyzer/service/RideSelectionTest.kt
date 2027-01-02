package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class RideSelectionTest {
    @Test fun recentUnchangedCaptureCanOpenImmediately() {
        assertTrue(RideSelection.isFresh(1000, 1100, 900))
        assertTrue(RideSelection.isFresh(1000, 2500, 900))
    }

    @Test fun rejectsExpiredInvalidatedOrMissingCapture() {
        assertFalse(RideSelection.isFresh(1000, 6001, 900))
        assertFalse(RideSelection.isFresh(1000, 1200, 1800))
        assertFalse(RideSelection.isFresh(0, 100, 0))
        assertFalse(RideSelection.isFresh(1000, 999, 900))
    }

    private fun ride(pickup: String = "Rua São João, 120", destination: String = "Rua B, 40", price: Double = 25.5) =
        RideSelection.Identity(pickup, destination, price)

    @Test fun findsTripAfterQueueReorders() {
        assertEquals(1, RideSelection.findUnique(ride(), listOf(ride("Rua Outra 10"), ride())))
    }
    @Test fun ignoresAccentPunctuationAndCommonStreetAbbreviation() {
        assertEquals(0, RideSelection.findUnique(ride(), listOf(ride("R. Sao Joao 120"))))
    }
    @Test fun visualTextStabilityNeverSuppressesActualChanges() {
        val before=ride(destination="Avenida Brasil, 42")
        val equivalent=ride("R. Sao Joao 120","Av. Brasil 42")
        assertEquals(before,RideSelection.stabilizeVisualText(equivalent,before))
        val changed=equivalent.copy(pickup="R. Sao Joao 121")
        val repriced=equivalent.copy(price=26.0)
        val differentDestination=equivalent.copy(dropoff="Av. Brasil 43")
        for(current in listOf(changed,repriced,differentDestination))
            assertEquals(current,RideSelection.stabilizeVisualText(current,before))
    }
    @Test fun rejectsDifferentHouseNumberAndChangedFare() {
        assertNull(RideSelection.findUnique(ride(), listOf(ride("Rua São João 121"), ride(price = 26.0))))
    }
    @Test fun usesDestinationToDisambiguateAndRejectsDuplicates() {
        assertEquals(1, RideSelection.findUnique(ride(), listOf(ride(destination = "Rua C 55"), ride())))
        assertNull(RideSelection.findUnique(ride(), listOf(ride(), ride())))
    }
    @Test fun missingTripAndIncompleteIdentityNeverUseOldIndex() {
        assertNull(RideSelection.findUnique(ride(), emptyList()))
        assertNull(RideSelection.findUnique(ride(pickup = ""), listOf(ride(pickup = ""))))
        assertNull(RideSelection.findUnique(ride(price = Double.NaN), listOf(ride())))
    }
    @Test fun evenASingleCandidateMustHaveTheSameDestination() {
        assertNull(RideSelection.findUnique(ride(), listOf(ride(destination = "Rua C, 41"))))
        assertNull(RideSelection.findUnique(ride(), listOf(ride(destination = ""))))
        assertNull(RideSelection.findUnique(ride(destination = ""), listOf(ride())))
    }

    @Test fun unreadableDestinationInAnotherMatchingRowMakesSelectionAmbiguous() {
        assertNull(RideSelection.findUnique(ride(), listOf(ride(), ride(destination = ""))))
    }

    @Test fun approximateEndpointsCannotMatchAnOfferForATap() {
        for (origin in listOf("Vila das Estrelas", "Vila das Estrelas 2,1 km", "Rua das Nuvens")) {
            val approximate = ride(pickup = origin)
            assertNull(RideSelection.findUnique(approximate, listOf(approximate)))
        }
    }
    @Test fun retainedProjectionUsesLatestOrderAndCurrentMetricsOnly() {
        data class Card(val identity: RideSelection.Identity, val rate: Double)
        fun card(n: Int, rate: Double = 1.0) = Card(
            RideSelection.Identity("Rua Origem Teste $n", "Rua Destino Teste $n", 20.0), rate
        )
        val old = listOf(card(1), card(2), card(3))
        val current = listOf(card(3, 3.0), card(4), card(2, 2.0))
        assertEquals(listOf(current[0], current[2]), RideSelection.retainPreviouslyVerified(current, old) { it.identity })
        assertEquals(emptyList<Card>(), RideSelection.retainPreviouslyVerified(listOf(card(4)), old) { it.identity })
        assertEquals(emptyList<Card>(), RideSelection.retainPreviouslyVerified(listOf(card(2), card(2)), old) { it.identity })
    }

    @Test fun directionProgressKeepsUnresolvedSurvivorButDropsOnlyEvaluatedNegative() {
        fun id(name: String) = RideSelection.Identity("Rua Origem $name, 10","Rua Destino $name, 20",20.0)
        val a=id("A"); val b=id("B"); val c=id("C")
        assertEquals(listOf(a,c),RideSelection.mergeDirectionProgress(
            listOf(a,b,c),listOf(c),listOf(a,b),listOf(b,c)) { it })
        assertEquals(listOf(a,b,c),RideSelection.mergeDirectionProgress(
            listOf(a,b,c),listOf(c),listOf(a,b),listOf(c)) { it })
        assertEquals(listOf(a,c),RideSelection.mergeDirectionProgress(
            listOf(a,c),listOf(b,c),listOf(a,b),listOf(b,c)) { it })
    }

    @Test fun heartbeatRestartDirectionWorkerKeepsPreviouslyVerifiedBUntilExplicitDecision() {
        val a=ride(pickup="Rua A, 10");val b=ride(pickup="Rua B, 20")
        val pending=listOf(a,b)
        val initial=RideSelection.retainPreviouslyVerified(pending,listOf(a,b)) { it }
        assertEquals(pending, initial)
        val emptyProgress=RideSelection.mergeDirectionProgress(pending,emptyList(),initial,emptyList()) { it }
        assertEquals(pending,emptyProgress)
        val firstProgress=RideSelection.mergeDirectionProgress(pending,listOf(a),emptyProgress,listOf(a)) { it }
        assertEquals(pending,firstProgress)
        assertEquals(pending,RideSelection.mergeDirectionProgress(pending,pending,firstProgress,pending) { it })
    }
}
