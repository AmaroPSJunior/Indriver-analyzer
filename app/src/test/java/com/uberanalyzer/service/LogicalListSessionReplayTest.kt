package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideCardLayout.Line
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class LogicalListSessionReplayTest {
    data class Physical(val id:Int,val right:Int=400,val bottom:Int=700)
    private val original=Physical(7)
    private val modal=Physical(8)
    private val resized=Physical(7,bottom=699)
    private fun row(id:String,i:Int)=InDriverRide(id,price=30.0,
        pickupAddress="Rua Sintetica $id, 10",dropoffAddress="Rua Exemplo $id, 20",screenListIndex=i,regionOriginalRowIndex=i,
        regionCaptureComplete=true,regionIdentityUnique=true,farePositionVerified=true,selectionPriceLabelVerified=true,
        screenRowY=100+i*160,screenPriceTop=90+i*160,screenPriceBottom=110+i*160,screenPriceLeft=20,screenPriceRight=80,
        screenCardTop=90+i*160,screenCardBottom=180+i*160)
    private val a=row("A",0); private val b=row("B",1); private val c=row("C",2); private val rows=listOf(a,b)
    private val header=Line("Minhas corridas",10,0,200,20)
    private val detail=Line("Confirmar oferta",10,0,200,20)
    private val empty=Line("Nenhuma corrida disponível",10,250,280,280)
    private val unknown=LogicalListSession.Context.UNKNOWN
    private val list=LogicalListSession.Context.LIST

    private class Replay {
        val session=LogicalListSession<Physical>()
        val queue=RideVisualQueue<Long>()
        val action=PreviewActionGate()
        var latest=queue.suspendedSnapshot()
        fun applyTransition(t:LogicalListSession.Transition,at:Long) {
            if(t==LogicalListSession.Transition.NONE) return
            action.invalidate(at)
            if(t==LogicalListSession.Transition.RESET) queue.clear() else queue.rebindPhysical(at)
            latest=queue.suspendedSnapshot()
        }
        fun read(physical:Physical,context:LogicalListSession.Context,rows:List<InDriverRide>,complete:Boolean,at:Long):RideVisualQueue.Snapshot {
            val admit=session.admit(physical,context)
            if(!admit.allowVisual) { applyTransition(admit.transition,at); return latest }
            if(admit.rebindPhysical) queue.rebindPhysical(at)
            val known=latest.confirmed.mapNotNull{RideVisualQueue.key(it)}.toSet()
            val current=if(admit.allowComplete) rows else rows.filter{RideVisualQueue.key(it) in known}
            latest=queue.observe(session.epoch,current,complete && admit.allowComplete,at,
                confirmedEmpty=context==LogicalListSession.Context.EMPTY_LIST,sourceComplete=complete && admit.allowComplete)
            if(complete && admit.allowComplete && latest.complete) action.admit(at)
            else action.invalidate(at)
            return latest
        }
    }
    @Test fun physicalTokenAndDetailChangesDoNotEraseRosterOrAdmitGestures() {
        val p=Replay()
        assertEquals(2,p.read(original,list,rows,true,1000).confirmed.size)
        assertTrue(p.action.canUseProof(1000))
        for((physical,at) in listOf(modal to 1100L,resized to 1600L)) {
            assertEquals(rows.map{it.id},p.read(physical,unknown,emptyList(),false,at).confirmed.map{it.id})
            assertFalse(p.action.canUseProof(1000))
        }
        val different=row("Detail",0)
        val context=RideOpenEvidence.screenContext(listOf(detail),listOf(different))
        assertEquals(LogicalListSession.Context.DETAIL_OR_MODAL,context)
        assertTrue(RideVisualQueue.coherent(listOf(different)))
        assertEquals(rows.map{it.id},p.read(modal,context,listOf(different),true,1900).confirmed.map{it.id})
        assertFalse(p.action.canUseProof(1900))
        // Return with a different physical token, one local proof only.
        val returned=p.read(Physical(9),list,listOf(a),false,2000)
        assertEquals(rows.map{it.id},returned.confirmed.map{it.id})
        assertEquals(setOf(RideVisualQueue.key(a)),returned.present)
        assertNotNull(returned.rows[0].screenRowY)
        assertNull(returned.rows[1].screenRowY)
        assertTrue(VisualPresenceRefresh.presenceUncertain(true,returned.deadlines.getValue(RideVisualQueue.key(b)!!),2000))
        assertFalse(VisualPresenceRefresh.presenceUncertain(true,returned.deadlines.getValue(RideVisualQueue.key(a)!!),2000))
        assertFalse(p.action.canUseProof(2000))
        val restored=p.read(Physical(9),list,rows,true,2500)
        assertEquals(rows.map{it.id},restored.confirmed.map{it.id})
        assertTrue(p.action.canUseProof(2500))
    }
    @Test fun inventoryMissingRootWatchAndResizeAreNotExitButTwoPositiveAbsencesAre() {
        val p=Replay()
        p.read(original,list,rows,true,1000)
        fun inventory(app:LogicalListSession.Inventory,exists:Boolean?,watch:Boolean,at:Long) {
            p.applyTransition(p.session.inspectInventory(app,exists,watch,at),at)
        }
        inventory(LogicalListSession.Inventory.UNKNOWN,null,false,1100)
        assertEquals(2,p.latest.confirmed.size)
        inventory(LogicalListSession.Inventory.PRESENT,false,true,1600)
        assertEquals(2,p.latest.confirmed.size)
        inventory(LogicalListSession.Inventory.ABSENT,false,true,2500)
        inventory(LogicalListSession.Inventory.UNKNOWN,null,true,3000)
        inventory(LogicalListSession.Inventory.ABSENT,false,true,3500)
        assertEquals(2,p.latest.confirmed.size)
        inventory(LogicalListSession.Inventory.ABSENT,false,true,3900)
        assertTrue(p.latest.rows.isEmpty())
        assertEquals(2L,p.session.epoch)
        assertFalse(p.action.canUseProof(1000))
    }
    @Test fun emptyTextNeedsListContextAndRejectsModalOrLoading() {
        assertEquals(unknown,RideOpenEvidence.screenContext(listOf(empty),emptyList()))
        val nav=listOf(Line("Pedidos de viagem",10,650,180,680),Line("Demanda",190,650,290,680))
        assertEquals(unknown,RideOpenEvidence.screenContext(nav,listOf(a)))
        assertEquals(unknown,RideOpenEvidence.screenContext(nav,listOf(a),listTabSelected=true))
        val card=listOf(Line("R$ 30",20,90,80,110),Line(a.pickupAddress,40,120,280,140),
            Line(a.dropoffAddress,40,150,280,170),Line("1 km",315,120,375,140),
            Line("4 km",315,150,375,170),Line("★ 4,9 (32)",24,185,125,200),
            Line("Agora mesmo",270,185,375,200))
        assertEquals(list,RideOpenEvidence.screenContext(nav+card,listOf(a),listTabSelected=true))
        assertEquals(unknown,RideOpenEvidence.screenContext(nav+empty,emptyList()))
        assertEquals(LogicalListSession.Context.EMPTY_LIST,RideOpenEvidence.screenContext(nav+empty,emptyList(),listTabSelected=true))
        assertEquals(LogicalListSession.Context.DETAIL_OR_MODAL,RideOpenEvidence.screenContext(listOf(header,detail,empty),emptyList()))
        assertEquals(unknown,RideOpenEvidence.screenContext(listOf(header,empty,Line("Carregando",10,200,100,220)),emptyList()))
        assertEquals(LogicalListSession.Context.EMPTY_LIST,RideOpenEvidence.screenContext(listOf(header,empty),emptyList()))
        assertEquals(unknown,RideOpenEvidence.combinedContext(LogicalListSession.Context.EMPTY_LIST,unknown))
        assertEquals(LogicalListSession.Context.EMPTY_LIST,RideOpenEvidence.combinedContext(
            LogicalListSession.Context.EMPTY_LIST,unknown,secondAvailable=false))
        assertEquals(LogicalListSession.Context.EMPTY_LIST,RideOpenEvidence.combinedContext(
            LogicalListSession.Context.EMPTY_LIST,unknown,secondEmptyMarker=true))
        val p=Replay()
        p.read(original,list,rows,true,1000)
        p.read(original,unknown,emptyList(),false,6000)
        assertEquals(2,p.latest.confirmed.size)
        p.read(original,LogicalListSession.Context.EMPTY_LIST,emptyList(),true,6500)
        assertTrue(p.latest.rows.isEmpty())
    }
    @Test fun independentlyObservedSingleCardBecomesConfirmedWithoutAdmittingWholeListOrGesture() {
        val p=Replay()
        p.read(original,list,listOf(a),false,1000)
        assertTrue(p.latest.confirmed.isEmpty())
        p.read(original,list,listOf(a),false,1000)
        assertTrue(p.latest.confirmed.isEmpty())
        p.read(original,list,listOf(a),false,1400)
        assertEquals(listOf("A"),p.latest.confirmed.map{it.id})
        assertFalse(p.latest.complete)
        assertFalse(p.action.canUseProof(1400))
        p.read(original,unknown,emptyList(),false,12000)
        assertEquals(listOf("A"),p.latest.confirmed.map{it.id})
        assertTrue(VisualPresenceRefresh.presenceUncertain(true,p.latest.deadlines.getValue(RideVisualQueue.key(a)!!),12000))
    }
    @Test fun filterOutputDoesNotOwnUnderlyingMembership() {
        val p=Replay()
        val priced=rows.map{it.copy(explicitRatePerKm=2.0,fareDismissRateKnown=true)}
        p.read(original,list,priced,true,1000)
        val filtered=CapturePreviewPolicy.valueEligible(p.latest.rows,enabled=true,minimum=50.0,protect=false,protectRate=100.0)
        assertTrue(filtered.isEmpty())
        // The filter result is a view, not a new capture/session reset.
        assertEquals(2,p.latest.confirmed.size)
        assertEquals(1L,p.session.epoch)
    }
    private fun shifted(id:String,i:Int,delta:Int=40)=row(id,i).let{r->r.copy(
        screenRowY=r.screenRowY!!+delta,screenPriceTop=r.screenPriceTop!!+delta,
        screenPriceBottom=r.screenPriceBottom!!+delta,screenCardTop=r.screenCardTop!!+delta,
        screenCardBottom=r.screenCardBottom!!+delta)}
    @Test fun changedWholeRosterAfterRebindNeedsTwoDifferentCompleteCapturesNotOldCoordinates() {
        val q=RideVisualQueue<Long>()
        q.observe(1,rows,true,1000)
        q.rebindPhysical(2000)
        val current=listOf(shifted("C",0),shifted("D",1))
        assertEquals(listOf("A","B"),q.observe(1,current,true,2100,sourceComplete=true,completeCaptureId=11).rows.map{it.id})
        assertEquals(listOf("A","B"),q.observe(1,current,true,2600,sourceComplete=true,completeCaptureId=11).rows.map{it.id})
        assertEquals(listOf("C","D"),q.observe(1,current,true,2700,sourceComplete=true,completeCaptureId=12).rows.map{it.id})
        assertTrue(q.confirmCurrent(1,current,2700))
    }
    @Test fun changedSecondCardAfterRebindKeepsFirstAndDoesNotNeedOldPhysicalPosition() {
        val q=RideVisualQueue<Long>()
        q.observe(1,rows,true,1000)
        q.rebindPhysical(2000)
        val current=listOf(shifted("A",0),shifted("D",1))
        val first=q.observe(1,current,true,2100,sourceComplete=true,completeCaptureId=11)
        assertEquals(listOf("A","B"),first.rows.map{it.id})
        assertEquals(setOf(RideVisualQueue.key(current[0])),first.present)
        val second=q.observe(1,current,true,2600,sourceComplete=true,completeCaptureId=12)
        assertEquals(listOf("A","D"),second.rows.map{it.id})
        assertEquals(current.map{it.screenRowY},second.rows.map{it.screenRowY})
    }
    @Test fun partialReadsCannotReplaceRosterAndShorterProvedPrefixKeepsUnknownSuffix() {
        val q=RideVisualQueue<Long>()
        q.observe(1,rows+c,true,1000)
        q.rebindPhysical(2000)
        val current=listOf(shifted("A",0),shifted("D",1))
        repeat(3){i->assertEquals(listOf("A","B","C"),q.observe(1,current,false,2100+i*500L,
            sourceComplete=false).rows.map{it.id})}
        q.observe(1,current,true,4000,sourceComplete=true,completeCaptureId=11)
        val second=q.observe(1,current,true,4500,sourceComplete=true,completeCaptureId=12)
        assertEquals(listOf("A","D","C"),second.rows.map{it.id})
        assertEquals(setOf(RideVisualQueue.key(current[0]),RideVisualQueue.key(current[1])),second.present)
        assertTrue(VisualPresenceRefresh.presenceUncertain(true,second.deadlines.getValue(RideVisualQueue.key(c)!!),4500))
        assertFalse(q.confirmCurrent(1,current,4500))
    }
    @Test fun rebindShorterChangedRosterNeedsPositiveWholeCollectionToRemoveHistoricalTail() {
        val q=RideVisualQueue<Long>()
        q.observe(1,rows+c,true,1000)
        q.rebindPhysical(2000)
        val current=listOf(shifted("D",0),shifted("E",1))
        val items=current.mapIndexed{i,r->RideVisualQueue.CollectionEvidence.Item(i,1,0,1,
            RideVisualQueue.CollectionEvidence.Box(0,r.screenCardTop!!,400,r.screenCardBottom!!))}
        val proof=RideVisualQueue.CollectionEvidence("synthetic:list",2,RideVisualQueue.CollectionEvidence.Box(0,0,400,700),items,false)
        val lines=current.map{r->Line("R$ 30",20,r.screenPriceTop!!,80,r.screenPriceBottom!!)}
        val coverage=RideVisualQueue.TailCoverage(0,700,lines,lines,10,proof)
        q.observe(1,current,true,2100,sourceComplete=true,tailCoverage=coverage,completeCaptureId=10)
        val final=q.observe(1,current,true,2600,sourceComplete=true,tailCoverage=coverage.copy(captureId=11),completeCaptureId=11)
        assertEquals(listOf("D","E"),final.rows.map{it.id})
        assertTrue(final.complete)
    }
    @Test fun shorterReorderedPrefixPrecedesHistoricalAlternativesWithoutDuplicateOrAction() {
        val q=RideVisualQueue<Long>()
        val original=rows+c
        q.observe(1,original,true,1000)
        q.rebindPhysical(2000)
        val current=listOf(shifted("B",0),shifted("D",1))
        q.observe(1,current,true,2100,sourceComplete=true,completeCaptureId=11)
        val repeated=q.observe(1,current,true,2600,sourceComplete=true,completeCaptureId=12)
        assertEquals(listOf("B","D","C"),repeated.rows.map{it.id})
        assertEquals(current.mapNotNull{RideVisualQueue.key(it)}.toSet(),repeated.present)
        assertEquals(3,repeated.rows.mapNotNull{RideVisualQueue.key(it)}.distinct().size)
        assertFalse(repeated.complete)
        assertFalse(q.confirmCurrent(1,current,2600))
        assertNull(repeated.rows[2].screenRowY)
        assertTrue(VisualPresenceRefresh.presenceUncertain(true,repeated.deadlines.getValue(RideVisualQueue.key(c)!!),2600))
        // A was outside the active slot budget, not declared gone. A fresh
        // complete current roster can restore it from its confirmed text.
        val restored=listOf(shifted("A",0).copy(pickupAddress="R. Sintetica A 10"),shifted("B",1),shifted("D",2))
        q.observe(1,restored,true,3000,sourceComplete=true,completeCaptureId=13)
        val final=q.observe(1,restored,true,3500,sourceComplete=true,completeCaptureId=14)
        assertEquals(listOf("A","B","D"),final.rows.map{it.id})
        assertEquals(a.pickupAddress,final.rows[0].pickupAddress)
        assertTrue(final.complete)
    }
    @Test fun twoProvedSlotsAlwaysWinAcrossPermutationsButDoNotInflateVisibleRoster() {
        val names=listOf("A","B","C","D")
        for(x in names) for(y in names) {
            if(x==y) continue
            val q=RideVisualQueue<Long>();q.observe(1,rows+c,true,1000);q.rebindPhysical(2000)
            val current=listOf(shifted(x,0),shifted(y,1))
            repeat(3){i->q.observe(1,current,false,2100+i*100L,completeCaptureId=11+i.toLong())}
            val first=q.observe(1,current,true,2500,sourceComplete=true,completeCaptureId=15)
            val repeatedSame=q.observe(1,current,true,2900,sourceComplete=true,completeCaptureId=15)
            assertFalse(repeatedSame.complete)
            val result=q.observe(1,current,true,3000,sourceComplete=true,completeCaptureId=16)
            assertEquals("prefix "+x+y,listOf(x,y),result.rows.take(2).map{it.id})
            assertTrue(result.rows.size<=3)
            assertEquals(result.rows.size,result.rows.mapNotNull{RideVisualQueue.key(it)}.distinct().size)
            assertEquals(current.mapNotNull{RideVisualQueue.key(it)}.toSet(),result.present)
            assertFalse(q.confirmCurrent(1,current,3000))
        }
        for(x in names) for(y in names) for(z in names) {
            if(listOf(x,y,z).distinct().size!=3) continue
            val q=RideVisualQueue<Long>();q.observe(1,rows+c,true,1000);q.rebindPhysical(2000)
            val current=listOf(shifted(x,0),shifted(y,1),shifted(z,2))
            q.observe(1,current,true,2100,sourceComplete=true,completeCaptureId=11)
            val result=q.observe(1,current,true,2600,sourceComplete=true,completeCaptureId=12)
            assertEquals(listOf(x,y,z),result.rows.map{it.id})
            assertTrue(result.complete)
            assertTrue(q.confirmCurrent(1,current,2600))
        }
    }
    @Test fun contradictoryTailBlocksClosureButDoesNotHidePositivelyProvedPrefix() {
        val q=RideVisualQueue<Long>();q.observe(1,rows+c,true,1000);q.rebindPhysical(2000)
        val current=listOf(shifted("B",0),shifted("D",1))
        val items=current.mapIndexed{i,r->RideVisualQueue.CollectionEvidence.Item(i,1,0,1,
            RideVisualQueue.CollectionEvidence.Box(0,r.screenCardTop!!,400,r.screenCardBottom!!))}
        val proof=RideVisualQueue.CollectionEvidence("synthetic:list",2,RideVisualQueue.CollectionEvidence.Box(0,0,400,700),items,false)
        val lines=current.map{r->Line("R$ 30",20,r.screenPriceTop!!,80,r.screenPriceBottom!!)}+
            Line(c.dropoffAddress,40,450,270,480)
        val coverage=RideVisualQueue.TailCoverage(0,700,lines,lines,10,proof)
        q.observe(1,current,true,2100,sourceComplete=true,tailCoverage=coverage,completeCaptureId=10)
        val result=q.observe(1,current,true,2600,sourceComplete=true,tailCoverage=coverage.copy(captureId=11),completeCaptureId=11)
        assertEquals(listOf("B","D","C"),result.rows.map{it.id})
        assertFalse(q.confirmCurrent(1,current,2600))
        assertFalse(result.complete)
    }
    @Test fun shorterPrefixTraceRetainsUnrelatedCurrentLayerAndBoundedHistoricalSlot() {
        val q=RideVisualQueue<Long>();q.observe(1,rows+c,true,1000)
        val trace=JSONArray()
        fun emit(t:Long,reason:String,snapshot:RideVisualQueue.Snapshot) {
            val data=JSONArray()
            snapshot.rows.forEach{r->
                val idx=listOf(a,b,c,row("D",1)).indexOfFirst{RideVisualQueue.key(it)==RideVisualQueue.key(r)}
                val lat=-23.49-idx*.01
                data.put(JSONObject().put("pickup",r.pickupAddress).put("dropoff",r.dropoffAddress).put("price",r.price)
                    .put("pLat",lat).put("pLng",-46.49).put("dLat",lat-.005).put("dLng",-46.495)
                    .put("fresh",RideVisualQueue.key(r) in snapshot.present))
            }
            trace.put(JSONObject().put("at",t).put("reason",reason).put("map",data))
        }
        emit(1000,"initial",q.confirmedSnapshot())
        q.rebindPhysical(2000);emit(2000,"suspended",q.suspendedSnapshot())
        val current=listOf(shifted("B",0),shifted("D",1))
        emit(2100,"first-proof",q.observe(1,current,true,2100,sourceComplete=true,completeCaptureId=11))
        emit(2600,"prefix-proven",q.observe(1,current,true,2600,sourceComplete=true,completeCaptureId=12))
        val restored=listOf(shifted("A",0),shifted("B",1),shifted("D",2))
        emit(3000,"restore-first",q.observe(1,restored,true,3000,sourceComplete=true,completeCaptureId=13))
        emit(3500,"restore-complete",q.observe(1,restored,true,3500,sourceComplete=true,completeCaptureId=14))
        println("LOGICAL_PREFIX_TRACE:"+trace.toString())
    }
    @Test fun syntheticTimelineFromScopeTransitionsRetainsPreparedRouteLayers() {
        val p=Replay()
        val trace=JSONArray()
        fun emit(t:Long,reason:String) {
            val data=JSONArray()
            for(r in p.latest.rows){
                val idx=listOf(a,b,c,row("D",1)).indexOfFirst{RideVisualQueue.key(it)==RideVisualQueue.key(r)}
                val lat=-23.4-idx*.01
                data.put(JSONObject().put("pickup",r.pickupAddress).put("dropoff",r.dropoffAddress).put("price",r.price)
                    .put("pLat",lat).put("pLng",-46.4).put("dLat",lat-.005).put("dLng",-46.405))
            }
            trace.put(JSONObject().put("at",t).put("reason",reason).put("map",data)
                .put("confirmed",p.latest.confirmed.size).put("physicalProved",p.latest.present.size))
        }
        p.read(original,list,rows,true,1000);emit(1000,"initial")
        p.read(resized,unknown,emptyList(),false,8000);emit(8000,"physical-resize-unknown")
        p.read(modal,LogicalListSession.Context.DETAIL_OR_MODAL,listOf(c),true,12000);emit(12000,"detail")
        p.read(Physical(9),list,listOf(a),false,16000);emit(16000,"partial-return")
        p.read(Physical(9),list,rows,true,23000);emit(23000,"full-return")
        for(t in listOf(34000L,47000L,71000L)) {
            p.read(Physical(t.toInt()),unknown,emptyList(),false,t);emit(t,"transition")
            p.read(Physical(t.toInt()+1),list,rows,true,t+1000);emit(t+1000,"return")
        }
        val replacement=listOf(shifted("C",0),shifted("D",1))
        p.read(Physical(76000),list,replacement,true,76000);emit(76000,"new-roster-pending")
        p.read(Physical(76000),list,replacement,true,76500);emit(76500,"new-roster-confirmed")
        p.read(Physical(76000),LogicalListSession.Context.EMPTY_LIST,emptyList(),true,78000);emit(78000,"confirmed-list-empty")
        println("LOGICAL_SESSION_TRACE:"+trace.toString())
    }
}
