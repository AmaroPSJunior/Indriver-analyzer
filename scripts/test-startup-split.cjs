const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const activity = fs.readFileSync(
  path.join(__dirname, '../app/src/main/java/com/uberanalyzer/MainActivity.kt'),
  'utf8',
);
const startup = activity.split('private val startupSplitCheck = Runnable {')[1]
  .split('private fun Intent?.isLauncherEntry()')[0];

assert.doesNotMatch(startup, /isOverlayPermissionGranted|isAccessibilityServiceEnabled|showPermissionChecklistDialog/,
  'Launcher must not gate screen splitting on permissions used by other features');
assert.match(startup, /StartupSplitPolicy\.shouldRun\(autoSplitEnabled\(\), hasWindowFocus\(\)\)/);
assert.match(startup, /scheduleSplitOrderCheck\(manual = false\)/);
assert.match(startup, /launchSplitScreenWithInDrive\(\)/);
assert.match(activity, /launchSplitScreenWithInDrive\(force = true\)/);
console.log('Startup split wiring passes');

assert.match(activity, /startActivity\(intent\)\s+scheduleSplitOrderCheck\(manual = showErrors/);
assert.match(activity, /splitOrderChecksRemaining = 2/);
assert.match(activity, /onStop\(\) \{\s+clearSplitOrderCheck\(\)/);
