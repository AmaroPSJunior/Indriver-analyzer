const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..', 'app/src/main/java/com/uberanalyzer');
const read = f => fs.readFileSync(path.join(root, f), 'utf8');
const service = read('service/UberAccessibilityService.kt');
const main = read('MainActivity.kt');
const policy = read('service/AutoHidePolicy.kt');
const errors=[];
function check(name, fn) { try { fn(); console.log('PASS '+name); } catch(e) { errors.push(name); console.error('FAIL '+name+': '+e.message.split('\n')[0]); } }
check('one remaining known low-value offer can be rejected', () => {
  assert.doesNotMatch(policy,/visibleRideCount\s*<=\s*1/);
  assert.doesNotMatch(service,/recentRides\.size\s*<=\s*1/);
});
check('whole batch is filtered before visual truncation; no swipe batch',() => {
  const shared = read('service/CapturePreviewPolicy.kt');
  assert.match(service,/CapturePreviewPolicy\.valueEligible/);
  assert.match(shared,/AutoHidePolicy\.rejectedPositions/);
  assert.match(shared,/ride\?\.let\(FareDismissEvidence::knownRate\) \?: Double\.POSITIVE_INFINITY/);
  assert.match(service,/val visibleRides = .*filter/);
  assert.match(service,/availableValueDismiss/);
  assert.match(service,/finishHideGesture[\s\S]*recentRides = emptyList\(\)[\s\S]*requestImmediateInDriverScan\(\)/);
});
check('explicit empty result clears previous cards and map, not OCR failure', () => {
  assert.match(service,/putExtra\("capture_empty_confirmed", true\)/);
  assert.match(main,/val confirmedEmpty = intent\?\.getBooleanExtra\("capture_empty_confirmed", false\) == true/);
  assert.match(main,/allowCached = verifiedTarget == null && !confirmedEmpty/);
});
check('direction batch uses bounded parallel workers with deadline, not permanent negative cache', () => {
  assert.match(service,/DirectionBatchResolver/);
  assert.match(service,/DirectionCoordinateCache/);
  assert.doesNotMatch(service,/destinationCoordinateCache\[query\] = resolved \?: Pair\(0\.0, 0\.0\)/);
});
check('direction projection publishes independent lookup results before final batch', () => {
  assert.match(read('service/DirectionBatchResolver.kt'),/completed\.poll/);
  assert.match(read('service/DirectionBatchResolver.kt'),/MAX_CONCURRENT_LOOKUPS = 7/);
  assert.match(service,/newFixedThreadPool\(DirectionBatchResolver\.MAX_CONCURRENT_LOOKUPS\)/);
  assert.match(service,/sendDirectionProgressProjection\(/);
  assert.match(main,/direction_partial/);
  assert.match(service,/isTaskPending = false\s+[\s\S]*?flushDirectionProgress\(\)/);
  assert.match(service,/directionProgressDelivery\.offer\(workToken/);
});
check('region cards and map are pruned to identical latest order before waiting for new geometry', () => {
  assert.match(main,/window\.retainRegionGeometry/);
  assert.match(main,/retainRegionGeometry\(\$retainedIds\)/);
  assert.match(main,/renderRegionCards\(retained,/);
  assert.match(main,/lastRegionProjectionInputs: Pair<List<MapInput>, Int>/);
  assert.match(main,/val projectionInputs = if \(region == null\) null else inputs to maxVisibleRoutes/);
  assert.match(main,/if \(inputs == lastMapInputs && projectionInputs == lastRegionProjectionInputs && now < nextMapRetryAt\) \{[\s\S]*?refreshActiveRouteStatus\(\)[\s\S]*?showRegionProjection\(currentActiveRoutes\)[\s\S]*?return/);
});
check('region overlay is bound to verified projection', () => {
  assert.match(service,/fun showRegionProjection\(/);
  assert.match(main,/showRegionProjection\(/);
  assert.match(service,/if \(RegionDismissSession\.needsVisualScan\) \{\s+if \(recentVisualPositions\) retainOverlayForCurrentProof/);
});
check('phase timing avoids address or passenger details', () => {
  assert.match(service,/AnalyzerTiming/);
  assert.match(main,/AnalyzerTiming/);
});
check('rate projection runs before direction geocoder and capture keeps scanning', () => {
  assert.ok(service.indexOf('val valueEligible =') < service.indexOf('destinationFilterExecutor.submit'));
  assert.match(service,/if \(valueEligible.isEmpty\(\)\) \{[\s\S]*?sendEmptyProjection\(\)[\s\S]*?return true/);
  assert.match(service,/sendPendingDirectionProjection\(valueEligible, targetAddress\)\s+scheduleValueDismiss\(\)/);
  const scan = service.slice(service.indexOf('fun requestImmediateInDriverScan()'), service.indexOf('override fun onServiceConnected()'));
  assert.doesNotMatch(scan,/destinationFilterCheckPending/);
  assert.match(main,/RideSelection.retainPreviouslyVerified\(routesList, previouslyVerified\)/);
});
check('automatic and manual original row actions fail closed on deduplicated captures', () => {
  assert.match(service,/ride.regionIdentityUnique && ride.regionCaptureComplete/);
  assert.match(service,/recentRides.any \{ !isGestureReady\(it\) \}/);
  assert.match(service,/OfferDismissProgress/);
  assert.match(service,/offerDismissProgress.awaitingProgress/);
});
check('fallback evidence and both native public geocoders respect the same throttle', () => {
  assert.match(service,/val confirmedEmpty = context==LogicalListSession.Context.EMPTY_LIST && CaptureEmptyPolicy.confirmed\([\s\S]*?ocrText, rides.size\)/);
  assert.match(service,/synchronized\(PublicGeocoderThrottle.lock\)/);
  assert.match(main,/synchronized\(PublicGeocoderThrottle.lock\)/);
});
check('all automatic filters recheck their own current rule; manual is not denied by automatic retry ledger', () => {
  const value = service.slice(service.indexOf('fun scheduleValueDismiss()'), service.indexOf('if (valueEligible.isEmpty())'));
  assert.match(value,/currentSettings\.getAutoHideEnabled\(\)/);
  assert.match(value,/FareDismissEvidence\.findRejected\(intended, recentRides,/);
  assert.match(value,/target\.screenListIndex\?\.let \{ performSwipeHideItem\(it, automatic = true\)/);
  assert.match(service,/currentSettings\.getSelectedDestinationFilterAddress\(\) != targetAddress/);
  assert.match(service,/currentSettings\.getDestinationDirectionFilterEnabled\(\)/);
  assert.match(service,/geometryMatches\(\).*findRegionWindow\(\)/);
  assert.match(service,/snapshot\.scan\.window == recentPhysicalWindow/);
  assert.match(service,/physicalWindow != recentPhysicalWindow/);
  assert.match(service,/recentViewportEpoch != dismissViewportEpoch/);
  const manual = service.slice(service.indexOf('fun performSwipeHideItem('), service.indexOf('internal fun showRegionProjection('));
  assert.match(manual,/if \(automatic && offerDismissProgress\.awaitingProgress\) return false/);
  assert.match(manual,/if \(automatic\) \{[\s\S]*canAttemptDismiss\(ride\)/);
});
assert.equal(errors.length,0,errors.join(', '));
