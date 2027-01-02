const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const root=path.resolve(__dirname,'../app/src/main/java/com/uberanalyzer');
const read=p=>fs.readFileSync(path.join(root,p),'utf8');
const service=read('service/UberAccessibilityService.kt'),main=read('MainActivity.kt'),queue=read('service/RideVisualQueue.kt');
const preview=service.slice(service.indexOf('private fun publishCapturePreview('),service.indexOf('private fun normalizedDirectionKeys('));
const definitive=service.slice(service.indexOf('private fun publishScan('),service.indexOf('private fun finishScan('));
for(const body of [preview,definitive]) {
 assert.match(body,/logicalListSession\.admit\(window,context\)/);
 assert.match(body,/if\(!admission.allowVisual\)[\s\S]*?applyListTransition[\s\S]*?return/);
 assert.match(body,/if\(admission.rebindPhysical\)[\s\S]*?visualQueue\.rebindPhysical\((?:observedAt|now)\)/);
 assert.match(body,/if\(admission.allowComplete\) rides else rides.filter/);
}
assert.match(preview,/visualQueue\.observe\(logicalListSession\.epoch/);
assert.match(definitive,/val visualScope=logicalListSession\.epoch/);
assert.match(definitive,/val canAct=actionable && admission.allowComplete/);
assert.match(definitive,/val actualEmpty=confirmedEmpty && context==LogicalListSession.Context.EMPTY_LIST/);
assert.match(service,/applications.singleOrNull\(\)/);
const monitor=service.slice(service.indexOf('private fun checkVisualScope('),service.indexOf('private fun visibleAnalyzerAndRidePanes('));
assert.match(monitor,/logicalListSession\.inspectInventory/);
assert.match(monitor,/if\(reset\) \{\s*visualQueue\.clear\(\)/);
assert.match(monitor,/else \{\s*visualQueue\.rebindPhysical\((?:observedAt|now)\)\s*visualProjection=visualQueue.suspendedSnapshot\(\)/);
assert.match(monitor,/putExtra\(if\(reset\) "capture_scope_reset" else "capture_membership_suspended",true\)/);
assert.match(monitor,/previewActionGate\.invalidate\(now\)/);
assert.match(service,/screenContext\(geometry,positioned\)!=LogicalListSession.Context.LIST[\s\S]*?logicalListSession\.isPhysicalCurrent/);
assert.match(service,/if\(!CapturePreviewWatch.visible \|\| !logicalListSession.isPhysicalCurrent\(physicalWindow\)\) return false/);
assert.match(service,/if\(listEmpty\) putExtra\("capture_empty_confirmed", true\)\s*else putExtra\("capture_filter_empty",true\)/);
assert.match(main,/val changedSession=session!=latestListSession/);
assert.match(main,/val changedPhysical=window!=latestVisualWindow/);
assert.match(main,/if\(changedSession\) \{\s*latestCapturedRoutes=emptyList\(\)/);
assert.match(main,/if\(scopeReset\) clearVisibleMembership\(\) else suspendVisibleMembership\(capture\)/);
const lifecycle=main.slice(main.indexOf('override fun onStart('),main.indexOf('private fun syncRegionDismissSession('));
assert.match(lifecycle,/suspendVisibleMembership\(\)/);
assert.doesNotMatch(lifecycle,/clearVisibleMembership\(\)/);
assert.match(main,/if\(authoritativeEmpty\) reconcileVisibleRanks\(emptyList\(\)\)/);
assert.match(main,/if\(capture<=0L && \(latestListSession!=null \|\| isInMultiWindowMode\)\) return/);
assert.match(queue,/val independentlyConfirmed=positionMatches && observedAt-first>=350L/);
assert.match(queue,/physicalRebindKeys=allKnownEntries\(\).mapNotNull/);
console.log('Logical list context, suspension, separate physical proof, filter empty and notification admission wired.');

assert.match(definitive,/if\(!CapturePreviewWatch.visible\) \{[\s\S]*?logicalListSession.suspend\(\)[\s\S]*?return/);
assert.match(monitor,/replacement && names.all\{it!=null\} -> LogicalListSession.Inventory.ABSENT/);
assert.match(monitor,/overlapWidth\*4L>=maxOf\(b.width\(\),before.bounds.width\(\)\)\*3L/);
assert.match(service,/hints.selectedListTab=true/);
assert.match(read('service/RideOpenEvidence.kt'),/listTabSelected && navigation/);
assert.match(queue,/if\(k in physicalRebindKeys\) minOf\(deadline,physicalRebindAt\)/);

assert.match(queue,/precedingRebind!!\.captureId!=completeCaptureId && observedAt-precedingRebind.at>=350L/);
assert.match(definitive,/completeCaptureId=capture.token.generation/);
assert.match(queue,/val rebindPrefix=twoCurrentRebindProofs/);

assert.match(queue,/val rebindPrefix=twoCurrentRebindProofs/);
assert.match(queue,/hiddenHistorical=history.drop\(tailSlots\).take\(maxHiddenHistorical\)/);
assert.match(queue,/if \(hiddenHistorical.isNotEmpty\(\) \|\| current!=scope/);
