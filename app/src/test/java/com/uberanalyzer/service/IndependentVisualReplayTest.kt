package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.overlay.BorderProjectionLedger
import com.uberanalyzer.overlay.OverlayPositionRecheck
import org.junit.Assert.*
import org.junit.Test

/** Synthetic rows only; replay the queue-to-overlay prefix that the old code
 * uses in publishCapturePreview and the event/deadline handler. */
class IndependentVisualReplayTest {
    private fun row(id:String,index:Int,y:Int=100+index*150,x:Int=20,price:Double=10.0+index,rate:Double=3.0)=
        InDriverRide(id,price=price,pickupAddress="Rua Origem $id, 10",dropoffAddress="Rua Destino $id, 20",
            screenListIndex=index,regionOriginalRowIndex=index,regionCaptureComplete=true,regionIdentityUnique=true,
            farePositionVerified=true,screenRowY=y,screenPriceLeft=x,screenPriceRight=x+60,
            screenPriceTop=y-10,screenPriceBottom=y+10,explicitRatePerKm=rate,fareDismissRateKnown=true)
    private val a=row("A",0);private val b=row("B",1);private val c=row("C",2)
    private val abc=listOf(a,b,c)
    private val scope=BorderProjectionLedger.Scope(7,BorderProjectionLedger.Box(0,0,400,700),"no-filters")
    private fun identity(r:InDriverRide)=RideVisualQueue.key(r)?.let{BorderProjectionLedger.Identity(it.pickup,it.dropoff,it.cents)}
    private fun evidence(rows:List<InDriverRide>)=rows.mapIndexedNotNull { slot,r->
        if(!RideVisualQueue.hasPosition(r)) null
        else BorderProjectionLedger.Evidence(identity(r),r.regionOriginalRowIndex,slot,
            BorderProjectionLedger.Box(r.screenPriceLeft!!,r.screenPriceTop!!,r.screenPriceRight!!,r.screenPriceBottom!!))
    }

    @Test fun movedMiddleCardDoesNotEraseAlreadyIndependentlyReprovedSurvivors() {
        val q=RideVisualQueue<String>()
        val ledger=BorderProjectionLedger()
        val recheck=OverlayPositionRecheck()
        val gate=PreviewActionGate()
        fun apply(rows:List<InDriverRide>,at:Long,complete:Boolean=false):BorderProjectionLedger.Snapshot {
            val projected=q.observe("window",rows,complete,at)
            return if(complete) ledger.replace(scope,evidence(projected.rows),at,at+1)
            else ledger.mergePartial(scope,evidence(projected.rows),projected.rows.map(::identity),
                rows.mapNotNull(::identity),at,1100,at+1)
        }
        assertEquals(3,apply(abc,1000,true).markers.size)
        assertTrue(gate.admit(1000))
        assertFalse(OverlayPositionRecheck.hasReportedMovement(40,0))
        recheck.request(1100)
        gate.invalidate(1100)
        // Independent proof of each survivor arrives while B's row is swiped.
        apply(listOf(a),1150)
        apply(listOf(c),1200)
        val shifted=b.copy(screenPriceLeft=60,screenPriceRight=120)
        val partial=apply(listOf(shifted),1300)
        assertEquals("A/C were independently reproved after the event",listOf(identity(a),identity(c)),partial.markers.map{it.evidence.identity})
        assertEquals(listOf(identity(a),identity(c)),ledger.invalidateBefore(recheck.takeRequiredAt(),1600).markers.map{it.evidence.identity})
        assertFalse(gate.canUseProof(1000));assertFalse(gate.canUseProof(1300))
    }

