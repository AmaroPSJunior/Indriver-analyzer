const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const root=path.resolve(__dirname,'../app/src/main/java/com/uberanalyzer');
const read=p=>fs.readFileSync(path.join(root,p),'utf8');
const service=read('service/UberAccessibilityService.kt'), overlay=read('overlay/RideBorderOverlay.kt');
assert.match(overlay,/BorderProjectionLedger/);
assert.match(overlay,/ledger\.retain\(/);
assert.match(overlay,/ledger\.expire\(/);
assert.match(service,/retainOverlayForCurrentProof\(/);
const process=service.slice(service.indexOf('private fun processInDriverRides('),service.indexOf('private fun sendFarePruneProjection('));
assert.doesNotMatch(process,/if \(rides\.isEmpty\(\)\) com\.uberanalyzer\.overlay\.RideBorderOverlay\.clear\(\)/);
assert.doesNotMatch(process,/if \(RegionDismissSession\.needsVisualScan\) com\.uberanalyzer\.overlay\.RideBorderOverlay\.clear\(\)/);
const proof=service.slice(service.indexOf('private fun publishCapturePreview('),service.indexOf('private fun tryImmediateFareOnly('));
assert.ok(proof.indexOf('retainOverlayForCurrentProof(')>=0);
assert.ok(proof.indexOf('retainOverlayForCurrentProof(')<proof.indexOf('visualQueue.observe('));
const pending=service.slice(service.indexOf('private fun sendPendingDirectionProjection('),service.indexOf('private fun sendDirectionProgressProjection('));
assert.doesNotMatch(pending,/RideBorderOverlay\.clear\(\)/);
assert.match(service,/if \(event\.eventType == AccessibilityEvent\.TYPE_VIEW_SCROLLED\) \{[\s\S]*?if \(moved\) \{[\s\S]*?RideBorderOverlay\.clear\(\)/);
assert.match(service,/overlayPositionRecheck\.request\(now\)/);
assert.match(service,/postDelayed\(overlayPositionDeadline,\s*com\.uberanalyzer\.overlay\.OverlayPositionRecheck\.GRACE_MS\)/);
const empty=service.slice(service.indexOf('private fun sendVisualEmptyProjection('),service.indexOf('private fun sendEmptyProjection('));
assert.doesNotMatch(empty,/RideBorderOverlay\.clear\(\)/);
assert.match(process,/if \(valueEligible\.isEmpty\(\)\)[\s\S]*?if \(!recentActionable\) \{[\s\S]*?retainOverlayForCurrentProof\([\s\S]*?sendVisualEmptyProjection\(\)/);
assert.match(process,/else if \(recentVisualPositions\) \{[\s\S]*?if \(!recentActionable && capturedRides\.isEmpty\(\)\)[\s\S]*?retainOverlayForCurrentProof\(/);
console.log('PASS overlay retention wired before whole-preview admission, transient reads and async proofs; verified scroll still clears');

const main=read('MainActivity.kt');
assert.match(service,/RideCaptureRecovery\.agrees\(spatial, fallback\)/);
assert.match(service,/if \(!currentPresenceConfirmed\) \{[\s\S]*?recentActionable = false[\s\S]*?sendReadOnlyProjection/);
assert.match(service,/RideBorderOverlay\.invalidateBefore\(requiredAt\)/);
assert.match(overlay,/ledger\.invalidateBefore\(requiredAt/);
assert.match(main,/private fun expireUnconfirmedRoutes\(\)[\s\S]*?filter \{ it\.visualConfirmed \|\| it\.visualExpiresAt > now \}/);
assert.doesNotMatch(main.slice(main.indexOf('private fun scheduleCapturePreviewExpiry('),main.indexOf('private fun expireUnconfirmedRoutes(')),/displayRoutesOnMap\(emptyList/);

assert.match(service,/val omittedKnownRow = rides\.size < recentRides\.size[\s\S]*?previewActionGate\.invalidate\(observedAt\)/);

assert.match(service,/val actualProof = !visualDirectionOnly && recentActionable/);
assert.match(service,/if \(final && actualProof && dismissedIndex/);
assert.match(main,/RideSelection\.mergeDirectionProgress/);
assert.doesNotMatch(service,/preserveMissing = true/);
