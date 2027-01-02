package com.uberanalyzer.diagnostics
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

internal fun exportTest(s:DiagnosticSession):String? =
    s.stoppedIdentity()?.let{s.authorizeExport(it)}?.let{s.exportAuthorized(it)}

class DiagnosticSessionTest {
    @Test fun disabledSessionNeverStoresAndStartStopTimeoutClear() {
        var time=1000L
        val s=DiagnosticSession({time}, maxEvents=3, activeMs=1000, stoppedMs=500)
        s.event(TraceStage.EVENT,TraceReason.CONTENT)
        assertNull(exportTest(s))
        assertTrue(s.start())
        repeat(5){time++;s.event(TraceStage.EVENT,TraceReason.CONTENT,count=it)}
        assertEquals(3,s.status().events)
        assertNull(exportTest(s))
        s.stop()
        val exported=JSONObject(exportTest(s)!!)
        assertEquals(3,exported.getJSONArray("events").length())
        assertEquals(2,exported.getJSONArray("events").getJSONObject(0).getInt("count"))
        time+=500
        assertNull(exportTest(s))
        assertEquals(0,s.status().events)
        s.start();time+=1000
        assertFalse(s.status().recording)
        assertNull(exportTest(s))
    }
    @Test fun treeIsBoundedTypedAndOldSessionFrameIsRejected() {
        var time=1000L
        val s=DiagnosticSession({time},maxNodes=2)
        s.start()
        val token=s.activeToken()
        val tree=s.beginTree()!!
        val root=tree.node(-1,0,NodeRole.COLLECTION,NodeBand.CENTER,NodeBand.CENTER,3)
        tree.node(root,0,NodeRole.FARE,NodeBand.LEFT,NodeBand.TOP,1)
        assertEquals(-1,tree.node(root,1,NodeRole.ADDRESS,NodeBand.RIGHT,NodeBand.TOP,0))
        s.finishTree(tree)
        assertNull(s.beginTree())
        s.stop()
        val event=JSONObject(exportTest(s)!!).getJSONArray("events").getJSONObject(0)
        val nodes=event.getJSONArray("nodes")
        assertEquals(2,nodes.length());assertTrue(event.getBoolean("truncated"))
        assertEquals(root,nodes.getJSONObject(1).getInt("parent"))
        assertEquals("FARE",nodes.getJSONObject(1).getString("role"))
        assertEquals(setOf("parent","order","role","x","y","flags"),nodes.getJSONObject(1).keys().asSequence().toSet())
        s.clear();s.start();s.finishTree(tree)
        s.gestureOutcome(token,TraceReason.GESTURE_COMPLETED,1)
        s.stop()
        assertEquals(0,s.status().events)
    }
    @Test fun epochsAreRelativeAndCountsClamped() {
        var time=2000L
        val s=DiagnosticSession({time})
        s.start()
        s.event(TraceStage.QUEUE,TraceReason.ACCEPTED,count=9999,generation=123456789,revision=998877)
        time+=17;s.event(TraceStage.QUEUE,TraceReason.PARTIAL,count=-42,generation=123456790,revision=998879)
        s.stop()
        val j=JSONObject(exportTest(s)!!).getJSONArray("events")
        assertEquals(0,j.getJSONObject(0).getLong("generation"))
        assertEquals(1,j.getJSONObject(1).getLong("generation"))
        assertEquals(2,j.getJSONObject(1).getLong("revision"))
        assertEquals(17,j.getJSONObject(1).getLong("elapsedMs"))
        assertEquals(0,j.getJSONObject(1).getInt("count"))
        assertEquals(128,j.getJSONObject(0).getInt("count"))
    }
    @Test fun syntheticTimelineCanReplayAndNoRawFieldExists() {
        var time=10L
        val s=DiagnosticSession({time})
        s.start(17801)
        val tree=s.beginTree()!!
        tree.node(-1,0,NodeRole.COLLECTION,NodeBand.CENTER,NodeBand.CENTER,2)
        tree.node(0,0,NodeRole.FARE,NodeBand.LEFT,NodeBand.TOP,4)
        s.finishTree(tree)
        time+=10;s.event(TraceStage.QUEUE,TraceReason.PARTIAL,3,2,45,generation=123456,revision=98765)
        time+=10;s.event(TraceStage.MAP,TraceReason.FULL,2)
        s.stop()
        val raw=exportTest(s)!!
        val json=JSONObject(raw)
        assertEquals(setOf("schemaVersion","appVersionCode","events"),json.keys().asSequence().toSet())
        assertFalse(raw.contains("123456"));assertFalse(raw.contains("98765"))
        assertFalse(raw.contains("address",ignoreCase=true));assertFalse(raw.contains("price",ignoreCase=true))
        println("DIAGNOSTIC_SYNTHETIC:"+raw)
        s.clear();assertNull(exportTest(s))
    }
    @Test fun disabledFastPathDoesNotReadClockOrAllocateRecordsAndActiveRingRemainsBounded(){
        var clocks=0
        var time=10L
        val s=DiagnosticSession({clocks++;time})
        repeat(100_000){s.event(TraceStage.EVENT,TraceReason.CONTENT);assertNull(s.beginTree())}
        assertEquals(0,clocks)
        s.start(17901)
        repeat(2000){time++;s.event(TraceStage.EVENT,TraceReason.CONTENT)}
        assertEquals(512,s.status().events)
        s.stop()
        assertEquals(512,JSONObject(exportTest(s)!!).getJSONArray("events").length())
    }
}
