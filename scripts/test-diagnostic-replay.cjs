const assert=require('node:assert/strict');
const {replay}=require('./diagnostic-replay.cjs');
const sample={schemaVersion:1,appVersionCode:17801,events:[
 {elapsedMs:1,stage:'TREE',reason:'OBSERVED',count:2,secondaryCount:0,flags:0,truncated:false,nodes:[
  {parent:-1,order:0,role:'COLLECTION',x:'CENTER',y:'CENTER',flags:2},
  {parent:0,order:0,role:'FARE',x:'LEFT',y:'TOP',flags:4}]},
 {elapsedMs:2,stage:'QUEUE',reason:'PARTIAL',count:3,secondaryCount:2,flags:45,generation:0,revision:1},
 {elapsedMs:3,stage:'MAP',reason:'FULL',count:2,secondaryCount:0,flags:0}
]};
assert.equal(replay(sample).length,3);
for(const mutate of [x=>x.events[0].nodes[1].text='secret',x=>x.events[0].nodes[1].role='private.foo',
 x=>x.events[0].nodes[1].x=42,x=>x.events[0].nodes[1].parent=7,x=>x.events[1].generation=123456789,
 x=>x.events[2].elapsedMs=0,x=>x.deviceId='id',x=>x.events[0].nodes[1].flags=256]){
 const x=JSON.parse(JSON.stringify(sample));mutate(x);assert.throws(()=>replay(x));
}
console.log('Diagnostic replay validates strict typed schema and rejects arbitrary or absolute metadata.');

// Replay a same-generation partial update, a stale rejected receiver result,
// a border-only clear, and an actual confirmed removal independently.
const row=(elapsedMs,stage,reason,count,generation)=>({elapsedMs,stage,reason,count,secondaryCount:0,flags:0,generation});
const trace={schemaVersion:1,appVersionCode:17801,events:[
 row(0,'QUEUE','ACCEPTED',3,0),row(1,'RECEIVER','ACCEPTED',3,0),row(2,'MAP','FULL',3,0),row(3,'BORDER','OBSERVED',3,0),
 row(4,'QUEUE','PARTIAL',3,1),row(5,'RECEIVER','REJECTED_STALE',0,0),row(6,'BORDER','POSITION_INVALIDATED',0,1),
 row(7,'RECEIVER','ACCEPTED',3,1),row(8,'MAP','FULL',3,1),row(9,'RECEIVER','FILTER_EMPTY',0,2),row(10,'MAP','FULL',0,2)]};
const timeline=replay(trace);assert.equal(timeline[5].state.receiver,3);assert.equal(timeline[6].state.map,3);
assert.equal(timeline[6].state.borders,0);assert.equal(timeline[8].state.map,3);assert.equal(timeline[10].state.map,0);
assert.equal(timeline[6].generation,1);
const alternate=JSON.parse(JSON.stringify(trace));alternate.events[7].generation=-1;assert.equal(replay(alternate)[7].generation,-1);
console.log('Structural causal replay: stale reject, independent border clear, confirmed membership transition.');
