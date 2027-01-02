package com.uberanalyzer.diagnostics

import android.os.Handler
import android.os.Looper

/** One process-local opt-in session shared by native capture and map UI.
 * The scheduled expiry also clears RAM when no capture or Activity is active. */
internal object AnalyzerDiagnostics {
    val session=DiagnosticSession(android.os.SystemClock::elapsedRealtime)
    private val handler=Handler(Looper.getMainLooper())
    private val expiry=Runnable { session.status() }
    fun start(version:Int):Boolean = session.start(version).also { if(it)scheduleExpiry() }
    fun stop(){ session.stop();scheduleExpiry() }
    fun clear(){ handler.removeCallbacks(expiry);session.clear() }
    private fun scheduleExpiry(){
        handler.removeCallbacks(expiry)
        val remaining=session.status().remainingMs
        if(remaining>0)handler.postDelayed(expiry,remaining+10)
    }
}
