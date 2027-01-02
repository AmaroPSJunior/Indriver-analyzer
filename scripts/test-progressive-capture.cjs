const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const root=path.resolve(__dirname,'../app/src/main/java/com/uberanalyzer');
const read=p=>fs.readFileSync(path.join(root,p),'utf8');
const parser=read('parser/RideParser.kt'), service=read('service/UberAccessibilityService.kt'), main=read('MainActivity.kt');
// Ensure the real OCR entry point sends the independently usable text before
// later avatar / address recovery, not just a pre-built list injected into JS.
assert.match(parser,/CapturePreviewPolicy\.publishBeforeEnrichment\(/);
const ocr=service.slice(service.indexOf('private fun performOcrScan('),service.indexOf('private fun tryImmediateFareOnly('));
assert.match(ocr,/onCoreReady\s*=\s*\{[\s\S]*?publishCapturePreview\(/);
assert.ok(ocr.indexOf('publishCapturePreview(')<ocr.indexOf('recoverScan('));
const preview=service.slice(service.indexOf('private fun publishCapturePreview('),service.indexOf('private fun tryImmediateFareOnly('));
assert.match(preview,/CapturePreviewPolicy\.canPublish\(/);
assert.match(preview,/putExtra\("capture_preview", true\)/);
assert.doesNotMatch(preview.slice(0,preview.indexOf("private fun startReadOnlyDirection(")),/processInDriverRides\(|publishScan\(|dispatchGesture\(|historyWriter|directFareCycle\.onProjection/);
assert.doesNotMatch(preview,/sendEmptyProjection\(/);
assert.match(main,/latestCapturePreview/);
assert.match(main,/if \(latestCapturePreview\) return@runOnUiThread/);
assert.match(main,/capturePreviewExpiry\.canExpire\(expiryToken, latestCapturePreview \|\| latestCaptureAt == capture\)/);
assert.match(preview,/previewActionGate\.invalidate\(observedAt\)/);
assert.match(preview,/recentActionable = false\s+recentFareActionable = false/);
assert.match(preview,/regionCapture = null/);
assert.match(preview,/CapturePreviewPolicy\.hasNewVisualEvidence/);
assert.match(service,/previewDedup\.clear\(\)\s+consecutiveStaleCaptures/);
const publish = service.slice(service.indexOf('private fun publishScan('),service.indexOf('private fun finishScan('));
assert.ok(publish.indexOf('observedAt < lastPreviewObservedAt') < publish.indexOf('recentActionable = actionable'));
assert.match(publish,/!previewActionGate\.canProject\(observedAt\)/);
for (let name of ['performSwipeHideItem','tryDismissRegion','showRegionProjection','requestHideRide','requestOpenRide']) {
  const start=service.indexOf('fun '+name+'(');
  assert(start>=0);
  assert.match(service.slice(start,start+2200),/previewActionGate\.canUseProof\(/);
}
assert.match(main,/captureAt != latestCaptureAt/);
assert.match(main,/fun onRouteDrawn\(/);
assert.match(main,/phase=route_drawn/);
assert.match(service,/scheduleVisualProbe\(\)\s+if \(isTaskPending\)/);
assert.match(service,/previewExecutor\.execute/);
assert.match(service,/latestNodePreviewAt > capture\.token\.startedAt/);
const windowSelection = service.slice(service.indexOf('private fun findRideWindow('),service.indexOf('private fun visibleAnalyzerAndRidePanes('));
assert.match(windowSelection,/TYPE_APPLICATION/);
assert.match(windowSelection,/if \(visible\.isNotEmpty\(\)\) null/);
assert.match(preview,/sendReadOnlyProjection\(projection, visible, settings, observedAt, generation, presenceOnly = true\)/);
assert.match(main,/capture_presence_only/);
assert.match(main,/refreshVisualPresence/);
assert.match(main,/RideBorderOverlay\.invalidateChangedRanks/);
assert.match(service,/startReadOnlyDirection\(projection, settings\)/);
assert.match(service,/val actualProof = !visualDirectionOnly/);
console.log('PASS progressive OCR preview wiring, action gate, expiry protection and actual line timing');
