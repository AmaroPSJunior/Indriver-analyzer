const assert = require('node:assert/strict');
const fs = require('node:fs');
const source = fs.readFileSync(require('node:path').join(__dirname,
    '../app/src/main/java/com/uberanalyzer/MainActivity.kt'), 'utf8');

const region = source.slice(source.indexOf('    private fun regionPoint('), source.indexOf('    private fun displayRoutesOnMap('));
assert.doesNotMatch(region, /\b(?:stationaryRegionFix|hasSpeed|speedAccuracyMetersPerSecond|showStoppedRegionMessage)\b/);
assert.doesNotMatch(source, /\bregionMotionGuard\b/);
const activation = region.slice(region.indexOf('    private fun showRegionRadiusDialog('), region.indexOf('    private fun startRegionMapEdit('));
assert.equal((activation.match(/regionCenterForActivation\(keepCenter\)/g) || []).length, 2);
assert.ok(activation.lastIndexOf('regionCenterForActivation(keepCenter)') > activation.indexOf('{ radius, picker ->'));
assert.match(activation, /commitRegion\(RegionSelection\(center.point, radius\)\)/);
assert.match(region, /RegionUiSafety.pickRegionCenter\(keepCenter, fresh, displayedRegionMarker, stored, fine, coarse\)/);
const editing = region.slice(region.indexOf('    private fun startRegionMapEdit('), region.indexOf('    private fun syncRegionControls('));
assert.doesNotMatch(editing, /currentRegionFix|lastRegionGps|LocationManager/);
const preview = source.slice(source.indexOf('            fun onRegionPreview('), source.indexOf('            fun proposeDirectionPin('));
assert.doesNotMatch(preview, /currentRegionFix|stationaryRegionFix|lastRegionGps/);
const callback = source.slice(source.indexOf('                override fun onLocationChanged('), source.indexOf('                override fun onStatusChanged('));
assert.doesNotMatch(callback, /regionCommitted\s*=|regionDraft\s*=|commitRegion\(/);
console.log('Region GPS wiring passed: activation fixes center once, editing is independent, live GPS cannot recenter.');
