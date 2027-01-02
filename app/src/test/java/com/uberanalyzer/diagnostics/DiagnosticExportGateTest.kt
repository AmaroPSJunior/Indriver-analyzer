package com.uberanalyzer.diagnostics

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticExportGateTest {
    private fun stopped(s:DiagnosticSession, version:Int=17901) {
        assertTrue(s.start(version))
        s.event(TraceStage.QUEUE,TraceReason.ACCEPTED,1)
        s.stop()
    }
    @Test fun oldPickerCannotAuthorizeNewSessionAndDuplicateResultIsConsumed(){
        val s=DiagnosticSession({1000L})
        val gate=DiagnosticExportGate(s)
        stopped(s,17901)
        val a=gate.begin(s.stoppedIdentity()!!)!!
        s.clear();stopped(s,18001)
        assertNull(gate.begin(s.stoppedIdentity()!!))
        val stale=gate.consume(a.key,true)!!
        assertNull(s.exportAuthorized(stale))
        val b=gate.begin(s.stoppedIdentity()!!)!!
        assertNotEquals(a.key,b.key)
        assertNull(gate.consume(a.key,true))
        assertFalse(gate.isPending(a.key))
        assertTrue(gate.isPending(b.key))
        val fresh=gate.consume(b.key,true)!!
        assertNull(gate.consume(b.key,true))
        assertEquals(18001,JSONObject(s.exportAuthorized(fresh)!!).getInt("appVersionCode"))
        assertNull(s.exportAuthorized(fresh))
    }
    @Test fun cancellationRecreationExpiryAndClearBeforeWriteFailClosed(){
        var now=1000L
        val s=DiagnosticSession({now},stoppedMs=20)
        stopped(s);val gate=DiagnosticExportGate(s)
        val a=gate.begin(s.stoppedIdentity()!!)!!
        assertNull(gate.consume(a.key,false))
        assertNull(gate.consume(a.key,true))
        val b=gate.begin(s.stoppedIdentity()!!)!!
        gate.cancel()
        val recreation=DiagnosticExportGate(s)
        assertNull(recreation.consume(b.key,true))
        val c=recreation.begin(s.stoppedIdentity()!!)!!
        val permit=recreation.consume(c.key,true)!!
        now+=20
        assertNull(s.exportAuthorized(permit))
        stopped(s)
        val d=recreation.begin(s.stoppedIdentity()!!)!!
        val p=recreation.consume(d.key,true)!!
        s.clear();stopped(s,18001)
        assertNull(s.exportAuthorized(p))
    }
    @Test fun staleConsentAndWrongRequestCannotAuthorizeAnotherExport(){
        val s=DiagnosticSession({1000L})
        stopped(s);val expectedA=s.stoppedIdentity()!!
        s.clear();stopped(s)
        val gate=DiagnosticExportGate(s)
        assertNull(gate.begin(expectedA))
        val b=gate.begin(s.stoppedIdentity()!!)!!
        assertNull(gate.consume("unrelated-key",true))
        val p=gate.consume(b.key,true)!!
        assertNotNull(s.exportAuthorized(p))
    }
    @Test fun expiryWhilePickerOpenCannotExportReplacementEvenAcrossActivityRecreation(){
        var now=1000L
        val s=DiagnosticSession({now},stoppedMs=20)
        stopped(s,17901)
        val gate=DiagnosticExportGate(s)
        val a=gate.begin(s.stoppedIdentity()!!)!!
        now+=20
        assertNull(s.stoppedIdentity())
        stopped(s,18001)
        // Exact original bug: delayed result from A arrives after B has stopped.
        val late=gate.consume(a.key,true)!!
        assertNull("old picker result exported a new diagnostic session",s.exportAuthorized(late))
        val recreated=DiagnosticExportGate(s)
        val b=recreated.begin(s.stoppedIdentity()!!)!!
        assertNotEquals(a.key,b.key)
        assertNull(recreated.consume(a.key,false))
        assertTrue(recreated.isPending(b.key))
        assertEquals(18001,JSONObject(s.exportAuthorized(recreated.consume(b.key,true)!!)!!).getInt("appVersionCode"))
    }
}
