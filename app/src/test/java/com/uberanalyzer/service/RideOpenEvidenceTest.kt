package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import org.junit.Assert.*
import org.junit.Test

class RideOpenEvidenceTest {
    private val window = RideOpenEvidence.Window(0, 0, 500, 1000)
    private fun row(i: Int, name: Int = i, price: Double = 20.0 + name) = InDriverRide(
        id = "row$name", price = price, pickupAddress = "Rua Origem Teste ${name+10}",
        dropoffAddress = "Rua Destino Teste ${name+20}", screenListIndex = i, regionOriginalRowIndex = i,
        screenRowY = 70 + i*140, screenPriceTop = 50+i*140, screenPriceBottom = 90+i*140,
        screenPriceLeft = 30, screenPriceRight = 110, regionIdentityUnique = true,
        regionCaptureComplete = false, farePositionVerified = true, selectionPriceLabelVerified = true
    )
    private fun identity(ride: InDriverRide) = RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price)

    @Test fun samsungOriginalListDoesNotRequireAnalyzerAccessibilityRootOrExactDecorBoundary() {
        // Native Analyzer pane is usable even when Samsung's accessibility root is absent.
        // A small divider/decor overlap is not evidence of a blocking window.
        val analyzer = RideOpenEvidence.Window(495,0,1000,1000)
        val original = RideOpenEvidence.Pane(12, window)
        assertEquals(original, RideOpenEvidence.selectPane(analyzer,listOf(original)))
        val rows = listOf(row(0),row(1),row(2),row(3).copy(dropoffAddress="",screenRowY=null))
        val labels = listOf(
            com.uberanalyzer.parser.RideCardLayout.Line("Online",40,4,100,28),
            com.uberanalyzer.parser.RideCardLayout.Line("Pedidos de viagem",20,920,165,945),
            com.uberanalyzer.parser.RideCardLayout.Line("Demanda",180,920,260,945),
            com.uberanalyzer.parser.RideCardLayout.Line("Desempenho",275,920,360,945)
        )
        assertTrue(RideOpenEvidence.listContext(labels,rows))
        val tap = RideOpenEvidence.plan(identity(rows[2]),rows,window)!!
        assertEquals(RideOpenEvidence.Tap(70f,350f),tap)
        assertTrue(RideOpenEvidence.tapOutsideAnalyzer(tap,analyzer))
        assertFalse(RideOpenEvidence.tapOutsideAnalyzer(RideOpenEvidence.Tap(497f,350f),analyzer))
        assertFalse(RideOpenEvidence.listContext(labels+labels[0].copy(text="Detalhes da corrida"),rows))
    }

    @Test fun paneMustBeUniqueAndSeparateEvenWhenBoundsOverlapSlightly() {
        val a = RideOpenEvidence.Window(500,0,1000,1000)
        val original = RideOpenEvidence.Pane(12,window)
        assertNull(RideOpenEvidence.selectPane(a,emptyList()))
        assertNull(RideOpenEvidence.selectPane(a,listOf(original,original.copy(id=13))))
        assertNull(RideOpenEvidence.selectPane(a,listOf(original.copy(bounds=RideOpenEvidence.Window(0,0,1000,1000)))))
        assertNull(RideOpenEvidence.selectPane(a,listOf(original.copy(bounds=RideOpenEvidence.Window(700,0,1000,1000)))))
        val reversed = RideOpenEvidence.Pane(13,a)
        assertEquals(reversed,RideOpenEvidence.selectPane(window,listOf(reversed)))
        val below = RideOpenEvidence.Pane(14,RideOpenEvidence.Window(0,495,1000,1000))
        assertEquals(below,RideOpenEvidence.selectPane(RideOpenEvidence.Window(0,0,1000,500),listOf(below)))
    }

    @Test fun selectedOfferIsIndependentOfAnUnrelatedClippedFourthCard() {
        val target = row(2)
        val rows = listOf(row(0),row(1),target,row(3).copy(dropoffAddress="",screenRowY=null))
        assertEquals(RideOpenEvidence.Tap(70f,350f),RideOpenEvidence.plan(identity(target),rows,window))
    }

    @Test fun newOrderUsesNewPriceLabelPositionNotOldIndexOrWindowCenter() {
        val target = row(1)
        val moved = row(0,name=1)
        val rows = listOf(moved,row(1,name=0))
        assertEquals(RideOpenEvidence.Tap(70f,70f),RideOpenEvidence.plan(identity(target),rows,window))
        assertNull(RideOpenEvidence.plan(identity(target),listOf(row(0,name=0)),window))
    }

    @Test fun exactOriginalTextMayBeStreetWithoutNumberOrAnAreaButNeverAnIncompleteIdentity() {
        val approximate = row(0).copy(pickupAddress="Vila das Estrelas",dropoffAddress="Rua das Nuvens")
        assertNotNull(RideOpenEvidence.plan(identity(approximate),listOf(approximate),window))
        val incomplete = approximate.copy(dropoffAddress="")
        assertNull(RideOpenEvidence.plan(identity(incomplete),listOf(incomplete),window))
        assertNull(RideSelection.findUnique(identity(approximate), listOf(identity(approximate))))
    }

    @Test fun duplicatesPartialSameFareAndUnsafePriceGeometryCannotTap() {
        val target=row(0)
        assertNull(RideOpenEvidence.plan(identity(target),listOf(target,row(1,name=0)),window))
        assertNull(RideOpenEvidence.plan(identity(target),listOf(target,row(1,price=target.price).copy(pickupAddress="",dropoffAddress="")),window))
        assertNull(RideOpenEvidence.plan(identity(target),listOf(target.copy(selectionPriceLabelVerified=false)),window))
        assertNull(RideOpenEvidence.plan(identity(target),listOf(target.copy(screenPriceBottom=500)),window))
        assertNull(RideOpenEvidence.plan(identity(target),listOf(target.copy(screenPriceLeft=-10)),window))
    }

    @Test fun userChoiceRequiresCaptureAfterTapAndNoContentOrViewportChange() {
        assertTrue(RideOpenEvidence.fresh(1000,1100,1000,1200,4,4,9,9))
        assertFalse(RideOpenEvidence.fresh(1101,1100,1000,1200,4,4,9,9))
        assertFalse(RideOpenEvidence.fresh(1000,1100,1101,1200,4,4,9,9))
        assertFalse(RideOpenEvidence.fresh(1000,1100,1000,1200,4,5,9,9))
        assertFalse(RideOpenEvidence.fresh(1000,1100,1000,1200,4,4,9,10))
    }

    @Test fun listContextNeedsHeaderOrDistinctCompleteRowsAndRejectsDetails() {
        val target = row(0)
        val header = com.uberanalyzer.parser.RideCardLayout.Line("Minhas corridas", 10, 5, 200, 30)
        val details = com.uberanalyzer.parser.RideCardLayout.Line("Detalhes da corrida", 10, 5, 240, 30)
        val proposal = com.uberanalyzer.parser.RideCardLayout.Line("Confirmar oferta", 10, 150, 210, 190)
        assertTrue(RideOpenEvidence.listContext(listOf(header), listOf(target)))
        assertFalse(RideOpenEvidence.listContext(emptyList(), listOf(target)))
        assertTrue(RideOpenEvidence.listContext(emptyList(), listOf(target, row(1))))
        assertFalse(RideOpenEvidence.listContext(listOf(details), listOf(target)))
        assertFalse(RideOpenEvidence.listContext(listOf(header, proposal), listOf(target,row(1))))
        assertFalse(RideOpenEvidence.listContext(listOf(header.copy(text="Minhas corridas Detalhes da corrida")), listOf(target,row(1))))
        assertFalse(RideOpenEvidence.listContext(listOf(header, proposal.copy(text="Valor confirmar oferta")), listOf(target,row(1))))
        assertFalse(RideOpenEvidence.listContext(emptyList(), listOf(target, row(1).copy(dropoffAddress=""))))
    }

    @Test fun onlyProvenOwnNontouchableBorderMayBeIgnoredAboveTap() {
        fun layer(above: Boolean = true, contains: Boolean = true, own: Boolean = false) =
            RideOpenEvidence.Obstruction(above,contains,own)
        assertTrue(RideOpenEvidence.clearWindow(listOf(layer(own=true),layer(above=false),layer(contains=false))))
        assertFalse(RideOpenEvidence.clearWindow(listOf(layer())))
        assertFalse(RideOpenEvidence.clearWindow(listOf(layer(own=true),layer())))
    }
}
