package com.uberanalyzer.overlay

import org.junit.Assert.*
import org.junit.Test

class BorderProjectionLedgerTest {
    private val scope = BorderProjectionLedger.Scope(7, BorderProjectionLedger.Box(0,0,400,700), "no-filters")
    private fun row(id: String, slot: Int?, original: Int = slot ?: 0, y: Int = 70 + original * 160) =
        BorderProjectionLedger.Evidence(BorderProjectionLedger.Identity("origin-$id","destination-$id",2000L + id[0].code),
            original, slot, BorderProjectionLedger.Box(20,y,90,y+30))

    @Test fun removingBottomAndPartialNewCaptureKeepFirstTwoAcrossOriginalDeadline() {
        val ledger = BorderProjectionLedger()
        val a=row("A",0); val b=row("B",1); val c=row("C",2)
        assertEquals(3,ledger.replace(scope,listOf(a,b,c),1000,1050).markers.size)
        val retained=ledger.retain(scope,listOf(a,b),3000,3050).markers
        assertEquals(listOf(a.identity,b.identity),retained.map { it.evidence.identity })
        assertEquals(listOf(0,1),retained.map { it.slot })
        assertEquals(2,ledger.expire(5501).markers.size)
        val d=row("D",2)
        val completed=ledger.replace(scope,listOf(a,b,d),6000,6050).markers
        assertEquals(listOf(a.identity,b.identity,d.identity),completed.map { it.evidence.identity })
    }

    @Test fun partialCannotRecolorOrResurrectAnOldIdentityAfterTopMoved() {
        val ledger=BorderProjectionLedger(); val a=row("A",0); val b=row("B",1); val c=row("C",2)
        ledger.replace(scope,listOf(a,b,c),1000,1050)
        val moved=listOf(row("D",0),row("A",1),row("B",2))
        assertTrue(ledger.retain(scope,moved,2000,2050).markers.isEmpty())
        assertTrue(ledger.replace(scope,listOf(a,b,c),1500,2100).markers.isEmpty())
        assertEquals(listOf(0,1,2),ledger.replace(scope,moved,2200,2250).markers.map { it.slot })
    }

    @Test fun scopeAndAmbiguousIdentityFailClosedAndExpiredEvidenceCannotExtendLifetime() {
        val ledger=BorderProjectionLedger(); val a=row("A",0); val b=row("B",1)
        ledger.replace(scope,listOf(a,b),1000,1050)
        assertEquals(1,ledger.retain(scope,listOf(a,a,b),2000,2050).markers.size)
        assertTrue(ledger.retain(scope.copy(filterKey="region"),listOf(a,b),2500,2550).markers.isEmpty())
        assertTrue(ledger.replace(scope,listOf(a,b),1500,6100).markers.isEmpty())
    }

    @Test fun asyncPendingProofOnlyKeepsExactExistingOriginalRow() {
        val ledger=BorderProjectionLedger(); val a=row("A",0,1); val b=row("B",1,2)
        ledger.replace(scope,listOf(a,b),1000,1050)
        val retained=ledger.retain(scope,listOf(row("A",null,1),row("B",null,3)),2000,2050).markers
        assertEquals(listOf(a.identity),retained.map { it.evidence.identity })
        assertEquals(0,retained.single().slot)
        ledger.replace(scope,listOf(a,b),2100,2150)
        // Without a newly committed async map rank, never keep B green after
        // the first (cyan) accepted offer has disappeared.
        assertTrue(ledger.retain(scope,listOf(row("B",null,2)),2200,2250).markers.isEmpty())
    }

