package com.uberanalyzer.diagnostics

import java.util.UUID

/** Per Activity, never saved across recreation.
 * No key is reused. AndroidX's registry routes an old result by its original
 * key, including after process recreation; a new launch never registers it.
 * No report payload or consent is persisted. */
internal class DiagnosticExportGate(private val session:DiagnosticSession) {
    data class Request(val key:String, val permit:DiagnosticSession.ExportPermit)
    private var pending:Request?=null
    @Synchronized fun begin(expectedSession:Long):Request? {
        if(pending!=null)return null
        val permit=session.authorizeExport(expectedSession) ?: return null
        return Request("diagnostic-export-"+UUID.randomUUID(),permit).also{pending=it}
    }
    @Synchronized fun isPending(key:String):Boolean = pending?.key==key
    @Synchronized fun consume(key:String,success:Boolean):DiagnosticSession.ExportPermit? {
        val request=pending?.takeIf{it.key==key} ?: return null
        pending=null
        if(!success){session.cancelExport(request.permit);return null}
        return request.permit
    }
    @Synchronized fun cancel() {
        pending?.let{session.cancelExport(it.permit)}
        pending=null
    }
}
