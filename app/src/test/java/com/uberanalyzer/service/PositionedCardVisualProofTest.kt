package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideCardLayout.Line
import org.junit.Assert.*
import org.junit.Test

class PositionedCardVisualProofTest {
    private fun row(id:String,index:Int)=InDriverRide(id,price=15.0+index,
        pickupAddress="Rua Origem $id, 10",dropoffAddress="Rua Destino $id, 20",
        screenListIndex=index,regionOriginalRowIndex=index,regionIdentityUnique=true,
        regionCaptureComplete=true,farePositionVerified=true,screenRowY=100+150*index,
        screenPriceLeft=20,screenPriceRight=80,screenPriceTop=90+150*index,screenPriceBottom=110+150*index)
    private val abc=listOf(row("A",0),row("B",1),row("C",2))
    private fun group(r:InDriverRide):List<Line> {
        val top=r.screenPriceTop!!
        return listOf(Line("R$ ${r.price}",20,top,80,top+20),
            Line(r.pickupAddress,20,top+25,300,top+40),
            Line(r.dropoffAddress,20,top+45,300,top+60))
    }
    private val original=abc.map(::group)

    @Test fun revisionChangesMiddleCardOnlyAndFreshRereadReprovesAAndC() {
        val before=PositionedCardVisualProof.build(abc,original,1000)
        assertEquals(3,before.size)
        val fresh=listOf(original[0],original[1].map{it.copy(left=it.left+40,right=it.right+40)},original[2])
        val proof=PositionedCardVisualProof.reprove(before,fresh,1200)
        assertEquals(listOf("A","C"),proof.map{it.row.id})
        assertTrue(proof.all{it.observedAt==1200L})
        val gate=PreviewActionGate()
        gate.admit(1000);gate.invalidate(1200)
        assertFalse(gate.canUseProof(1200))
    }

    @Test fun changedPriceDuplicateAndRealVerticalMotionCannotReprove() {
        val before=PositionedCardVisualProof.build(abc,original,1000)
        val vertical=original.map{group->group.map{it.copy(top=it.top+30,bottom=it.bottom+30)}}
        assertTrue(PositionedCardVisualProof.reprove(before,vertical,1200).isEmpty())
        val repriced=original[1].mapIndexed{i,line->if(i==0)line.copy(text="R$ 99") else line}
        assertEquals(listOf("A","C"),PositionedCardVisualProof.reprove(before,listOf(original[0],repriced,original[2]),1200).map{it.row.id})
        val duplicate=original[0].map{it.copy(top=it.top+420,bottom=it.bottom+420)}
        assertEquals(listOf("B","C"),PositionedCardVisualProof.reprove(before,original+listOf(duplicate),1200).map{it.row.id})
    }

    @Test fun scopeChangeExpiryAndOldTimestampNeverReviveCachedPosition() {
        val cache=PositionedCardVisualProof<String>()
        cache.remember("window/filterA",PositionedCardVisualProof.build(abc,original,1000),1000)
        val current=cache.revalidate("window/filterA",listOf(original[0],original[2]),1200)
        assertEquals(listOf("A","C"),current.map{it.id})
        assertTrue(current.none{it.regionCaptureComplete||it.selectionPriceLabelVerified})
        assertTrue(cache.revalidate("window/filterA",original,1100).isEmpty())
        assertTrue(cache.revalidate("window/filterB",original,1300).isEmpty())
        assertTrue(cache.revalidate("window/filterA",original,1400).isEmpty())
        cache.remember("window/filterA",PositionedCardVisualProof.build(abc,original,1500),1500)
        assertTrue(cache.revalidate("window/filterA",original,6100).isEmpty())
        cache.clear()
        assertTrue(cache.revalidate("window/filterA",original,6200).isEmpty())
    }

    @Test fun explicitCountdownChangesDoNotDestroyExactIdentityAndGeometryProof() {
        val withTimer=original.mapIndexed{ i,group -> group+Line("Expira em 00:08",120,160+150*i,230,175+150*i) }
        val before=PositionedCardVisualProof.build(abc,withTimer,1000)
        val fresh=withTimer.mapIndexed{i,group -> group.map{line ->
            val tick=if(line.text.startsWith("Expira em"))line.copy(text="Expira em 00:07") else line
            if(i==1)tick.copy(left=tick.left+40,right=tick.right+40) else tick
        }}
        assertEquals(listOf("A","C"),PositionedCardVisualProof.reprove(before,fresh,1200).map{it.row.id})
        val movedTimer=withTimer.mapIndexed{i,group -> group.map{line->
            if(i==0 && line.text.startsWith("Expira em"))line.copy(left=121,right=231) else line}}
        assertEquals(listOf("B","C"),PositionedCardVisualProof.reprove(before,movedTimer,1200).map{it.row.id})
        val ambiguous=original.mapIndexed{i,group -> group+Line("00:08",120,160+150*i,230,175+150*i)}
        val old=PositionedCardVisualProof.build(abc,ambiguous,1000)
        val tick=ambiguous.map{group->group.map{line->if(line.text=="00:08")line.copy(text="00:07") else line}}
        assertTrue("unlabelled time is ambiguous",PositionedCardVisualProof.reprove(old,tick,1200).isEmpty())
        val eta=ambiguous.map{group->group.map{line->if(line.text=="00:08")line.copy(text="Tempo restante 00:08") else line}}
        val etaWitnesses=PositionedCardVisualProof.build(abc,eta,1000)
        val etaTick=eta.map{group->group.map{line->if(line.text=="Tempo restante 00:08")line.copy(text="Tempo restante 00:07") else line}}
        assertTrue("ambiguous remaining travel time is not countdown",PositionedCardVisualProof.reprove(etaWitnesses,etaTick,1200).isEmpty())
        val addressChanged=withTimer.mapIndexed{i,group->group.map{line->
            if(i==0 && line.text==abc[0].pickupAddress)line.copy(text="Rua Outra, 100") else line}}
        assertEquals(listOf("B","C"),PositionedCardVisualProof.reprove(before,addressChanged,1200).map{it.row.id})
    }
}