    @Test fun unreadRowsDoNotRefreshOrProveRemovalButFilterChangeClears() {
        val ledger=BorderProjectionLedger(); val a=row("A",0); val b=row("B",1)
        ledger.replace(scope,listOf(a,b),1000,1050)
        assertTrue("current box proof missing: no stale marker",ledger.retain(scope,null,2000,2050).markers.isEmpty())
        assertTrue(ledger.expire(5501).markers.isEmpty())
        ledger.replace(scope,listOf(a,b),6000,6050)
        assertTrue(ledger.retain(scope.copy(filterKey="value"),null,6100,6150).markers.isEmpty())
    }
    @Test fun deletionScrollWithoutMovementRechecksRatherThanClearingAll() {
        val check=OverlayPositionRecheck()
        assertFalse(OverlayPositionRecheck.hasReportedMovement(-1,-1))
        assertFalse(OverlayPositionRecheck.hasReportedMovement(0,-1))
        assertTrue(OverlayPositionRecheck.hasReportedMovement(0,-30))
        assertFalse("horizontal swipe must revalidate boxes without globally clearing survivors", OverlayPositionRecheck.hasReportedMovement(2,-1))
        assertTrue(check.request(1000L))
        assertFalse("repeated events must not extend first deadline", check.request(1100L))
        check.proof(1200L)
        assertFalse(check.shouldClear())
        assertTrue(check.request(1300L))
        assertTrue(check.shouldClear())
        assertFalse(check.shouldClear())
    }

    @Test fun stationaryOmissionRetiresOnlyUnprovedBoxEvenWithoutScroll() {
        val ledger=BorderProjectionLedger()
        val a=row("A",0); val b=row("B",1); val c=row("C",2)
        ledger.replace(scope,listOf(a,b,c),1000,1050)
        val partial=ledger.replace(scope,listOf(a,c),2000,2050)
        assertEquals(listOf(a.identity,c.identity),partial.markers.map { it.evidence.identity })
        val renewed=ledger.replace(scope,listOf(a,b,c),2100,2150)
        assertEquals(listOf(a.identity,b.identity,c.identity),renewed.markers.map { it.evidence.identity })
    }
    @Test fun suspectedMovementDeadlineKeepsRowsIndependentlyReprovedSinceEvent() {
        val ledger=BorderProjectionLedger()
        val a=row("A",0); val b=row("B",1)
        ledger.replace(scope,listOf(a,b),1000,1050)
        ledger.replace(scope,listOf(a),1200,1250)
        assertEquals(listOf(a.identity),ledger.invalidateBefore(1100,1600).markers.map { it.evidence.identity })
        assertEquals(listOf(a.identity),ledger.replace(scope,listOf(a,b),1050,1650).markers.map { it.evidence.identity })
    }

    @Test fun middlePresenceExpiryCannotLeaveSurvivorInOldColor() {
        val ledger=BorderProjectionLedger()
        val a=row("A",0);val b=row("B",1);val c=row("C",2)
        ledger.replace(scope,listOf(a,b,c),1000,1050)
        ledger.replace(scope,listOf(a,c),8000,8050)
        val pruned=ledger.reconcileRanks(listOf(a.identity,c.identity),1000,9001)
        assertEquals(listOf(a.identity),pruned.markers.map { it.evidence.identity })
        assertEquals(listOf(a.identity),ledger.replace(scope,listOf(a,c),8000,9050).markers.map { it.evidence.identity })
        val reordered=ledger.replace(scope,listOf(a,c.copy(slot=1)),9100,9150)
        assertEquals(listOf(0,1),reordered.markers.map { it.slot })
    }

    @Test fun farePruneAndDirectionNegativeRemoveOnlyIncorrectCurrentRanks() {
        val ledger=BorderProjectionLedger()
        val a=row("A",0);val b=row("B",1);val c=row("C",2)
        ledger.replace(scope,listOf(a,b,c),1000,1050)
        // A is rejected asynchronously: B/C will use slots 0/1 immediately.
        assertTrue(ledger.reconcileRanks(listOf(b.identity,c.identity),1000,1500).markers.isEmpty())
        // A stale same-capture overlay must not restore the wrong ranks.
        assertTrue(ledger.replace(scope,listOf(a,b,c),1000,1550).markers.isEmpty())
        val correct=ledger.replace(scope,listOf(b.copy(slot=0),c.copy(slot=1)),1600,1650)
        assertEquals(listOf(0,1),correct.markers.map { it.slot })
        // A correct current overlay published before the map must be preserved.
        assertEquals(correct.markers,ledger.reconcileRanks(listOf(b.identity,c.identity),1600,1700).markers)
        // Region proof can exclude just the trailing slot without changing B's color.
        assertEquals(listOf(b.identity),ledger.reconcileRanks(listOf(b.identity),1600,1750).markers.map { it.evidence.identity })
    }
}
