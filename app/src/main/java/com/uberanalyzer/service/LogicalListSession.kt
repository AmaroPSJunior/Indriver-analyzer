package com.uberanalyzer.service

/** Logical roster lifetime is separate from physical window identity, list
 * context, visibility and gesture proof. All calls are on the service thread. */
internal class LogicalListSession<W> {
    enum class Context { LIST, EMPTY_LIST, DETAIL_OR_MODAL, UNKNOWN }
    // ABSENT means a complete inventory proves another application replaced
    // the original split pane, not merely that one root is unavailable.
    enum class Inventory { PRESENT, ABSENT, UNKNOWN }
    enum class Transition { NONE, SUSPEND, RESET }
    data class Admission(val allowVisual:Boolean,val allowComplete:Boolean,val rebindPhysical:Boolean,
        val transition:Transition=Transition.NONE)

    var epoch=1L
        private set
    var listWindow:W?=null
        private set
    private var suspended=true
    private var absentAt=0L

    fun admit(window:W,context:Context):Admission {
        if(context==Context.DETAIL_OR_MODAL) return Admission(false,false,false,suspend())
        if(context==Context.UNKNOWN) {
            if(suspended || listWindow!=window) return Admission(false,false,false,suspend())
            // Independently observed known identities may refresh a partial
            // picture, never admit a new roster or automatic gesture.
            return Admission(true,false,false)
        }
        val rebind=suspended || listWindow!=window
        listWindow=window
        suspended=false
        absentAt=0L
        return Admission(true,true,rebind)
    }

    fun inspectInventory(app:Inventory, previousWindowPresent:Boolean?, analyzerVisible:Boolean,at:Long):Transition {
        val physicalLost=previousWindowPresent==false
        if(app==Inventory.ABSENT && at>0L) {
            if(absentAt>0L && at-absentAt>=350L) {
                reset()
                return Transition.RESET
            }
            if(absentAt==0L) absentAt=at
        } else absentAt=0L
        return if(!analyzerVisible || physicalLost || app==Inventory.ABSENT) suspend() else Transition.NONE
    }

    fun suspend():Transition {
        if(suspended) return Transition.NONE
        suspended=true
        return Transition.SUSPEND
    }
    fun reset() {
        epoch++
        absentAt=0L
        listWindow=null
        suspended=true
    }
    fun isPhysicalCurrent(window:W):Boolean = !suspended && listWindow==window
}
