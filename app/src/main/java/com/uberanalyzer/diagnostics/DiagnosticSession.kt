package com.uberanalyzer.diagnostics

import org.json.JSONArray
import org.json.JSONObject

internal enum class TraceStage { EVENT, TREE, PREVIEW, SCAN, QUEUE, BROADCAST, RECEIVER, MAP, BORDER, LOGICAL_SCOPE, LOGICAL_ADMISSION, LOGICAL_INVENTORY, LOGICAL_COMMAND, GESTURE }
internal enum class TraceReason { CONTENT, WINDOW, HORIZONTAL, VERTICAL, SCROLL_UNKNOWN, ACCEPTED, PARTIAL, REJECTED_STALE, REJECTED_SCOPE, CONFIRMED_EMPTY, RESET, SUSPENDED, RESUMED, HEARTBEAT, FULL, DRAWN, CLEARED, OBSERVED, EXPIRED, FILTER_EMPTY, FILTER_REJECTED, UNCONFIRMED_EMPTY, INVALID_PAYLOAD, WINDOW_LOST, ANALYZER_HIDDEN, POSITION_INVALIDATED, MANUAL_TAP, OVERLAY_ERROR, OWNER_RELEASED, RANK_RECHECK, NO_CHANGE, VISUAL_EMPTY, DETAIL_OR_MODAL, APP_ABSENT, APP_PRESENT, INVENTORY_UNKNOWN, LIST, EMPTY_LIST, CONTEXT_UNKNOWN, SUSPEND_REQUEST, RESET_REQUEST, GESTURE_REQUEST, GESTURE_COMPLETED, GESTURE_CANCELLED, GESTURE_FAILED, FILTER_CHANGED, PHYSICAL_REBOUND, SESSION_CHANGED }
internal enum class NodeRole { CONTAINER, COLLECTION, COLLECTION_ITEM, FARE, RATE, ADDRESS, ACTION, LABEL, CONTROL, UNKNOWN }
internal enum class NodeBand { LEFT, CENTER, RIGHT, TOP, BOTTOM, OUTSIDE }
internal data class TraceNode(val parent:Int,val order:Int,val role:NodeRole,val x:NodeBand,val y:NodeBand,val flags:Int)
internal class TraceTree internal constructor(internal val session:Long, private val limit:Int) {
    internal val nodes=mutableListOf<TraceNode>()
    internal var truncated=false
        private set
    fun canAdd():Boolean {
        if(nodes.size<limit)return true
        truncated=true;return false
    }
    fun node(parent:Int,order:Int,role:NodeRole,x:NodeBand,y:NodeBand,flags:Int):Int {
        if(nodes.size>=limit || parent !in -1 until nodes.size) {truncated=true;return -1}
        nodes.add(TraceNode(parent,order.coerceIn(0,127),role,x,y,flags and 63))
        return nodes.lastIndex
    }
}
internal data class TraceStatus(val recording:Boolean,val events:Int,val remainingMs:Long)
internal class DiagnosticSession(
    private val clock:()->Long,
    private val maxEvents:Int=512,private val maxNodes:Int=128,
    private val activeMs:Long=600_000,private val stoppedMs:Long=300_000
) {
    private data class Entry(val elapsed:Long,val stage:TraceStage,val reason:TraceReason,
        val count:Int,val secondary:Int,val flags:Int,val generation:Long?,val revision:Long?,
        val nodes:List<TraceNode>?=null,val truncated:Boolean=false,val decisionAtMs:Long?=null)
    internal class ExportPermit private constructor(internal val session:Long) {
        companion object { internal fun issue(session:Long)=ExportPermit(session) }
    }
    private var exportPermit:ExportPermit?=null
    private var sequence=0L
    private var startAt=0L
    private var endAt=0L
    private var version=0
    private var genBase:Long?=null
    private var revBase:Long?=null
    private var lastTreeAt:Long?=null
    private val entries=ArrayDeque<Entry>()
    @Volatile private var active=false
    @Volatile private var exists=false

    private fun expire(now:Long) {
        if(exists && now>=endAt) clear()
    }
    @Synchronized fun start(appVersion:Int=0):Boolean {
        val now=clock();expire(now)
        if(exists) return false
        sequence++;startAt=now;endAt=now+activeMs;version=appVersion.coerceIn(0,2100000000)
        active=true;exists=true;genBase=null;revBase=null;lastTreeAt=null
        return true
    }
    @Synchronized fun stop() {
        val now=clock();expire(now)
        if(active){active=false;endAt=now+stoppedMs}
    }
    @Synchronized fun clear() {
        active=false;exists=false;entries.clear();genBase=null;revBase=null;lastTreeAt=null;exportPermit=null
        startAt=0;endAt=0;version=0;sequence++
    }
    @Synchronized fun status():TraceStatus {
        val now=clock();expire(now)
        return TraceStatus(active,entries.size,if(exists)(endAt-now).coerceAtLeast(0)else 0)
    }
    fun recording():Boolean = active && status().recording
    @Synchronized fun activeToken():Long? {expire(clock());return sequence.takeIf{active}}
    @Synchronized fun gestureOutcome(token:Long?, reason:TraceReason,slot:Int) {
        if(token!=null && token==sequence && active)event(TraceStage.GESTURE,reason,slot.coerceIn(0,3))
    }
    private fun append(entry:Entry) {
        while(entries.size>=maxEvents.coerceIn(1,512))entries.removeFirst()
        entries.addLast(entry)
    }
    fun event(stage:TraceStage,reason:TraceReason,count:Int=0,secondary:Int=0,flags:Int=0,
        generation:Long?=null,revision:Long?=null,decisionAt:Long?=null) {
        if(!active)return
        synchronized(this){
            val now=clock();expire(now);if(!active)return
            if(genBase==null && generation!=null)genBase=generation
            if(revBase==null && revision!=null)revBase=revision
            append(Entry(now-startAt,stage,reason,count.coerceIn(0,128),secondary.coerceIn(0,128),flags and 63,
                generation?.let{(it-(genBase?:it)).coerceIn(-1_000_000,1_000_000)},
                revision?.let{(it-(revBase?:it)).coerceIn(-1_000_000,1_000_000)},
                decisionAtMs=decisionAt?.let{(it-startAt).coerceIn(0,activeMs)}))
        }
    }
    fun beginTree():TraceTree? {
        if(!active)return null
        synchronized(this){
            val now=clock();expire(now);if(!active)return null
            if(lastTreeAt?.let{now-it<1000}==true)return null
            lastTreeAt=now
            return TraceTree(sequence,maxNodes.coerceIn(1,128))
        }
    }
    @Synchronized fun finishTree(tree:TraceTree,generation:Long?=null,revision:Long?=null) {
        val now=clock();expire(now)
        if(!active||tree.session!=sequence||tree.nodes.isEmpty())return
        if(genBase==null && generation!=null)genBase=generation
        if(revBase==null && revision!=null)revBase=revision
        append(Entry(now-startAt,TraceStage.TREE,TraceReason.OBSERVED,tree.nodes.size,0,0,
            generation?.let{(it-(genBase?:it)).coerceIn(-1_000_000,1_000_000)},
            revision?.let{(it-(revBase?:it)).coerceIn(-1_000_000,1_000_000)},tree.nodes.toList(),tree.truncated))
    }
    /** A stopped-session identity is process-local and is never serialized. */
    @Synchronized fun stoppedIdentity():Long? {
        expire(clock());return sequence.takeIf{exists&&!active}
    }
    /** Called only upon the explicit picker confirmation. The expected session
     * must still be stopped; changing or erasing it revokes the permit. */
    @Synchronized fun authorizeExport(expectedSession:Long):ExportPermit? {
        expire(clock())
        if(!exists||active||expectedSession!=sequence||entries.isEmpty())return null
        return ExportPermit.issue(sequence).also{exportPermit=it}
    }
    @Synchronized fun cancelExport(permit:ExportPermit) {
        if(exportPermit===permit)exportPermit=null
    }
    /** No disk or network. Consumes a matching single-use permit under lock
     * before copying immutable typed records, then encodes outside. */
    fun exportAuthorized(permit:ExportPermit):String? {
        val snapshot=synchronized(this){
            expire(clock())
            if(!exists||active||permit.session!=sequence||exportPermit!==permit)return null
            exportPermit=null
            version to entries.toList()
        }
        return JSONObject().put("schemaVersion",1).put("appVersionCode",snapshot.first)
            .put("events",JSONArray().apply { snapshot.second.forEach { e->
                put(JSONObject().put("elapsedMs",e.elapsed).put("stage",e.stage.name).put("reason",e.reason.name)
                    .put("count",e.count).put("secondaryCount",e.secondary).put("flags",e.flags).apply {
                        e.generation?.let{put("generation",it)};e.revision?.let{put("revision",it)}
                        e.decisionAtMs?.let{put("decisionAtMs",it)}
                        e.nodes?.let{rows->put("truncated",e.truncated).put("nodes",JSONArray().apply{
                            rows.forEach{n->put(JSONObject().put("parent",n.parent).put("order",n.order)
                                .put("role",n.role.name).put("x",n.x.name).put("y",n.y.name).put("flags",n.flags))}
                        })}
                    })
            }}).toString()
    }
}
