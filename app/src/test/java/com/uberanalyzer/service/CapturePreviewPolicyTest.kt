package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CapturePreviewPolicyTest {
    private fun ride(id: String, index: Int, price: Double, incomplete: Boolean = false, trailing: Boolean = false,
        rate: Double? = 3.0) = InDriverRide(
        id = id, price = price, pickupAddress = "Rua Origem $id, 100",
        dropoffAddress = if (incomplete) "" else "Rua Destino $id, 200",
        screenListIndex = index, regionOriginalRowIndex = index, screenRowY = 100 + index * 100,
        screenPriceLeft = 35, screenPriceRight = 95, screenPriceTop = 90 + index * 100,
        screenPriceBottom = 110 + index * 100, regionIdentityUnique = true,
        regionCaptureComplete = !trailing, farePositionVerified = true,
        explicitRatePerKm = rate, fareDismissRateKnown = rate != null, earningsPerKm = rate ?: 1.0
    )

    @Test fun replacementProjectionIsDeliveredBeforeBlockedAvatarAndRecovery() {
        val old = listOf(ride("A",0,32.0),ride("B",1,16.0),ride("C",2,52.0))
        val current = listOf(ride("A",0,32.0,trailing=true),ride("C",1,52.0,trailing=true),
            ride("D",2,65.0,incomplete=true,trailing=true))
        val enteredEnrichment = CountDownLatch(1)
        val release = CountDownLatch(1)
        val available = CountDownLatch(1)
        var projected = old
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<List<InDriverRide>> {
                CapturePreviewPolicy.publishBeforeEnrichment(current, onReady = { text ->
                    assertTrue(CapturePreviewPolicy.hasStableRows(text, text, 3, requireComplete = false))
                    projected = text
                    available.countDown()
                }) { ride ->
                    if (ride.id == "A") { enteredEnrichment.countDown(); release.await() }
                    ride.copy(passengerPhoto = "enriched")
                }
            }
            assertTrue("projection before any blocked photo", available.await(1, TimeUnit.SECONDS))
            assertTrue(enteredEnrichment.await(1, TimeUnit.SECONDS))
            assertFalse(result.isDone)
            assertEquals(listOf(32.0,52.0,65.0), projected.map { it.price })
            assertEquals(listOf(0,1,2), projected.map { it.screenListIndex })
            assertFalse(projected.any { it.price == 16.0 })
            assertEquals("",projected[2].dropoffAddress)
            release.countDown()
            assertTrue(result.get(1, TimeUnit.SECONDS).all { it.passengerPhoto == "enriched" })
        } finally { release.countDown(); worker.shutdownNow() }
    }

    @Test fun clippedTailCannotBlockThreeStableVisualRowsButMissingOriginalPositionCannotBeInvented() {
        val rows = listOf(ride("A",0,32.0,trailing=true),ride("C",1,52.0,trailing=true),
            ride("D",2,65.0,incomplete=true,trailing=true))
        assertTrue(CapturePreviewPolicy.hasStableRows(rows,rows,3,requireComplete=false))
        assertFalse(CapturePreviewPolicy.hasStableRows(rows,rows,3,requireComplete=true))
        assertFalse(CapturePreviewPolicy.hasStableRows(rows.take(2),rows.take(2),3,requireComplete=false))
        val gap = rows.mapIndexed { i,r -> if(i==1) r.copy(regionOriginalRowIndex=2) else r }
        assertFalse(CapturePreviewPolicy.hasStableRows(gap,gap,3,requireComplete=false))
        val ambiguous = rows.mapIndexed { i,r -> if(i==1) r.copy(regionIdentityUnique=false) else r }
        assertFalse(CapturePreviewPolicy.hasStableRows(ambiguous,ambiguous,3,requireComplete=false))
        assertFalse(CapturePreviewPolicy.hasStableRows(emptyList(),emptyList(),3,requireComplete=false))
    }

    @Test fun sameFareBadgeRuleRejectsOnlyKnownBelowMinimumAndPreservesOrder() {
        val rows = listOf(ride("A",0,32.0,rate=3.0),ride("B",1,16.0,rate=1.8),ride("C",2,52.0,rate=null))
        assertEquals(listOf(32.0,52.0), CapturePreviewPolicy.valueEligible(rows,true,2.0,false,0.0).map { it.price })
        assertEquals(rows,CapturePreviewPolicy.valueEligible(rows,false,2.0,false,0.0))
        assertEquals(rows,CapturePreviewPolicy.valueEligible(rows,true,1.8,false,0.0))
        assertEquals(rows,CapturePreviewPolicy.valueEligible(rows,true,2.0,true,1.8))
    }

    @Test fun retiringOldActivityCannotDisableTheNewVisiblePane() {
        val first = Any()
        val second = Any()
        try {
            CapturePreviewWatch.set(first,true)
            CapturePreviewWatch.set(second,true)
            CapturePreviewWatch.set(first,false)
            assertTrue(CapturePreviewWatch.visible)
            CapturePreviewWatch.set(second,false)
            assertFalse(CapturePreviewWatch.visible)
        } finally { CapturePreviewWatch.set(first,false); CapturePreviewWatch.set(second,false) }
    }

    @Test fun unchangedNodeReadDoesNotRevokeDefinitiveOcrBecauseOfPixelOrMissingFieldDifferences() {
        val previous = listOf(ride("A",0,32.0),ride("B",1,16.0),ride("C",2,52.0))
        val same = previous.map { it.copy(screenRowY = it.screenRowY!! + 4, totalDistanceKm = 9.1,
            earningsPerKm = 2.9, dropoffAddress = "") }
        assertFalse(CapturePreviewPolicy.hasNewVisualEvidence(previous,same))
        assertTrue(CapturePreviewPolicy.hasNewVisualEvidence(previous,same.mapIndexed { i,r ->
            if(i==1) r.copy(price=52.0) else r
        }))
        assertTrue(CapturePreviewPolicy.hasNewVisualEvidence(previous,previous.mapIndexed { i,r ->
            if(i==1) r.copy(dropoffAddress="Rua Alternativa, 400") else r
        }))
        assertFalse("omitted tail alone is not a queue change", CapturePreviewPolicy.hasNewVisualEvidence(previous,previous.take(2)))
    }

    @Test fun returningToPreviousPreviewAfterDefinitiveChangeIsNotSuppressed() {
        val dedup = CapturePreviewDedup()
        val b = CapturePreviewPolicy.visualSignature(listOf(ride("B",0,16.0)))
        dedup.record(b,1000L)
        assertTrue(dedup.isRecent(b,1200L))
        // A -> preview B -> definitive C -> B again, all within the short dedup window.
        dedup.clear()
        assertFalse(dedup.isRecent(b,1400L))
        dedup.record(b,1400L)
        assertFalse(dedup.isRecent(b,4000L))
    }

    @Test fun newerPreviewInvalidatesActionableOldQueueEvenWithinOrdinaryFreshnessTolerance() {
        val gate = PreviewActionGate()
        val oldCapture = 1000L
        val preview = 1100L
        assertTrue(gate.admit(oldCapture))
        assertTrue(gate.canUseProof(oldCapture))
        assertTrue(RideSelection.isFresh(oldCapture,1200L,preview))
        gate.invalidate(preview)
        assertFalse("old visual-only scan cannot replace newer native outline",gate.canProject(oldCapture))
        assertTrue("same-time visual is still not gesture authorization",gate.canProject(preview))
        assertFalse("old row cannot authorize swipe or outline",gate.canUseProof(oldCapture))
        assertFalse("preview itself cannot grant permission",gate.canUseProof(preview))
        assertFalse(gate.admit(oldCapture))
        assertTrue(gate.admit(preview))
        assertTrue(gate.canUseProof(preview))
        assertFalse(gate.canUseProof(oldCapture))
    }

    @Test fun pruneDeltaCannotExtendPreviewAndFinalCannotBeExpired() {
        val expiry = CapturePreviewExpiry()
        val first = expiry.begin()
        // A removal-only delta changes capture time, not this independent token.
        assertTrue(expiry.canExpire(first,previewActive=true))
        assertFalse(expiry.canExpire(first,previewActive=false))
        val next = expiry.begin()
        assertFalse(expiry.canExpire(first,previewActive=true))
        assertTrue(expiry.canExpire(next,previewActive=true))
    }

    @Test fun staleOrUncertainPreviewNeverPublishes() {
        fun allowed(now:Long=1200L, invalidated:Long=1000L, epoch:Long=5L, active:Boolean=true,
            window:Boolean=true, gesture:Boolean=false, selection:Boolean=false) =
            CapturePreviewPolicy.canPublish(1000L,now,invalidated,5L,epoch,active,window,gesture,selection)
        assertTrue(allowed())
        assertFalse(allowed(now=7000L))
        assertFalse(allowed(invalidated=1800L))
        assertFalse(allowed(epoch=6L))
        assertFalse(allowed(active=false))
        assertFalse(allowed(window=false))
        assertFalse(allowed(gesture=true))
        assertFalse(allowed(selection=true))
    }
}
