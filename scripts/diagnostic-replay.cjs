'use strict';
const fs=require('node:fs');
const assert=require('node:assert/strict');
const names={
  stage:'EVENT TREE PREVIEW SCAN QUEUE BROADCAST RECEIVER MAP BORDER LOGICAL_SCOPE LOGICAL_ADMISSION LOGICAL_INVENTORY LOGICAL_COMMAND GESTURE',
  reason:'CONTENT WINDOW HORIZONTAL VERTICAL SCROLL_UNKNOWN ACCEPTED PARTIAL REJECTED_STALE REJECTED_SCOPE CONFIRMED_EMPTY RESET SUSPENDED RESUMED HEARTBEAT FULL DRAWN CLEARED OBSERVED EXPIRED FILTER_EMPTY FILTER_REJECTED UNCONFIRMED_EMPTY INVALID_PAYLOAD WINDOW_LOST ANALYZER_HIDDEN POSITION_INVALIDATED MANUAL_TAP OVERLAY_ERROR OWNER_RELEASED RANK_RECHECK NO_CHANGE VISUAL_EMPTY DETAIL_OR_MODAL APP_ABSENT APP_PRESENT INVENTORY_UNKNOWN LIST EMPTY_LIST CONTEXT_UNKNOWN SUSPEND_REQUEST RESET_REQUEST GESTURE_REQUEST GESTURE_COMPLETED GESTURE_CANCELLED GESTURE_FAILED FILTER_CHANGED PHYSICAL_REBOUND SESSION_CHANGED',
  role:'CONTAINER COLLECTION COLLECTION_ITEM FARE RATE ADDRESS ACTION LABEL CONTROL UNKNOWN',
  band:'LEFT CENTER RIGHT TOP BOTTOM OUTSIDE'
};
const enumOf=(k,v)=>assert(names[k].split(' ').includes(v),'invalid '+k);
function keys(obj, required, optional=[]){
 assert(obj && typeof obj==='object'&&!Array.isArray(obj));
 assert(required.every(k=>Object.hasOwn(obj,k)),'missing field');
 assert(Object.keys(obj).every(k=>required.includes(k)||optional.includes(k)),'unexpected field');
}
function int(n,min,max){assert(Number.isSafeInteger(n)&&n>=min&&n<=max,'invalid integer');}
function replay(document){
 keys(document,['schemaVersion','appVersionCode','events']);
 assert.equal(document.schemaVersion,1);int(document.appVersionCode,0,2100000000);
 assert(Array.isArray(document.events)&&document.events.length<=512);
 let last=0;const timeline=[];
 // Deterministic projection of the recorded causal boundaries, not a
 // reconstruction of missing OCR. Rejected receiver messages do not mutate
 // accepted membership; map and overlay can independently change.
 let state={queue:null,receiver:null,map:null,borders:null,acceptedGeneration:null,scope:'unknown'};
 let lastAcceptedGeneration=null;
 const rejected=new Set(['REJECTED_STALE','REJECTED_SCOPE','FILTER_REJECTED','INVALID_PAYLOAD','UNCONFIRMED_EMPTY','NO_CHANGE']);
 const clearReasons=new Set(['CLEARED','RESET','CONFIRMED_EMPTY','FILTER_EMPTY','VISUAL_EMPTY','EXPIRED','WINDOW_LOST','ANALYZER_HIDDEN','POSITION_INVALIDATED','MANUAL_TAP','OVERLAY_ERROR','OWNER_RELEASED']);
 for(const e of document.events){
  keys(e,['elapsedMs','stage','reason','count','secondaryCount','flags'],['generation','revision','nodes','truncated','decisionAtMs']);
  int(e.elapsedMs,last,600000);last=e.elapsedMs;
  enumOf('stage',e.stage);enumOf('reason',e.reason);int(e.count,0,128);int(e.secondaryCount,0,128);int(e.flags,0,63);
  for(const k of ['generation','revision'])if(Object.hasOwn(e,k))int(e[k],-1000000,1000000);
  if(Object.hasOwn(e,'decisionAtMs')){int(e.decisionAtMs,0,e.elapsedMs);assert.equal(e.stage,'LOGICAL_INVENTORY')}
  if(e.stage==='LOGICAL_ADMISSION'){assert(['LIST','EMPTY_LIST','DETAIL_OR_MODAL','CONTEXT_UNKNOWN'].includes(e.reason));int(e.count,0,2);int(e.flags,0,15);}
  if(e.stage==='LOGICAL_INVENTORY'){assert(Object.hasOwn(e,'decisionAtMs'));assert(['APP_PRESENT','APP_ABSENT','INVENTORY_UNKNOWN'].includes(e.reason));int(e.count,0,2);int(e.flags,0,7);}
  if(e.stage==='LOGICAL_COMMAND'){assert(['RESET_REQUEST','SUSPEND_REQUEST'].includes(e.reason));int(e.count,0,2);assert.equal(e.flags,0);}
  if(e.stage==='TREE'){
   assert(typeof e.truncated==='boolean'&&Array.isArray(e.nodes)&&e.nodes.length===e.count);
   assert(e.nodes.length<=128);
   e.nodes.forEach((n,i)=>{keys(n,['parent','order','role','x','y','flags']);int(n.parent,-1,i-1);int(n.order,0,127);enumOf('role',n.role);enumOf('band',n.x);enumOf('band',n.y);int(n.flags,0,63);});
  }else assert(!Object.hasOwn(e,'nodes')&&!Object.hasOwn(e,'truncated'));
  if(e.stage==='QUEUE'&&!rejected.has(e.reason))state.queue=e.count;
  if(e.stage==='RECEIVER'&&!rejected.has(e.reason)){
   // The trace can begin mid-session due to ring eviction. Compare only
   // generation-bearing accepted membership in this trace.
   if(e.reason==='RESET'){state.receiver=0;lastAcceptedGeneration=null;}
   else if(e.reason!=='HEARTBEAT'){
    // Capture time and logical session also govern admission; relative
    // generation alone must not invent a rejection.
    state.receiver=e.count;
   }
   if(Object.hasOwn(e,'generation'))lastAcceptedGeneration=e.generation;
   state.acceptedGeneration=lastAcceptedGeneration;
  }
  if(e.stage==='MAP'&&(e.reason==='FULL'||clearReasons.has(e.reason)))state.map=e.count;
  if(e.stage==='BORDER')state.borders=e.count;
  if(e.stage==='LOGICAL_SCOPE'){
   if(e.reason==='RESUMED'||e.reason==='APP_PRESENT')state.scope='present';
   if(e.reason==='SUSPENDED'||e.reason==='ANALYZER_HIDDEN'||e.reason==='WINDOW_LOST'||e.reason==='DETAIL_OR_MODAL')state.scope='suspended';
   if(e.reason==='RESET'||e.reason==='APP_ABSENT'){state.scope='reset';lastAcceptedGeneration=null;}
  }
  timeline.push({ms:e.elapsedMs,stage:e.stage,reason:e.reason,count:e.count,secondary:e.secondaryCount,flags:e.flags,...(Object.hasOwn(e,'generation')?{generation:e.generation}:{}),
   ...(Object.hasOwn(e,'revision')?{revision:e.revision}:{}),...(Object.hasOwn(e,'decisionAtMs')?{decisionAtMs:e.decisionAtMs}:{}),state:{...state},
   ...(e.stage==='TREE'?{roles:e.nodes.map(n=>[n.parent,n.order,n.role,n.x,n.y,n.flags])}:{})});
 }
 return timeline;
}
module.exports={replay};
if(require.main===module){
 const filename=process.argv[2];if(!filename)throw Error('Usage: node scripts/diagnostic-replay.cjs trace.json');
 const stat=fs.statSync(filename);assert(stat.size<=8*1024*1024,'trace too large');
 process.stdout.write(JSON.stringify(replay(JSON.parse(fs.readFileSync(filename,'utf8'))),null,2)+'\n');
}
