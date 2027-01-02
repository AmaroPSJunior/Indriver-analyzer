package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideCardLayout
import com.uberanalyzer.parser.RideCardLayout.Line
import com.uberanalyzer.parser.RideParser
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class OfferAgePipelineReplayTest {
    private val start=1000L
    private fun fixture(age:String, eta:String?=null, names:List<String> = listOf("Azul","Verde","Lilas"), offsetY:Int=0, ratingContext:Boolean=true):List<Line> = names.flatMapIndexed { i,n ->
        val y=100+i*160+offsetY
        listOfNotNull(
            Line(if(n=="Lilas")"R$ 30" else if(n=="Dourado")"R$ 41" else "R$ 22",20,y,80,y+20),
            Line("R$ 3/km",125,y,210,y+20),
            Line("Rua Origem "+n+", 10",40,y+30,280,y+46),
            Line("1 km",315,y+30,375,y+46),
            Line("Rua Destino "+n+", 20",40,y+55,280,y+71),
            Line("4 km",315,y+55,375,y+71),
            eta?.let{Line(it,290,y+20,375,y+30)},
            Line(age,if(age=="Agora mesmo")270 else if(age.endsWith("min."))320 else 310,y+85,375,y+100),
            if(ratingContext) Line("★ 4,9 (32)",24,y+85,125,y+100) else null,
            Line("Recusar",20,y+110,100,y+128))
    }
    private fun group(lines:List<Line>)=RideCardLayout.group(lines).map{indices->indices.map(lines::get)}
    private fun parse(lines:List<Line>)=RideParser.parsePositionedNodeLines(lines)
    private fun keys(rows:List<InDriverRide>)=rows.mapNotNull{RideVisualQueue.key(it)}
    private fun age(t:Long)=if(t<1350) "Agora mesmo" else if(t<18000) ((t-start)/1000+33).toString()+" seg." else "1 min."
    @Test fun ageOnlyRevisionsAndDelayedParsesDoNotExpireStationaryOffers() {
        val initial=fixture(age(start))
        val rows=parse(initial)
        assertEquals(3,rows.size)
        assertEquals(rows[0].price,rows[1].price,0.001)
        assertEquals(3,keys(rows).distinct().size)
        val cache=PositionedCardVisualProof<String>()
        val queue=RideVisualQueue<String>()
        val gate=PreviewActionGate();gate.admit(start)
        val witnesses=PositionedCardVisualProof.build(rows,group(initial),start)
        assertEquals(3,witnesses.size)
        cache.remember("window/filter",witnesses,start)
        var projection=queue.observe("window/filter",rows,true,start)
        // Mirrors native immutable captures + post-callback exact reproof.
        // Slow OCR is never admitted as current while an event revokes action evidence.
        for(t in 1350L..34000L step 350) {
            gate.invalidate(t)
            val sample=fixture(age(t))
            val current=cache.revalidate("window/filter",group(sample),t)
            val delayed=fixture(age((t-1000).coerceAtLeast(start)))
            val oldProof=PositionedCardVisualProof.build(parse(delayed),group(delayed),(t-1000).coerceAtLeast(start))
            val revalidated=PositionedCardVisualProof.reprove(oldProof,group(sample),t)
            cache.remember("window/filter",revalidated,t)
            val combined=current+revalidated.map{it.row}.filter{p->current.none{RideVisualQueue.key(it)==RideVisualQueue.key(p)}}
            if(combined.isNotEmpty()) projection=queue.observe("window/filter",combined,false,t)
            val live=projection.rows.filter{(projection.deadlines[RideVisualQueue.key(it)]?:0)>t}
            assertEquals("first native membership loss at "+t,keys(rows),keys(live))
            assertFalse(gate.canUseProof(t))
        }
    }
    @Test fun syntheticBroadcastReplayRetainsIndependentMapInputsAcrossTwoPartialCycles() {
        val trace=JSONArray()
        val cache=PositionedCardVisualProof<String>()
        val queue=RideVisualQueue<String>()
        val gate=PreviewActionGate()
        val dedup=CapturePreviewDedup()
        var scope="window/filter"
        var lastCapture=0L
        var lastPresence=0L
        var displayed=emptyList<Pair<InDriverRide,VisualPresenceRefresh.State>>()
        fun receive(projection:RideVisualQueue.Snapshot, at:Long, limit:Int, reason:String) {
            val visible=projection.rows.take(limit)
            val signature=CapturePreviewPolicy.visualSignature(visible)
            val heartbeat=dedup.isRecent(signature,at)
            val broadcast=JSONArray(VisualPresenceRefresh.projectionJson(projection,visible,at))
            val proofs=(0 until broadcast.length()).map{broadcast.getJSONObject(it)}
            if(!heartbeat) {
                dedup.record(signature,at)
                assertTrue(at>=lastCapture)
                lastCapture=at
                displayed=visible.map{row->
                    val incoming=VisualPresenceRefresh.matchingProof(proofs,row.pickupAddress,row.dropoffAddress,row.price)!!
                    val prior=displayed.singleOrNull{RideVisualQueue.key(it.first)==RideVisualQueue.key(row)}?.second
                    row to VisualPresenceRefresh.mergeFull(incoming,prior,at,at<lastPresence)
                }
            } else {
                // Actual Activity heartbeat matching and monotonic lifetime rules.
                assertTrue(at>=lastCapture && at>=lastPresence)
                lastPresence=at
                displayed=displayed.map{(row,old)->
                    val proposed=VisualPresenceRefresh.matchingProof(proofs,row.pickupAddress,row.dropoffAddress,row.price)
                    row to VisualPresenceRefresh.merge(old,proposed,at,allowExpiredKnown=true)
                }
            }
            val payload=JSONArray()
            displayed.forEach{(row,state)->
                val label=row.pickupAddress.substringAfter("Origem ").substringBefore(",")
                val idx=listOf("Azul","Verde","Lilas","Dourado").indexOf(label)
                val hasGeocode=at>=start+(idx+1)*450L
                payload.put(JSONObject().put("pickup",row.pickupAddress).put("dropoff",row.dropoffAddress)
                    .put("price",row.price).put("pLat",if(hasGeocode)-23.100-idx*.01 else 0.0)
                    .put("pLng",if(hasGeocode)-46.10 else 0.0).put("dLat",if(hasGeocode)-23.105-idx*.01 else 0.0)
                    .put("dLng",if(hasGeocode)-46.105 else 0.0).put("proofFresh",state.fresh)
                    .put("proofExpiresAt",state.expiresAt))
            }
            trace.put(JSONObject().put("at",at).put("reason",reason).put("heartbeat",heartbeat)
                .put("map",payload).put("scope",scope).put("gestureAllowed",gate.canUseProof(at))
                .put("positiveProofs",JSONArray(visible.filter{RideVisualQueue.key(it) in projection.present}.map{it.pickupAddress})))
        }
        val initial=fixture(age(start))
        val rows=parse(initial)
        cache.remember(scope,PositionedCardVisualProof.build(rows,group(initial),start),start)
        gate.admit(start)
        receive(queue.observe(scope,rows,true,start),start,3,"full")
        val keyA=RideVisualQueue.key(rows[0]);val keyC=RideVisualQueue.key(rows[2])
        for(t in 1350L..34000L step 350) {
            gate.invalidate(t)
            val afterRemoval=t>=21000
            val movedVertically=t>=23000
            val nextScope=t>=25000
            val names=if(afterRemoval) listOf("Azul","Lilas","Dourado") else listOf("Azul","Verde","Lilas")
            val input=fixture(age(t),names=names,offsetY=if(movedVertically)25 else 0)
            val firstRemoval=afterRemoval && t-350<21000
            val firstMovement=movedVertically && t-350<23000
            val scopeChange=nextScope && t-350<25000
            val partial=!afterRemoval && (t in 3100L..8000L || t in 13500L..17000L)
            // A/C retain their original physical boxes. An unread B is not negative evidence.
            // The first manual swipe moves B horizontally without removing it.
            // Later incomplete samples omit only B, then a second swipe repeats.
            val horizontal=!afterRemoval && (t in 2750L..3100L || t in 12800L..13500L)
            val currentInput=when {
                horizontal->input.map{if(it.top in 260 until 420)it.copy(left=it.left+40,right=it.right+40)else it}
                partial->input.filter{it.top<260 || it.top>=420}
                else->input
            }
            val groups=group(currentInput)
            val result=if(firstRemoval || firstMovement || scopeChange){
                if(firstMovement || scopeChange) {
                    if(scopeChange) scope="window/filter2"
                    cache.clear()
                    assertTrue(cache.revalidate(scope,groups,t).isEmpty())
                }
                val fresh=parse(input)
                cache.remember(scope,PositionedCardVisualProof.build(fresh,group(input),t),t)
                if(scopeChange){ displayed=emptyList();dedup.clear();lastPresence=0L }
                queue.observe(scope,fresh,true,t)
            } else {
                val witnesses=cache.revalidate(scope,groups,t)
                // One prior async parser result; reprove in same fresh nodes.
                val oldInput=fixture(age((t-1000).coerceAtLeast(start)),names=names,offsetY=if(movedVertically)25 else 0)
                val prior=PositionedCardVisualProof.build(parse(oldInput),group(oldInput),(t-1000).coerceAtLeast(start))
                val reproved=PositionedCardVisualProof.reprove(prior,groups,t)
                cache.remember(scope,reproved,t)
                val combined=witnesses+reproved.map{it.row}.filter{p->witnesses.none{RideVisualQueue.key(it)==RideVisualQueue.key(p)}}
                assertTrue(CapturePreviewPolicy.canPublish(t,t,t,1,1,true,true,false,false))
                assertFalse(CapturePreviewPolicy.canPublish(t-1000,t,t,1,1,true,true,false,false))
                assertFalse(CapturePreviewPolicy.canPublish(t,t,t,0,1,true,true,false,false))
                assertFalse(CapturePreviewPolicy.canPublish(t,t,t,1,1,true,false,false,false))
                assertFalse(CapturePreviewPolicy.canPublish(t,t,t,1,1,false,true,false,false))
                queue.observe(scope,combined,false,t)
            }
            val limit=if(nextScope)2 else 3
            val reason=when{firstRemoval->"confirmed-reorder";firstMovement->"vertical-fresh";scopeChange->"scope";horizontal->"horizontal";partial->"partial";else->"age"}
            receive(result,t,limit,reason)
            val ids=displayed.map{RideVisualQueue.key(it.first)}
            assertTrue("A lacks current proof in "+reason+" at "+t,keyA in result.present)
            assertTrue("C lacks current proof in "+reason+" at "+t,keyC in result.present)
            assertTrue(displayed.filter{RideVisualQueue.key(it.first)==keyA || RideVisualQueue.key(it.first)==keyC}
                .all{it.second.fresh && it.second.expiresAt>t})
            assertTrue("A lost in "+reason+" at "+t,keyA in ids)
            assertTrue("C lost in "+reason+" at "+t,keyC in ids)
            assertFalse(gate.canUseProof(t))
            if(horizontal)assertTrue(result.rows.single{RideVisualQueue.key(it)==RideVisualQueue.key(rows[1])}.screenRowY==null)
            if(afterRemoval) assertFalse(RideVisualQueue.key(rows[1]) in ids)
        }
        // True absence is not refreshed from the old proofs. It expires at
        // its individual deadline; only positive survivor presence remains.
        val now=34500L
        val aOnly=fixture("1 min.",names=listOf("Azul"),offsetY=25)
        val proved=cache.revalidate(scope,group(aOnly),now)
        val result=queue.observe(scope,proved,false,now)
        assertTrue(result.deadlines.containsKey(keyC))
        var late=result
        for(t in now+350..now+8500 step 350){
            val current=cache.revalidate(scope,group(aOnly),t)
            // Comparable complete dual-reader sample of an actually empty
            // tail; no text remains in the old physical card span.
            val aOnlyRows=parse(aOnly)
            val coverage=RideVisualQueue.TailCoverage(0,800,aOnly,aOnly,t)
            late=queue.observe(scope,aOnlyRows,true,t,sourceComplete=true,tailCoverage=coverage)
            receive(late,t,2,"absence-deadline")
            assertTrue(displayed.any{RideVisualQueue.key(it.first)==keyA})
        }
        assertFalse(late.deadlines.containsKey(keyC))
        assertTrue(late.deadlines.containsKey(keyA))
        assertFalse(displayed.any{RideVisualQueue.key(it.first)==keyC})
        // Synthetic, no real passenger or address. Captured by Gradle XML and
        // replayed through the actual JS function in the temporary CI job.
        println("AGE_REPLAY_TRACE:"+trace.toString())
    }

    @Test fun footerAgeProofCannotHideChangedIdentityPriceOrPosition() {
        val old=fixture("Agora mesmo")
        val before=PositionedCardVisualProof.build(parse(old),group(old),start)
        assertEquals(3,before.size)
        val tick=fixture("33 seg.")
        assertEquals(3,PositionedCardVisualProof.reprove(before,group(tick),1350).size)
        fun count(mutated:List<Line>)=PositionedCardVisualProof.reprove(before,group(mutated),1350).size
        val ageIndex=tick.indexOfFirst{it.text=="33 seg."}
        fun changeAge(f:(Line)->Line)=tick.mapIndexed{i,line->if(i==ageIndex)f(line) else line}
        assertEquals(2,count(changeAge{it.copy(right=376)}))
        assertEquals(2,count(changeAge{it.copy(top=it.top+1,bottom=it.bottom+1)}))
        assertEquals(2,count(changeAge{it.copy(left=20,right=95)}))
        assertEquals(2,count(changeAge{it.copy(text="7 min")}))
        assertEquals(2,count(tick+tick[ageIndex]))
        val duplicateAge=tick+tick[ageIndex].copy(top=tick[ageIndex].top+15,bottom=tick[ageIndex].bottom+15)
        assertEquals(2,count(duplicateAge))
        assertEquals(2,count(tick.mapIndexed{i,l->if(i==0)l.copy(text="R$ 99") else l}))
        assertEquals(2,count(tick.map{if(it.text=="Rua Origem Azul, 10")it.copy(text="Rua Outra, 10") else it}))
        val body=old.map{if(it.text=="Agora mesmo")it.copy(top=it.top-65,bottom=it.bottom-65) else it}
        val bodyWitness=PositionedCardVisualProof.build(parse(body),group(body),start)
        assertEquals(3,bodyWitness.size)
        assertTrue(PositionedCardVisualProof.reprove(bodyWitness,group(body.map{if(it.text=="Agora mesmo")it.copy(text="33 seg.") else it}),1350).isEmpty())
    }
    @Test fun isolatedMinuteFooterWithoutPassengerRatingRemainsAmbiguousEta() {
        val prior=fixture("59 seg.",ratingContext=false)
        val ambiguous=fixture("7 min.",ratingContext=false)
        assertEquals(listOf(7,7,7),parse(ambiguous).map{it.estimatedTimeMin})
        assertEquals(listOf(7,7,7),parse(fixture("7 min",ratingContext=false)).map{it.estimatedTimeMin})
        val old=PositionedCardVisualProof.build(parse(prior),group(prior),start)
        assertEquals(3,old.size)
        assertEquals(3,PositionedCardVisualProof.reprove(old,group(fixture("58 seg.",ratingContext=false)),1350).size)
        assertTrue(PositionedCardVisualProof.reprove(old,group(ambiguous),1350).isEmpty())
        val ambiguousOld=PositionedCardVisualProof.build(parse(ambiguous),group(ambiguous),start)
        assertTrue(PositionedCardVisualProof.reprove(ambiguousOld,group(fixture("8 min.",ratingContext=false)),1350).isEmpty())
        // A rating in the body or elsewhere on screen is not footer context.
        val displacedRating=fixture("7 min.").map{if(it.text.startsWith("★"))it.copy(top=it.top-65,bottom=it.bottom-65)else it}
        assertEquals(listOf(7,7,7),parse(displacedRating).map{it.estimatedTimeMin})
        assertEquals(listOf(7,7,7),parse(fixture("7 min.").map{if(it.text.startsWith("★"))it.copy(text="7 km")else it}).map{it.estimatedTimeMin})
        val minuteWithCount=fixture("1 min.").map{if(it.text.startsWith("★"))it.copy(text="4,9 (32)")else it}
        assertEquals(listOf(12,12,12),parse(minuteWithCount).map{it.estimatedTimeMin})
        val duplicateRating=fixture("7 min.").let{g->g+g.filter{it.text.startsWith("★")}.map{it.copy(left=135,right=225)}}
        assertEquals(listOf(7,7,7),parse(duplicateRating).map{it.estimatedTimeMin})
    }
    @Test fun footerMinuteDoesNotBecomeTripDuration() {
        val secs=parse(fixture("59 seg."))
        val mins=parse(fixture("1 min."))
        assertEquals(secs.map{it.estimatedTimeMin},mins.map{it.estimatedTimeMin})
        assertEquals(secs.map{it.earningsPerHour},mins.map{it.earningsPerHour})
        assertEquals(secs.map{it.score},mins.map{it.score})
        assertEquals(listOf(7,7,7),parse(fixture("1 min.","7 min")).map{it.estimatedTimeMin})
        assertEquals(listOf(7,7,7),parse(fixture("1 min.","7 min.")).map{it.estimatedTimeMin})
    }
}
