package com.uberanalyzer.diagnostics

import com.uberanalyzer.service.LogicalListSession
import org.json.JSONObject
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Offline execution of the exact native policy against the sanitized causal
 * inputs and outputs. A ring may begin mid-session, so compare only after a
 * definitive LIST/EMPTY_LIST or explicit reset establishes a known state. */
internal object LogicalDiagnosticReplay {
    data class Result(val compared:Int,val unanchored:Int)
    fun run(body:String):Result {
        val doc=JSONObject(body)
        require(doc.getInt("schemaVersion")==1)
        val events=doc.getJSONArray("events")
        require(events.length()<=512)
        val policy=LogicalListSession<Int>()
        var nextWindow=0
        var anchored=false
        var compared=0
        var unanchored=0
        for(i in 0 until events.length()){
            val e=events.getJSONObject(i)
            val stage=e.getString("stage")
            val reason=e.getString("reason")
            val flags=e.getInt("flags")
            val expected=e.getInt("count")
            when(stage){
                "LOGICAL_ADMISSION"->{
                    val context=when(reason){
                        "LIST"->LogicalListSession.Context.LIST
                        "EMPTY_LIST"->LogicalListSession.Context.EMPTY_LIST
                        "DETAIL_OR_MODAL"->LogicalListSession.Context.DETAIL_OR_MODAL
                        "CONTEXT_UNKNOWN"->LogicalListSession.Context.UNKNOWN
                        else->error("Invalid context")
                    }
                    val same=flags and 1!=0
                    val window=if(same)policy.listWindow ?: ++nextWindow else ++nextWindow
                    val a=policy.admit(window,context)
                    if(anchored){
                        check(a.transition.ordinal==expected &&
                            a.allowVisual==(flags and 2!=0) && a.allowComplete==(flags and 4!=0) &&
                            a.rebindPhysical==(flags and 8!=0)){"Admission mismatch at event "+i}
                        compared++
                    }else{
                        unanchored++
                        if(context==LogicalListSession.Context.LIST || context==LogicalListSession.Context.EMPTY_LIST)anchored=true
                    }
                }
                "LOGICAL_INVENTORY"->{
                    val inventory=when(reason){
                        "APP_PRESENT"->LogicalListSession.Inventory.PRESENT
                        "APP_ABSENT"->LogicalListSession.Inventory.ABSENT
                        "INVENTORY_UNKNOWN"->LogicalListSession.Inventory.UNKNOWN
                        else->error("Invalid inventory")
                    }
                    val previous=if(flags and 2==0)null else flags and 1!=0
                    val at=e.getLong("decisionAtMs")
                    require(at in 0..600_000)
                    val answer=policy.inspectInventory(inventory,previous,flags and 4!=0,at+1)
                    if(anchored){
                        check(answer.ordinal==expected){"Inventory mismatch at event "+i}
                        compared++
                    }else unanchored++
                }
                "LOGICAL_COMMAND"->when(reason){
                    "RESET_REQUEST"->{policy.reset();anchored=true;check(expected==LogicalListSession.Transition.RESET.ordinal);compared++}
                    "SUSPEND_REQUEST"->{
                        val answer=policy.suspend()
                        if(anchored){check(answer.ordinal==expected){"Suspend mismatch at event "+i};compared++}else unanchored++
                    }
                    else->error("Invalid command")
                }
            }
        }
        return Result(compared,unanchored)
    }
}

class LogicalDiagnosticReplayTest {
    @Test fun recordedProductionDecisionsReplayWithActualPolicyAndNoWindowIds(){
        var now=1000L
        val recorder=DiagnosticSession({now})
        recorder.start(17901)
        val live=LogicalTracePolicy<String>(recorder)
        fun step(delta:Long,call:()->Unit){now+=delta;call()}
        step(1){live.admit("synthetic-window-A",LogicalListSession.Context.LIST)}
        step(10){live.admit("synthetic-window-A",LogicalListSession.Context.DETAIL_OR_MODAL)}
        step(10){live.inspectInventory(LogicalListSession.Inventory.UNKNOWN,null,true,now)}
        step(10){live.admit("synthetic-window-B",LogicalListSession.Context.LIST)}
        step(10){live.inspectInventory(LogicalListSession.Inventory.ABSENT,false,true,now)}
        step(200){live.inspectInventory(LogicalListSession.Inventory.PRESENT,true,true,now)}
        step(10){live.admit("synthetic-window-B",LogicalListSession.Context.LIST)}
        step(10){live.inspectInventory(LogicalListSession.Inventory.ABSENT,false,true,now)}
        step(349){live.inspectInventory(LogicalListSession.Inventory.ABSENT,false,true,now)}
        step(1){live.inspectInventory(LogicalListSession.Inventory.ABSENT,false,true,now)}
        step(10){live.admit("synthetic-window-C",LogicalListSession.Context.EMPTY_LIST)}
        step(10){live.suspend()}
        recorder.stop()
        val raw=recorder.exportStopped()!!
        assertFalse(raw.contains("synthetic-window"))
        assertEquals(LogicalDiagnosticReplay.Result(11,1),LogicalDiagnosticReplay.run(raw))
        val bad=JSONObject(raw);bad.getJSONArray("events").getJSONObject(9).put("count",0)
        assertTrue(runCatching{LogicalDiagnosticReplay.run(bad.toString())}.isFailure)
        println("LOGICAL_SYNTHETIC:"+raw)
    }

    @Test fun optionalExportedFixtureExecutesActualPolicyOffline(){
        val filename=System.getenv("ANALYZER_TRACE_FIXTURE") ?: return
        val file=File(filename)
        require(file.length()<=8*1024*1024)
        val result=LogicalDiagnosticReplay.run(file.readText())
        println("Logical policy replay compared=${result.compared}, unanchored=${result.unanchored}")
        assertTrue("No anchored decisions; trace inconclusive",result.compared>0)
    }
}
