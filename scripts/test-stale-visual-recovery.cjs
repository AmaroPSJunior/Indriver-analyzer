const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const root=path.join(__dirname,'../app/src/main/java/com/uberanalyzer/service');
const svc=fs.readFileSync(path.join(root,'UberAccessibilityService.kt'),'utf8');
assert.match(svc,/recoverCurrentEvidence\(capture, rides, isOcrSource,tailCoverage\)/);
assert.match(svc,/visualAdmission\.observe\(/);
assert.match(svc,/observedEpoch == dismissViewportEpoch/);
assert.match(svc,/recentActionable.*RideSelection\.isFresh/);
assert.match(svc,/if \(!recentActionable\) return false/);
assert.match(svc,/isGestureReady\(it\)/);
console.log('stale recovery and action barrier wiring: PASS');

const main=fs.readFileSync(path.join(root,'../MainActivity.kt'),'utf8');
assert.match(svc,/putExtra\("capture_visual_only", !recentActionable\)/);
assert.match(main,/latestCaptureAt == capture && latestCaptureGeneration == captureGen/);
assert.match(main,/capture \+ 5000L/);
assert.match(main,/allowCached = verifiedTarget == null && !confirmedEmpty && !filterEmpty && !visualOnly/);

const dismiss=svc.slice(svc.indexOf('fun performSwipeHideItem('),svc.indexOf('internal fun showRegionProjection'));
assert.match(dismiss,/if \(!RideSelection\.isFresh\(capturedAt/);
assert.doesNotMatch(dismiss,/if \(automatic && !RideSelection\.isFresh/);
assert.match(dismiss,/else if \(!isGestureReady\(ride\) \|\| recentRides\.any \{ !isGestureReady\(it\) \}\) return false/);
assert.match(dismiss,/if \(fareFilter\) \{[\s\S]*?if \(!recentFareActionable\) return false/);
const visualEmpty=svc.slice(svc.indexOf('private fun sendVisualEmptyProjection('),svc.indexOf('private fun sendEmptyProjection('));
assert.match(visualEmpty,/capture_visual_only/);
assert.doesNotMatch(visualEmpty,/capture_empty_confirmed/);
assert.match(svc,/ride\.regionOriginalRowIndex == index && ride\.regionIdentityUnique/);
assert.match(svc,/publishScan\(capture, completePrefix, isOcrSource, false, capture\.token\.startedAt, capture\.viewportEpoch, false, false\)/);
assert.match(svc,/publishScan\(capture, current, false, false, observedAt, observedEpoch, false, true,context=context\)/);
assert.match(main,/if \(visualOnly && \(settingsManager\.getDestinationDirectionFilterEnabled\(\)/);
assert.match(main,/suppressProvisional = latestCaptureVisualOnly && \(directionEnabled \|\| regionCommitted != null\)/);
console.log('No stale gestures, stale overlays, false empties or async provisional proof: PASS');

assert.match(svc,/previewActionGate\.invalidate\(now\)[\s\S]*?recentActionable=false[\s\S]*?recentVisualPositions=false/);
assert.match(main,/renderCardsUi\(limited, notifyProfit = !latestCaptureVisualOnly/);

const fare = svc.slice(svc.indexOf('private fun tryFreshFareOnly('), svc.indexOf('private fun visualCompletePrefix('));
assert.match(fare,/selectionInvalidatedAt > observedAt/);
assert.match(fare,/findRideWindow\(inDriveOnly = true\) != window/);
assert.match(fare,/recentFareProofKeys = keys/);
assert.match(fare,/recentActionable = false/);
assert.match(fare,/FareDismissEvidence\.sameRateEvidence\(matched, row\)/);
assert.match(svc,/recentFareActionable = canAct/);
