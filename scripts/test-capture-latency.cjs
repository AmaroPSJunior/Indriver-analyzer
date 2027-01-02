const assert=require('node:assert/strict'), fs=require('node:fs'), path=require('node:path');
const root=path.join(__dirname,'../app/src/main/java/com/uberanalyzer');
const service=fs.readFileSync(path.join(root,'service/UberAccessibilityService.kt'),'utf8');
const ocr=fs.readFileSync(path.join(root,'ocr/MlKitScreenOcrEngine.kt'),'utf8');
const cadence=fs.readFileSync(path.join(root,'service/CaptureCadence.kt'),'utf8');
const n=name=>Number(cadence.match(new RegExp('const val '+name+' = (\\d+)L'))[1]);
assert(n('ACTIVE_INTERVAL_MS') < n('BACKGROUND_INTERVAL_MS'));
assert(n('POST_GESTURE_SETTLE_MS') >= 400);
assert(n('POST_GESTURE_SETTLE_MS') < 1200);
assert.match(service,/CaptureCadence\.nextDelay\(/);
assert.match(service,/CaptureCadence\.POST_GESTURE_SETTLE_MS/);
// A qualified inDrive event must reach the cadence scheduler before the legacy 800 ms debounce.
const exactEventPath = service.slice(service.indexOf('// Coalesce exact inDrive content events'), service.indexOf('// Debounce other events'));
assert.match(exactEventPath,/if \(!gesturePending && hasActiveExclusionFilter\(\)\) \{\s*requestImmediateInDriverScan\(\)\s*return\s*\}/);
assert.match(service,/getAutoHideEnabled\(\)[\s\S]*getDestinationDirectionFilterEnabled\(\)[\s\S]*RegionDismissSession/);
assert.match(ocr,/CAPTURE_COOLDOWN_MS = CaptureCadence\.ACTIVE_INTERVAL_MS/);
assert.match(service,/selectionInvalidatedAt > capture\.token\.startedAt \+ 750L/);
assert.match(service,/RideSelection\.isFresh\(capturedAt/);
console.log('Capture timing wiring: PASS');
// Deterministic timing model, not a device/ML Kit benchmark. Assume each of
// three gestures is proven by a fresh capture; no extra geocoder or retries.
function timeForThree(readMs, interval, settle) {
  let now=0, start=0;
  for(let i=0;i<3;i++) {
    now+=readMs+280;
    if(i<2) {
      now=Math.max(now+settle,start+interval);
      start=now;
    }
  }
  return now;
}
const simulated=[300,450,600,750,900,1200,1500,1800];
const baseline=simulated.map(ms=>timeForThree(ms,1500,1200));
const adjusted=simulated.map(ms=>timeForThree(ms,n('ACTIVE_INTERVAL_MS'),n('POST_GESTURE_SETTLE_MS')));
const pct=(sample,p)=>sample[Math.ceil(sample.length*p)-1];
assert(adjusted.every((ms,i)=>ms<baseline[i]));
console.log('Synthetic three-dismiss latency, ms (fresh capture succeeds every time):');
console.log('baseline p50='+pct(baseline,.50)+' p95='+pct(baseline,.95));
console.log('adjusted p50='+pct(adjusted,.50)+' p95='+pct(adjusted,.95));
assert.match(service,/val token = captureCycle\.begin\(now, requested\) \?: return\s+scanHandler\.removeCallbacks\(queuedRead\)/);
console.log('Capture start retires obsolete queued timer: PASS');

assert.match(service,/CaptureCadence\.fast\([\s\S]*?asyncProofEnabled = captureCadenceSettings\.getDestinationDirectionFilterEnabled\(\)[\s\S]*?RegionDismissSession[\s\S]*?staleCount = consecutiveStaleCaptures/);
assert.match(service,/capture\.viewportEpoch != dismissViewportEpoch/);
assert.match(service,/captureViewportEpoch = observedEpoch/);
assert.match(service,/publishScan\(capture, rides, isOcrSource, confirmedEmpty, capture\.token\.startedAt, capture\.viewportEpoch,\s*actionable = rawActionable \|\| confirmedEmpty, positions = true,\s*projectionComplete = projectionComplete \|\| confirmedEmpty,tailCoverage=tailCoverage,context=context\)/);
assert.match(service,/CaptureCadence\.afterCommit\(consecutiveStaleCaptures, rides\.isNotEmpty\(\), confirmedEmpty\)/);
assert.match(ocr,/if \(isProcessing \|\|/);
console.log('Async-safe cadence, stale failure and viewport snapshot: PASS');
