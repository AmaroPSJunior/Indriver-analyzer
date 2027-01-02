const assert=require('node:assert/strict'), fs=require('node:fs'), path=require('node:path');
const root=path.join(__dirname,'../app/src/main/java/com/uberanalyzer');
const read=p=>fs.readFileSync(path.join(root,p),'utf8');
const service=read('service/UberAccessibilityService.kt'), ocr=read('ocr/MlKitScreenOcrEngine.kt');
const parser=read('parser/RideParser.kt'), main=read('MainActivity.kt'), db=read('db/RideHistoryManager.kt'), overlay=read('overlay/RideBorderOverlay.kt');
const failures=[];
function check(name,fn){try{fn();console.log('PASS '+name)}catch(e){failures.push(name);console.error('FAIL '+name+': '+e.message.split('\n')[0])}}
check('OCR listeners explicitly execute outside main',()=>{assert.match(ocr,/addOnSuccessListener\(ocrExecutor\)/);assert.match(ocr,/addOnFailureListener\(ocrExecutor\)/)});
check('capture lifecycle token and latest-only coalescing',()=>{assert.match(service,/CaptureCycle/);assert.match(service,/captureCycle\.isCurrent\(/);assert.match(service,/captureCycle\.finish\(/);assert.match(service,/captureCycle\.requestAnother\(/)});
check('read node data on main; parse copies in background',()=>{assert.match(service,/readPositionedAccessibilityLines/);assert.match(service,/check\(android.os.Looper.myLooper\(\) == scanHandler.looper\)/);assert.match(service,/executor.execute \{[\s\S]*?RideParser\.parseInDriverSpatialLines\(/);assert.match(service,/scanHandler.post \{[\s\S]*?commitScan\(/)});
check('experimental parser disabled in normal APK unless diagnostic opt-in',()=>{assert.match(service,/getSpatialParserDiagnosticEnabled\(\)/)});
check('capture photo work follows visible preference',()=>{assert.match(parser,/includePassengerPhotos: Boolean/);assert.match(service,/includePassengerPhotos = (?:capture|options)\.includePhotos/);assert.match(main,/photoDecoder.execute/);assert.match(main,/view.tag === binding/)});
check('history separate bounded writer and batch transaction',()=>{assert.match(service,/historyWriter\.submit\(/);assert.match(db,/fun saveBatch\(/);assert.match(db,/beginTransaction\(/);assert.match(db,/endTransaction\(/);assert.doesNotMatch(service,/db\.saveRide\(/)});
check('no rebuild for identical card projection or unchanged outlines',()=>{assert.match(main,/skipIfUnchanged = true/);assert.match(main,/lastRenderedCards/);assert.match(overlay,/bounds == window && markers == current/)});
check('privacy-safe correlation and actual overlay draw timing',()=>{assert.match(service,/putExtra\("capture_generation"/);assert.match(service,/AnalyzerTiming/);assert.match(overlay,/phase=overlay_draw/);assert.match(main,/phase=cards_commit/)});
check('every physical gesture invalidates in-flight captures before dispatch',()=>{
  assert.match(service,/pendingSelection = null\s+invalidateCaptureForGesture\(\)[\s\S]*?dispatchGesture\(/);
  assert.match(service,/fun dispatchHideGesture[^\n]*\{\s+val traceToken=[\s\S]*?gestureOutcome\(traceToken,TraceReason\.GESTURE_REQUEST,itemIndex\)\s+invalidateCaptureForGesture\(\)[\s\S]*?dispatchGesture\(/);
  assert.match(service,/fun invalidateCaptureForGesture[\s\S]*?captureCycle\.invalidate\(\)[\s\S]*?recentRides = emptyList\(\)[\s\S]*?recentWindow = null/);
  assert.match(service,/if \(gesturePending \|\| !previewActionGate\.canUseProof\(capture\) \|\| !RegionDismissSession.needsVisualScan/);
  assert.match(service,/destroyed \|\| gesturePending \|\| !captureCycle\.isCurrent\(capture.token\)/);
  const scan=service.slice(service.indexOf('private fun performOcrScan('),service.indexOf('private fun tryImmediateFareOnly('));
  assert.match(scan,/tryOpenRequestedRide\(spatial, capture.window, rideLines,[\s\S]*?capture.screenRevision\)\) return@post[\s\S]*?tryImmediateFareOnly\(/);
});
check('photo saturation retries bounded with live binding',()=>{assert.match(main,/PhotoRetryPolicy.nextDelay/); assert.match(main,/fun stillBound\(\)[\s\S]*?view.tag === binding/);});
assert.equal(failures.length,0,failures.join(', '));
