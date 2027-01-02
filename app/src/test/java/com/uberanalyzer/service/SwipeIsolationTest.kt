package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.overlay.BorderProjectionLedger
import com.uberanalyzer.overlay.OverlayPositionRecheck
import com.uberanalyzer.parser.RideCardLayout
import com.uberanalyzer.parser.RideCardLayout.Line
import com.uberanalyzer.parser.RideParser
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class SwipeIsolationTest {
    private val scope = BorderProjectionLedger.Scope(7, BorderProjectionLedger.Box(0, 0, 400, 700), "no-filters")
    private fun fixture() = listOf("Azul", "Verde", "Lilas").flatMapIndexed { i, n ->
        val y = 100 + i * 160
        listOf(
            Line("R$ 22", 20, y, 80, y + 20),
            Line("R$ 3/km", 125, y, 210, y + 20),
            Line("Rua Origem $n, 10", 40, y + 30, 280, y + 46),
            Line("1 km", 315, y + 30, 375, y + 46),
            Line("Rua Destino $n, 20", 40, y + 55, 280, y + 71),
            Line("4 km", 315, y + 55, 375, y + 71),
            Line("★ 4,9 (32)", 24, y + 85, 125, y + 100),
            Line("Agora mesmo", 270, y + 85, 375, y + 100)
        )
    }
    private fun group(lines: List<Line>) = RideCardLayout.group(lines).map { indices -> indices.map(lines::get) }
    private fun id(r: InDriverRide) = RideVisualQueue.key(r)?.let { BorderProjectionLedger.Identity(it.pickup, it.dropoff, it.cents) }
    private fun evidence(rows: List<InDriverRide>) = rows.mapIndexedNotNull { slot, r ->
        if (!RideVisualQueue.hasPosition(r)) null else BorderProjectionLedger.Evidence(id(r), r.regionOriginalRowIndex, slot,
            BorderProjectionLedger.Box(r.screenPriceLeft!!, r.screenPriceTop!!, r.screenPriceRight!!, r.screenPriceBottom!!))
    }
    @Test fun horizontalSwipeWithOnlyFareAnchorClippedKeepsStationaryCardProof() {
        val original = fixture()
        val rows = RideParser.parsePositionedNodeLines(original)
        assertEquals(3, rows.size)
        val cache = PositionedCardVisualProof<String>()
        cache.remember("window", PositionedCardVisualProof.build(rows, group(original), 1000), 1000)
        assertEquals(3, cache.revalidate("window", group(original), 1001).size)
        val queue = RideVisualQueue<String>()
        val overlay = BorderProjectionLedger()
        val gate = PreviewActionGate()
        val recheck = OverlayPositionRecheck()
        val first = queue.observe("window", rows, true, 1001)
        overlay.replace(scope, evidence(first.rows), 1001, 1001)
        gate.admit(1001)
        // The original card's price/rate are temporarily clipped by the swipe;
        // its other nodes remain visible. The upper/lower cards are unchanged.
        val middlePartial = original.filterNot { it.top == 260 }.map {
            if (it.top in 261 until 420) it.copy(left = it.left + 8, right = it.right + 8) else it
        }
        assertFalse(OverlayPositionRecheck.hasReportedMovement(8, 0))
        assertFalse(OverlayPositionRecheck.hasReportedMovement(8, 2))
        assertFalse(OverlayPositionRecheck.hasReportedMovement(-8, -2))
        assertFalse(OverlayPositionRecheck.hasReportedMovement(0, 2))
        assertTrue(OverlayPositionRecheck.hasReportedMovement(2, 8))
        gate.invalidate(1100)
        recheck.request(1100)
        val boundary = recheck.finishWithRevalidation { at ->
            val current = cache.revalidate("window", group(middlePartial), 1600)
            val snapshot = queue.observe("window", current, false, 1600)
            overlay.mergePartial(scope, evidence(snapshot.rows), snapshot.rows.map(::id), current.mapNotNull(::id),
                1600, at, 1600)
        }
        val after = overlay.invalidateBefore(boundary, 1600)
        assertEquals(listOf(id(rows[0]), id(rows[2])), after.markers.map { it.evidence.identity })
        assertFalse(gate.canUseProof(1001))
        // The swipe is canceled: no actual membership change.
        val returned = cache.revalidate("window", group(original), 1700)
        val final = queue.observe("window", returned, false, 1700)
        assertEquals(rows.map(::id), final.rows.map(::id))
    }

    @Test fun heldSwipeAndReturnKeepAllMapIdentitiesAndTwoStationaryContours() {
        val original=fixture()
        val rows=RideParser.parsePositionedNodeLines(original)
        assertEquals(3,rows.size)
        val keys=rows.mapNotNull{RideVisualQueue.key(it)}
        val cache=PositionedCardVisualProof<String>()
        cache.remember("window",PositionedCardVisualProof.build(rows,group(original),1000),1000)
        val queue=RideVisualQueue<String>()
        val overlay=BorderProjectionLedger()
        val gate=PreviewActionGate()
        val recheck=OverlayPositionRecheck()
        var projection=queue.observe("window",rows,true,1000)
        overlay.replace(scope,evidence(projection.rows),1000,1000)
        gate.admit(1000)
        var displayed=rows.map{row->row to VisualPresenceRefresh.State(9000L,true)}
        val trace=JSONArray()
        fun emit(at:Long,reason:String) {
            val payload=JSONArray()
            displayed.forEach{(row,state)->
                val index=keys.indexOf(RideVisualQueue.key(row))
                val lat=-23.2-index*.01
                payload.put(JSONObject().put("pickup",row.pickupAddress).put("dropoff",row.dropoffAddress).put("price",row.price)
                    .put("pLat",lat).put("pLng",-46.2).put("dLat",lat-.005).put("dLng",-46.205)
                    .put("analysisPending",VisualPresenceRefresh.analysisPending(true,state.fresh)))
            }
            trace.put(JSONObject().put("at",at).put("reason",reason).put("map",payload))
        }
        emit(1000,"initial")
        val partial=original.filterNot{it.top==260}.map{
            if(it.top in 261 until 420)it.copy(left=it.left+8,right=it.right+8)else it
        }
        // Longer than both previous presence/geometry deadlines.
        for(t in 1100L..13200L step 500) {
            gate.invalidate(t)
            assertTrue(recheck.request(t))
            val boundary=recheck.finishWithRevalidation { at->
                val sampleAt=t+500
                val proved=cache.revalidate("window",group(partial),sampleAt)
                val membership=cache.revalidateMembership("window",partial,sampleAt)
                assertEquals(keys.toSet(),membership)
                val parsed=RideParser.parsePositionedNodeLines(partial)
                val current=PositionedCardVisualProof.mergeLocalProofs(parsed,proved)
                projection=queue.observe("window",current,false,sampleAt,observedMembership=membership)
                assertEquals(keys,projection.rows.mapNotNull{RideVisualQueue.key(it)})
                val broadcast=JSONArray(VisualPresenceRefresh.projectionJson(projection,projection.rows,sampleAt))
                val proofs=(0 until broadcast.length()).map{broadcast.getJSONObject(it)}
                displayed=displayed.map{(row,previous)->
                    val proposed=VisualPresenceRefresh.matchingProof(proofs,row.pickupAddress,row.dropoffAddress,row.price)
                    row to VisualPresenceRefresh.merge(previous,proposed,sampleAt)
                }.filter{it.second.expiresAt>sampleAt}
                assertEquals("map identities t="+sampleAt,keys,displayed.mapNotNull{RideVisualQueue.key(it.first)})
                assertTrue(displayed.all{!VisualPresenceRefresh.analysisPending(true,it.second.fresh)})
                emit(sampleAt,"horizontal-partial")
                assertEquals(setOf(keys[0],keys[2]),projection.present)
                overlay.mergePartial(scope,evidence(projection.rows),projection.rows.map(::id),
                    current.mapNotNull(::id),sampleAt,at,sampleAt)
            }
            assertEquals(listOf(id(rows[0]),id(rows[2])),overlay.invalidateBefore(boundary,t+500).markers.map{it.evidence.identity})
            assertFalse(gate.canUseProof(t))
        }
        val fresh=cache.revalidate("window",group(original),14000)
        assertEquals(keys,fresh.mapNotNull{RideVisualQueue.key(it)})
        projection=queue.observe("window",fresh,false,14000)
        assertEquals(keys,projection.rows.mapNotNull{RideVisualQueue.key(it)})
        assertEquals(keys.toSet(),projection.present)
        assertEquals(3,overlay.mergePartial(scope,evidence(projection.rows),projection.rows.map(::id),
            fresh.mapNotNull(::id),14000,14000,14000).markers.size)
        assertFalse(gate.canUseProof(14000))
        displayed=rows.map{row->row to VisualPresenceRefresh.State(22000,true)}
        emit(14000,"return")
        // OCR varies punctuation and the recognized abbreviation, but the
        // unique original identity and genuine geometry remain unchanged.
        val variant=rows.map { if(it===rows.first()) it.copy(
            pickupAddress=it.pickupAddress.replace("Rua ","R. ").replace(",",""),
            dropoffAddress=it.dropoffAddress.replace("Rua ","R. ").replace(",","")) else it }
        assertEquals(keys,variant.mapNotNull{RideVisualQueue.key(it)})
        val variantProjection=queue.observe("window",variant,false,14200)
        displayed=variantProjection.rows.map { it to VisualPresenceRefresh.State(22200,true) }
        emit(14200,"equivalent-address-partial")
        val variantFinal=queue.observe("window",variant,true,14300)
        displayed=variantFinal.rows.map { it to VisualPresenceRefresh.State(22300,true) }
        emit(14300,"equivalent-address-final")
        // Actual tail dismissal: two full comparable readers and blank old span.
        val remaining=original.filter{it.top<420}
        val remainingRows=RideParser.parsePositionedNodeLines(remaining)
        val coverage=RideVisualQueue.TailCoverage(0,700,remaining,remaining,44L)
        val firstAbsence=queue.observe("window",remainingRows,true,14400,sourceComplete=true,tailCoverage=coverage)
        assertEquals(keys,firstAbsence.rows.mapNotNull{RideVisualQueue.key(it)})
        emit(14400,"one-absence")
        val confirmedAbsence=queue.observe("window",remainingRows,true,14900,sourceComplete=true,tailCoverage=coverage.copy(captureId=45L))
        assertEquals(keys.take(2),confirmedAbsence.rows.mapNotNull{RideVisualQueue.key(it)})
        displayed=displayed.take(2)
        emit(14900,"confirmed-tail-removal")
        println("SWIPE_ISOLATION_TRACE:"+trace.toString())
    }

    @Test fun membershipProofNeverRenewedByPriceChangeMissingAddressDuplicateVerticalOrScope() {
        val original=fixture()
        val rows=RideParser.parsePositionedNodeLines(original)
        val keys=rows.mapNotNull{RideVisualQueue.key(it)}
        fun membership(sample:List<Line>,scope:String="window"):Set<RideVisualQueue.Key> {
            val cache=PositionedCardVisualProof<String>()
            cache.remember("window",PositionedCardVisualProof.build(rows,group(original),1000),1000)
            return cache.revalidateMembership(scope,sample,1200)
        }
        fun changed(f:(Line)->Line?)=original.mapNotNull(f)
        assertEquals(setOf(keys[0],keys[2]),membership(changed{
            if(it.top==260 && it.text.startsWith("R$ 22"))it.copy(text="R$ 99") else it
        }))
        assertEquals(setOf(keys[0],keys[2]),membership(changed{
            if(it.text=="Rua Origem Verde, 10")null else it
        }))
        assertEquals(setOf(keys[0],keys[2]),membership(original+original.first{it.text=="Rua Origem Verde, 10"}.copy(top=630,bottom=646)))
        assertTrue(membership(original.map{it.copy(top=it.top+20,bottom=it.bottom+20)}).isEmpty())
        assertTrue(membership(original,"foreign").isEmpty())
        assertEquals(setOf(keys[0],keys[2]),membership(original.filter{it.top<260 || it.top>=420}))
    }

    @Test fun falseTerminalOrExtraInnerLineCannotGrantLocalBox() {
        val original=fixture()
        val rows=RideParser.parsePositionedNodeLines(original)
        val key=RideVisualQueue.key(rows.first())
        val witnesses=PositionedCardVisualProof.build(rows,group(original),1000)
        val partial=original.filterNot{it.top==260}
        assertTrue(PositionedCardVisualProof.reprove(witnesses,group(partial),1200).any{RideVisualQueue.key(it.row)==key})
        // A contradictory line within A's actual card is still a changed A.
        val contaminated=partial+Line("Rua Outra, 99",40,160,280,175)
        assertFalse(PositionedCardVisualProof.reprove(witnesses,group(contaminated),1200).any{RideVisualQueue.key(it.row)==key})
        val vertical=partial.map{it.copy(top=it.top+20,bottom=it.bottom+20)}
        assertTrue(PositionedCardVisualProof.reprove(witnesses,group(vertical),1200).isEmpty())
    }
}