    @Test fun movedIdentityRenewalDoesNotDependOnReuseOfItsOldPriceBox() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val shifted=b.copy(screenPriceLeft=60,screenPriceRight=120)
        val partial=q.observe("window",listOf(shifted),false,1300L)
        assertTrue("Identity is positively recognized despite changed X",identity(b)!=null && RideVisualQueue.key(b) in partial.present)
        assertEquals(9300L,partial.deadlines[RideVisualQueue.key(b)])
        assertNull("old box may not be used",partial.rows[1].screenRowY)
        assertEquals(9000L,partial.deadlines[RideVisualQueue.key(a)])
    }

    @Test fun noPostEventProofMeansNoMarkerAndVerticalProofCannotResurrect() {
        val ledger=BorderProjectionLedger()
        val expected=abc.map(::identity)
        ledger.replace(scope,evidence(abc),1000,1001)
        val onlyMoved=ledger.mergePartial(scope,emptyList(),expected,listOf(identity(b)!!),1200,1100,1201)
        assertTrue(onlyMoved.markers.isEmpty())
        assertTrue(ledger.invalidateBefore(1100,1600).markers.isEmpty())
        ledger.mergePartial(scope,evidence(abc),expected,abc.mapNotNull(::identity),1700,1100,1701)
        assertTrue(OverlayPositionRecheck.hasReportedMovement(0,40))
        ledger.clear(1800)
        assertTrue(ledger.mergePartial(scope,evidence(abc),expected,abc.mapNotNull(::identity),1700,1800,1850).markers.isEmpty())
    }

    @Test fun priceConflictAndConfirmedReplacementNeverReviveOldRank() {
        val q=RideVisualQueue<String>()
        val ledger=BorderProjectionLedger()
        q.observe("window",abc,true,1000)
        ledger.replace(scope,evidence(abc),1000,1001)
        val changed=b.copy(price=b.price+1)
        val p=q.observe("window",listOf(changed),false,1100)
        val current=ledger.mergePartial(scope,evidence(p.rows),p.rows.map(::identity),listOf(identity(changed)!!),1100,1000,1101,evidence(listOf(changed)))
        assertEquals(listOf(identity(a),identity(c)),current.markers.map{it.evidence.identity})
        val d=row("D",2,price=19.0)
        val next=listOf(a,c.copy(screenListIndex=1,regionOriginalRowIndex=1,screenRowY=250,screenPriceTop=240,screenPriceBottom=260),d)
        val replaced=q.observe("window",next,true,1300)
        assertEquals(listOf("A","C","D"),replaced.rows.map{it.id})
        ledger.replace(scope,evidence(replaced.rows),1300,1301)
        val stale=ledger.mergePartial(scope,evidence(abc),abc.map(::identity),abc.mapNotNull(::identity),1200,1100,1400)
        assertEquals(listOf(identity(a),identity(c),identity(d)),stale.markers.map{it.evidence.identity})
        assertEquals(listOf(0,1,2),stale.markers.map{it.slot})
    }

    @Test fun asyncRankAndValueFilterKeepOnlyIndependentlyVerifiedPositions() {
        val ledger=BorderProjectionLedger()
        ledger.replace(scope,evidence(abc),1000,1001)
        ledger.reconcileRanks(abc.map(::identity),1000,1002)
        val first=ledger.mergePartial(scope,evidence(listOf(a)).map{it.copy(slot=null)},null,listOf(identity(a)!!),1200,1100,1201)
        assertEquals(listOf(identity(a)),first.markers.map{it.evidence.identity})
        // Existing known rank is the map's, not the compacted parser index.
        val cProof=evidence(listOf(c)).map{it.copy(slot=null)}
        val next=ledger.mergePartial(scope,cProof,null,listOf(identity(c)!!),1300,1100,1301)
        assertEquals(listOf(identity(a),identity(c)),next.markers.map{it.evidence.identity})
        assertEquals(listOf(0,2),next.markers.map{it.slot})
        val eligible=CapturePreviewPolicy.valueEligible(listOf(a,b.copy(explicitRatePerKm=1.0),c),true,2.0,false,0.0)
        assertEquals(listOf("A","C"),eligible.map{it.id})
        val changedScope=scope.copy(filterKey="value")
        val filtered=ledger.mergePartial(changedScope,evidence(eligible),eligible.map(::identity),abc.mapNotNull(::identity),1400,1400,1401)
        assertEquals(listOf(0,1),filtered.markers.map{it.slot})
    }

    @Test fun unknownMiddleExpiryKeepsPositivelyProvedPhysicalSlotSeparateFromMapRank() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        q.observe("window",listOf(a,c),false,8500)
        val after=q.observe("window",listOf(a,c),false,9001)
        assertEquals(listOf("A","B","C"),after.rows.map{it.id})
        assertTrue(RideVisualQueue.key(c) in after.present)
        assertEquals("positive current box survives independently",c.screenRowY,after.rows.last().screenRowY)
        assertEquals(2,after.rows.last().regionOriginalRowIndex)
        assertEquals(2,after.rows.last().screenListIndex)
        val moved=c.copy(screenListIndex=1,regionOriginalRowIndex=1,screenRowY=250,screenPriceTop=240,screenPriceBottom=260)
        val verified=q.observe("window",listOf(a,moved,row("D",2)),true,9200)
        assertNotNull(verified.rows[1].screenRowY)
        assertEquals(1,verified.rows[1].regionOriginalRowIndex)
    }

    @Test fun repeatedMiddleContentEventMustNotDiscardRowsFreshlyReprovedAtFixedDeadline() {
        val ledger=BorderProjectionLedger()
        val check=OverlayPositionRecheck()
        val expected=abc.map(::identity)
        ledger.replace(scope,evidence(abc),1000,1001)
        assertTrue(check.request(1100))
        ledger.mergePartial(scope,evidence(listOf(a)),expected,listOf(identity(a)!!),1150,1100,1151)
        val cEvidence=evidence(listOf(c)).map{it.copy(slot=2)}
        ledger.mergePartial(scope,cEvidence,expected,listOf(identity(c)!!),1200,1100,1201)
        // The second event changes only B; original deadline remains t1600.
        assertFalse(check.request(1500))
        assertEquals(1600L,check.graceDeadlineAt())
        // Intermediate partial observation of ONLY B before the fixed deadline.
        val prior=ledger.snapshot().markers
        val movedB=b.copy(screenPriceLeft=60,screenPriceRight=120)
        val intermediate=ledger.mergePartial(scope,emptyList(),expected,listOf(identity(b)!!),
            1520,1500,1521,evidence(listOf(movedB)),check.graceDeadlineAt())
        assertEquals(listOf(identity(a),identity(c)),intermediate.markers.map{it.evidence.identity})
        assertEquals("omission must not renew either proof",prior.map{it.expiresAt},intermediate.markers.map{it.expiresAt})
        var reads=0
        val requiredAt=check.finishWithRevalidation{boundary->
            reads++
            assertEquals(1500L,boundary)
            assertEquals(0L,check.graceDeadlineAt())
            // One positive fresh proof within the same fixed deadline.
            ledger.mergePartial(scope,evidence(listOf(a))+cEvidence,expected,listOf(identity(a)!!,identity(c)!!),
                1600,boundary,1600)
        }
        assertEquals(1,reads)
        assertEquals(1500L,requiredAt)
        assertEquals(listOf(identity(a),identity(c)),ledger.invalidateBefore(requiredAt,1600).markers.map{it.evidence.identity})
        assertEquals(0L,check.finishWithRevalidation{fail("deadline prolonged")})
        assertTrue(check.request(1700))
        assertEquals(1700L,check.finishWithRevalidation{error("provider unavailable")})
        assertTrue(ledger.invalidateBefore(1700,2200).markers.isEmpty())
    }

    @Test fun fixedGraceCannotKeepContradictedExpiredRecoloredOrForeignBoxes() {
        val expected=abc.map(::identity)
        val ledger=BorderProjectionLedger()
        val check=OverlayPositionRecheck()
        ledger.replace(scope,evidence(abc),1000,1001)
        check.request(1100)
        // Replacement physically overlaps A: old A must disappear immediately.
        val collision=b.copy(screenRowY=a.screenRowY,screenPriceTop=a.screenPriceTop,
            screenPriceBottom=a.screenPriceBottom,screenPriceLeft=a.screenPriceLeft,screenPriceRight=a.screenPriceRight)
        val collided=ledger.mergePartial(scope,emptyList(),expected,listOf(identity(b)!!),1200,1100,1201,
            evidence(listOf(collision)),check.graceDeadlineAt())
        assertEquals(listOf(identity(c)),collided.markers.map{it.evidence.identity})
        assertEquals(5500L,collided.markers.single().expiresAt)
        // Map changes color rank: not even grace can keep C's old rank.
        val rankChanged=ledger.mergePartial(scope,emptyList(),listOf(identity(a),identity(c)),emptyList(),1250,1100,1251,
            emptyList(),check.graceDeadlineAt())
        assertTrue(rankChanged.markers.isEmpty())
        ledger.replace(scope,evidence(abc),1260,1261)
        val repriced=a.copy(price=a.price+1)
        val priceChanged=ledger.mergePartial(scope,emptyList(),expected,listOf(identity(repriced)!!),1300,1290,1301,
            evidence(listOf(repriced)),check.graceDeadlineAt())
        assertEquals(listOf(identity(b),identity(c)),priceChanged.markers.map{it.evidence.identity})
        // Window/filter mismatch and actual movement are never grace cases.
        assertTrue(ledger.mergePartial(scope.copy(filterKey="other"),emptyList(),expected,emptyList(),1350,1340,1351,
            emptyList(),check.graceDeadlineAt()).markers.isEmpty())
        check.cancel();ledger.clear(1400)
        assertEquals(0L,check.graceDeadlineAt())
        assertTrue(ledger.mergePartial(scope,emptyList(),expected,emptyList(),1450,1400,1451,
            emptyList(),check.graceDeadlineAt()).markers.isEmpty())
        // Geometry TTL may expire before the fixed deadline.
        val short=BorderProjectionLedger(150)
        short.replace(scope,evidence(abc),1000,1001)
        check.request(1100)
        assertTrue(short.mergePartial(scope,emptyList(),expected,emptyList(),1170,1100,1171,
            emptyList(),check.graceDeadlineAt()).markers.isEmpty())
    }

    @Test fun graceNeverExtendsPastFixedDeadlineEvenIfNewObservationOmitsAllRows() {
        val ledger=BorderProjectionLedger()
        val check=OverlayPositionRecheck()
        val expected=abc.map(::identity)
        val previous=ledger.replace(scope,evidence(abc),1000,1001).markers
        check.request(1100);assertFalse(check.request(1590))
        val within=ledger.mergePartial(scope,emptyList(),expected,emptyList(),1595,1590,1599,
            emptyList(),check.graceDeadlineAt())
        assertEquals(previous,within.markers)
        val expired=ledger.mergePartial(scope,emptyList(),expected,emptyList(),1600,1590,1600,
            emptyList(),check.graceDeadlineAt())
        assertTrue(expired.markers.isEmpty())
        assertEquals(1590L,check.finishWithRevalidation{error("no current proof")})
        assertTrue(ledger.invalidateBefore(1590,1601).markers.isEmpty())
        assertEquals(0L,check.graceDeadlineAt())
    }
}
