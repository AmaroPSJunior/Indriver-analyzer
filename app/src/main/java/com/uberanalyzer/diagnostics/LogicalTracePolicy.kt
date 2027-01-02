package com.uberanalyzer.diagnostics

import com.uberanalyzer.service.LogicalListSession

/** Delegates every decision to the production policy. Only the relation to the
 * current window is recorded, never a window identity or token. */
internal class LogicalTracePolicy<W>(private val trace:DiagnosticSession,
    private val policy:LogicalListSession<W> = LogicalListSession()) {
    val epoch get()=policy.epoch
    val listWindow get()=policy.listWindow
    fun isPhysicalCurrent(window:W)=policy.isPhysicalCurrent(window)

    fun admit(window:W,context:LogicalListSession.Context):LogicalListSession.Admission {
        val same=policy.listWindow==window
        val answer=policy.admit(window,context)
        trace.event(TraceStage.LOGICAL_ADMISSION,when(context){
            LogicalListSession.Context.LIST->TraceReason.LIST
            LogicalListSession.Context.EMPTY_LIST->TraceReason.EMPTY_LIST
            LogicalListSession.Context.DETAIL_OR_MODAL->TraceReason.DETAIL_OR_MODAL
            LogicalListSession.Context.UNKNOWN->TraceReason.CONTEXT_UNKNOWN
        },count=answer.transition.ordinal,flags=(if(same)1 else 0) or (if(answer.allowVisual)2 else 0) or
            (if(answer.allowComplete)4 else 0) or (if(answer.rebindPhysical)8 else 0))
        return answer
    }
    fun inspectInventory(app:LogicalListSession.Inventory,previousWindowPresent:Boolean?,analyzerVisible:Boolean,at:Long):LogicalListSession.Transition {
        val answer=policy.inspectInventory(app,previousWindowPresent,analyzerVisible,at)
        trace.event(TraceStage.LOGICAL_INVENTORY,when(app){
            LogicalListSession.Inventory.PRESENT->TraceReason.APP_PRESENT
            LogicalListSession.Inventory.ABSENT->TraceReason.APP_ABSENT
            LogicalListSession.Inventory.UNKNOWN->TraceReason.INVENTORY_UNKNOWN
        },count=answer.ordinal, flags=(if(previousWindowPresent==true)1 else 0) or
            (if(previousWindowPresent!=null)2 else 0) or (if(analyzerVisible)4 else 0),decisionAt=at)
        return answer
    }
    fun suspend():LogicalListSession.Transition {
        val answer=policy.suspend()
        trace.event(TraceStage.LOGICAL_COMMAND,TraceReason.SUSPEND_REQUEST,count=answer.ordinal)
        return answer
    }
    fun reset(){
        policy.reset()
        trace.event(TraceStage.LOGICAL_COMMAND,TraceReason.RESET_REQUEST,count=LogicalListSession.Transition.RESET.ordinal)
    }
}
