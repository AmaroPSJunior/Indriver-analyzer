package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import org.junit.Assert.*
import org.junit.Test
import com.uberanalyzer.parser.RideCardLayout.Line

class RideVisualQueueTest {
    private fun row(id: String, i: Int, y: Int = 100 + i*150, price: Double = 10.0 + id[0].code) =
        InDriverRide(id, price=price, pickupAddress="Rua Origem $id, 10", dropoffAddress="Rua Destino $id, 20",
            screenListIndex=i, regionOriginalRowIndex=i, regionCaptureComplete=true, regionIdentityUnique=true,
            farePositionVerified=true, screenRowY=y, screenPriceLeft=20, screenPriceRight=80,
            screenPriceTop=y-10, screenPriceBottom=y+10, screenCardTop=y-10,screenCardBottom=y+85, explicitRatePerKm=3.0, fareDismissRateKnown=true)
    private val a=row("A",0); private val b=row("B",1); private val c=row("C",2)
    private val abc=listOf(a,b,c)
    @Test fun equivalentAddressFormattingDoesNotRestartMapGeometry() {
        val exact=a.copy(pickupAddress="Rua São João, 120",dropoffAddress="Avenida Brasil, 42")
        val equivalent=exact.copy(pickupAddress="R. Sao Joao 120",dropoffAddress="Av. Brasil 42")
        assertEquals(RideVisualQueue.key(exact),RideVisualQueue.key(equivalent))
        val q=RideVisualQueue<String>()
        val initial=q.observe("window",listOf(exact),true,1000).rows.single()
        val partial=q.observe("window",listOf(equivalent),false,1200).rows.single()
        assertEquals(initial.pickupAddress to initial.dropoffAddress,partial.pickupAddress to partial.dropoffAddress)
        val definitive=q.observe("window",listOf(equivalent),true,1500).rows.single()
        assertEquals(initial.pickupAddress to initial.dropoffAddress,definitive.pickupAddress to definitive.dropoffAddress)
        assertEquals("R. Sao Joao 120",equivalent.pickupAddress) // original proof remains raw
        val changed=equivalent.copy(pickupAddress="R. Sao Joao 121")
        assertEquals(changed.pickupAddress,q.observe("window",listOf(changed),true,2000).rows.single().pickupAddress)
        val repriced=changed.copy(price=changed.price+1)
        assertEquals(repriced.price,q.observe("window",listOf(repriced),true,2200).rows.single().price,0.0)
    }
    @Test fun missingRowsNeverReplaceLastConfirmedQueueOrReuseBoxes() {
        val q=RideVisualQueue<String>()
        assertEquals(abc.map { it.id },q.observe("window",abc,true,1000).rows.map { it.id })
        val onlyA=q.observe("window",listOf(a),false,1100)
        assertEquals(listOf("A","B","C"),onlyA.rows.map { it.id })
        assertNotNull(onlyA.rows[0].screenRowY)
        assertNull(onlyA.rows[1].screenRowY)
        assertNull(onlyA.rows[2].screenRowY)
        val ac=q.observe("window",listOf(a,c.copy(screenListIndex=1,regionOriginalRowIndex=1)),false,1200)
        assertEquals(listOf("A","B","C"),ac.rows.map { it.id })
        assertEquals(2,ac.rows[2].screenListIndex)
        assertEquals(c.screenRowY,ac.rows[2].screenRowY)
        assertEquals(listOf("A","B","C"),q.observe("window",emptyList(),false,1300).rows.map { it.id })
        assertEquals(listOf("A","B","C"),q.observe("window",abc,true,1400).rows.map { it.id })
    }
    @Test fun verifiedReplacementAndPriceUpdateDoNotResurrectCanceledIdentity() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val next=listOf(a.copy(price=a.price+1),row("C",1),row("D",2))
        assertEquals(listOf("A","C","D"),q.observe("window",next,true,2000).rows.map { it.id })
        val stale=q.observe("window",abc,true,1500)
        assertEquals(listOf("A","C","D"),stale.rows.map { it.id })
        assertEquals(a.price+1,stale.rows.first().price,0.0)
        assertEquals(listOf("A","C","D"),q.observe("window",listOf(a.copy(price=a.price+1)),false,2100).rows.map { it.id })
        assertTrue(q.observe("window",emptyList(),true,2200,confirmedEmpty=true).rows.isEmpty())
    }
    @Test fun omittedTailStaysUnknownBeyondProofDeadlineUntilCorroboratedBlankSpan() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val shorter=q.observe("window",listOf(a,b),true,1200)
        assertEquals(3,shorter.rows.size)
        assertEquals(setOf(RideVisualQueue.key(a),RideVisualQueue.key(b)),shorter.present)
        assertEquals(9000L,shorter.deadlines[RideVisualQueue.key(c)])
        assertEquals(3,q.observe("window",listOf(a,b),true,1400).rows.size)
        assertEquals(listOf("A","B","C"),q.observe("window",listOf(a,b),true,9001).rows.map { it.id })
        // Both original readers cover the old tail and see no text inside its
        // former card span; a second comparable complete read confirms absence.
        val prefix=listOf(Line("R$ 75",20,90,80,110),Line("R$ 76",20,240,80,260))
        val coverage=RideVisualQueue.TailCoverage(0,700,prefix,prefix,1L)
        val first=q.observe("window",listOf(a,b),true,9100,sourceComplete=true,tailCoverage=coverage)
        assertEquals(listOf("A","B","C"),first.rows.map{it.id})
        val swipeResidue=coverage.copy(nodes=prefix+Line(c.dropoffAddress,40,415,250,435),captureId=2L)
        assertEquals(3,q.observe("window",listOf(a,b),true,9500,sourceComplete=true,tailCoverage=swipeResidue).rows.size)
        assertEquals(3,q.observe("window",listOf(a,b),true,10000,sourceComplete=true,tailCoverage=coverage.copy(captureId=3L)).rows.size)
        // Replaying one capture at a later timestamp cannot count as two observations.
        assertEquals(3,q.observe("window",listOf(a,b),true,10390,sourceComplete=true,
            tailCoverage=coverage.copy(captureId=3L)).rows.size)
        assertEquals(listOf("A","B"),q.observe("window",listOf(a,b),true,10400,sourceComplete=true,
            tailCoverage=coverage.copy(captureId=4L)).rows.map { it.id })
        assertEquals(2,q.observe("window",abc,true,9300).rows.size)
    }
    @Test fun transientEmptyAndUnprovedScrollPreserveMembershipButProvedViewportChangeClears() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        assertEquals(listOf("A","B","C"),q.observe("window",emptyList(),false,10000,viewportChanged=true).rows.map { it.id })
        assertEquals(listOf("A","B","C"),q.observe("window",listOf(a),false,11000,viewportChanged=true).rows.map { it.id })
        val d=row("D",0); val e=row("E",1)
        assertEquals(listOf("D","E"),q.observe("window",listOf(d,e),true,12000,viewportChanged=true).rows.map { it.id })
        assertTrue(q.observe("window",emptyList(),true,13000,confirmedEmpty=true).rows.isEmpty())
    }
    @Test fun clippedTailOutsideViewportCannotProveAbsence() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val prefix=listOf(Line("R$ 75",20,90,80,110),Line("R$ 76",20,240,80,260))
        val clipped=RideVisualQueue.TailCoverage(0,450,prefix,prefix,1L)
        assertEquals(3,q.observe("window",listOf(a,b),true,1500,sourceComplete=true,tailCoverage=clipped).rows.size)
        assertEquals(3,q.observe("window",listOf(a,b),true,2000,sourceComplete=true,tailCoverage=clipped.copy(captureId=2L)).rows.size)
    }
    private fun completeCollection(id:String="synthetic:list")=RideVisualQueue.CollectionEvidence(
        id,2,RideVisualQueue.CollectionEvidence.Box(0,0,400,500),
        listOf(RideVisualQueue.CollectionEvidence.Item(0,1,0,1,RideVisualQueue.CollectionEvidence.Box(0,80,400,190)),
            RideVisualQueue.CollectionEvidence.Item(1,1,0,1,RideVisualQueue.CollectionEvidence.Box(0,230,400,340))),false)
    @Test fun duplicateMissingTailWithFooterOrOcrOnlyBecomesUncertainNotPending() {
        // QA's independent footer/one-reader sequences: without positive
        // structural evidence, actual disappearance cannot be inferred.
        val full=listOf(Line("R$ 75",20,90,80,110),Line("R$ 76",20,240,80,260),Line("Atualizar",120,430,240,450))
        for(dual in listOf(true,false)) {
            val q=RideVisualQueue<String>()
            q.observe("window",abc,true,1000)
            repeat(20){i->
                val at=2000+i*1000L
                val coverage=if(dual) RideVisualQueue.TailCoverage(0,700,full,full,i+1L) else null
                val state=q.observe("window",listOf(a,b),dual,at,sourceComplete=true,tailCoverage=coverage)
                if(i==19) {
                    assertEquals(listOf("A","B","C"),state.rows.map{it.id})
                    assertEquals(listOf("A","B","C"),state.readOnlyRows(at).map{it.id})
                    assertEquals(setOf(RideVisualQueue.key(a),RideVisualQueue.key(b)),state.present)
                    val uncertain=state.confirmed.filter{row->VisualPresenceRefresh.presenceUncertain(true,
                        state.deadlines.getValue(RideVisualQueue.key(row)!!),at)}
                    assertEquals(listOf("C"),uncertain.map{it.id})
                    assertFalse(VisualPresenceRefresh.analysisPending(true,false))
                    assertFalse(q.confirmCurrent("window",listOf(a,b),at))
                }
            }
        }
    }
    @Test fun structuralTailCountProvesActualAbsenceWithFooterAndSingleReader() {
        val full=listOf(Line("R$ 75",20,90,80,110),Line("R$ 76",20,240,80,260),Line("Atualizar",120,430,240,450))
        for(dual in listOf(true,false)) {
            val q=RideVisualQueue<String>()
            q.observe("window",abc,true,1000)
            val sample=RideVisualQueue.TailCoverage(0,700,if(dual)full else emptyList(),full,1L,completeCollection())
            assertEquals(3,q.observe("window",listOf(a,b),dual,1500,sourceComplete=true,tailCoverage=sample).rows.size)
            assertEquals(3,q.observe("window",listOf(a,b),dual,2000,sourceComplete=true,tailCoverage=sample).rows.size)
            assertEquals(listOf("A","B"),q.observe("window",listOf(a,b),dual,2100,sourceComplete=true,
                tailCoverage=sample.copy(captureId=2L)).rows.map{it.id})
        }
    }
    @Test fun structuralTailRejectsLoadingCardResidueAndNonCompleteCollections() {
        val full=listOf(Line("R$ 75",20,90,80,110),Line("R$ 76",20,240,80,260),Line("Atualizar",120,430,240,450))
        val collection=completeCollection()
        val cases=listOf(
            RideVisualQueue.TailCoverage(0,700,emptyList(),full+Line("Carregando",120,430,240,450),1L,collection),
            RideVisualQueue.TailCoverage(0,700,listOf(Line(c.dropoffAddress,40,415,250,435)),full,1L,collection),
            RideVisualQueue.TailCoverage(0,700,emptyList(),full,1L,collection.copy(hasScrollAction=true)),
            RideVisualQueue.TailCoverage(0,700,emptyList(),full,1L,collection.copy(rowCount=3)),
            RideVisualQueue.TailCoverage(0,700,emptyList(),full,1L,collection.copy(items=collection.items.map{it.copy(rowIndex=0)})))
        for(sample in cases) {
            val q=RideVisualQueue<String>()
            q.observe("window",abc,true,1000)
            q.observe("window",listOf(a,b),false,1500,sourceComplete=true,tailCoverage=sample)
            assertEquals(3,q.observe("window",listOf(a,b),false,2100,sourceComplete=true,
                tailCoverage=sample.copy(captureId=2L)).rows.size)
        }
    }
    @Test fun compressedRankAgreementCannotEraseMiddleRow() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val compressed=listOf(a,c.copy(regionOriginalRowIndex=1,screenListIndex=1))
        assertEquals(listOf("A","B","C"),q.observe("window",compressed,true,1200).rows.map { it.id })
        assertEquals(listOf("A","B","C"),q.observe("window",compressed,true,1400).rows.map { it.id })
        assertFalse(q.confirmCurrent("window",compressed,1400))
    }
    @Test fun provisionalDeadlineOnlyExpiresUnconfirmedRowsAndScopeChangesClear() {
        val q=RideVisualQueue<String>(ttlMs=5000)
        q.observe("window",listOf(a),true,1000)
        val partial=q.observe("window",listOf(a,b),false,1200)
        assertEquals(listOf("A","B"),partial.rows.map { it.id })
        assertEquals(listOf("A"),partial.confirmed.map { it.id })
        assertEquals(listOf("A"),q.observe("window",emptyList(),false,6300).rows.map { it.id })
        assertTrue(q.observe("other",emptyList(),false,6400).rows.isEmpty())
    }
    @Test fun uncertainReorderAndDuplicateDoNotInventRowsOrMoveExistingProof() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val ambiguous=q.observe("window",listOf(a,a.copy(screenListIndex=1,screenRowY=250)),false,1200)
        assertEquals(listOf("A","B","C"),ambiguous.rows.map { it.id })
        assertTrue(ambiguous.rows.all { it.screenRowY==null })
        val moved=q.observe("window",listOf(c.copy(screenListIndex=0,screenRowY=100)),false,1500)
        assertEquals(listOf("A","B","C"),moved.rows.map { it.id })
        assertNull(moved.rows[2].screenRowY)
    }

    @Test fun coherentSingleReaderCanConfirmPresenceButNotAbsence() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,false,1000)
        assertTrue(q.confirmCurrent("window",abc,1000))
        val partial=q.observe("window",listOf(a),false,1200)
        assertEquals(3,partial.confirmed.size)
        assertFalse(q.confirmCurrent("window",listOf(a),1200))
        assertTrue(q.confirmCurrent("window",abc,1300))
    }

    @Test fun repeatedSameNewOccupantCanReplaceWithoutIndependentNodesButOmissionCannot() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val replacement=listOf(a,row("D",1),c)
        assertEquals(listOf("A","B","C"),q.observe("window",replacement,false,1200,sourceComplete=true).rows.map { it.id })
        // Lightweight preview is not a second final read.
        assertEquals(listOf("A","B","C"),q.observe("window",replacement,false,1300).rows.map { it.id })
        assertEquals(listOf("A","D","C"),q.observe("window",replacement,false,1500,sourceComplete=true).rows.map { it.id })
        assertEquals(3,q.observe("window",listOf(a),false,1600,sourceComplete=true).rows.size)
        assertEquals(3,q.observe("window",listOf(a),false,1800,sourceComplete=true).rows.size)
    }

    @Test fun independentlyReplacedSlotCannotEraseUnobservedTail() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val ad=listOf(a,row("D",1))
        q.observe("window",ad,false,1200,sourceComplete=true)
        val result=q.observe("window",ad,false,1500,sourceComplete=true)
        assertEquals(listOf("A","D","C"),result.rows.map { it.id })
        assertFalse(result.complete)
        assertNull(result.rows.last().screenRowY)
    }

    @Test fun lateCompleteReadCannotResurrectIdentityReplacedIndependently() {
        val q=RideVisualQueue<String>()
        q.observe("window",abc,true,1000)
        val ad=listOf(a,row("D",1))
        q.observe("window",ad,false,1200,sourceComplete=true)
        q.observe("window",ad,false,1500,sourceComplete=true)
        // A later inconclusive read may itself contain obsolete OCR data.
        q.observe("window",abc,false,1600)
        val old=q.observe("window",abc,true,1100)
        assertEquals(listOf("A","D","C"),old.rows.map { it.id })
    }

    @Test fun repeatedPresenceRenewsOnlyProvedIdentitiesWhileOcrIsBlocked() {
        val q=RideVisualQueue<String>()
        val first=q.observe("w",abc,true,1000)
        var ui=first.deadlines.mapValues { VisualPresenceRefresh.State(it.value,true) }
        for (at in listOf(3000L,5000L,7000L,9000L,11000L)) {
            val observed=q.observe("w",abc,false,at)
            ui=ui.mapValues { (id,state)->VisualPresenceRefresh.merge(state,
                VisualPresenceRefresh.State(observed.deadlines.getValue(id),id in observed.present),at) }
            assertTrue(ui.values.all { it.expiresAt>at })
        }
        val partial=q.observe("w",listOf(a,c),false,12000)
        ui=ui.mapValues { (id,state)->VisualPresenceRefresh.merge(state,
            VisualPresenceRefresh.State(partial.deadlines.getValue(id),id in partial.present),12000) }
        assertEquals(19000L,ui[RideVisualQueue.key(b)]!!.expiresAt)
        assertFalse(ui[RideVisualQueue.key(b)]!!.fresh)
        assertEquals(20000L,ui[RideVisualQueue.key(c)]!!.expiresAt)
    }

    @Test fun olderOcrCannotShortenHeartbeatAndScopeChangeCannotRenewOldRows() {
        val previous=VisualPresenceRefresh.State(12000,true)
        val older=VisualPresenceRefresh.State(10000,false)
        assertEquals(previous,VisualPresenceRefresh.mergeFull(older,previous,4000))
        val newerOmission=VisualPresenceRefresh.State(12000,false)
        assertEquals(newerOmission,VisualPresenceRefresh.mergeFull(previous,newerOmission,4000,preserveNewerPresence=true))
        assertEquals(older,VisualPresenceRefresh.mergeFull(older,null,4000))
        assertEquals(older,VisualPresenceRefresh.mergeFull(older,previous,12001))
        val queue=RideVisualQueue<Pair<String,String>>()
        queue.observe("window" to "filter-1",abc,true,1000)
        val changed=queue.observe("window" to "filter-2",listOf(a),false,4000)
        assertEquals(listOf("A"),changed.rows.map {it.id})
        assertNull(changed.deadlines[RideVisualQueue.key(b)])
        val newWindow=queue.observe("window-2" to "filter-2",listOf(c),false,5000)
        assertTrue(newWindow.rows.isEmpty()) // no proved first slot in new window
    }
}
