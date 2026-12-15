const fs = require('node:fs');
const assert = require('node:assert/strict');
const path = require('node:path');
const root = path.join(__dirname, '..', 'app/src/main/java/com/uberanalyzer');
const read = name => fs.readFileSync(path.join(root, name), 'utf8');
function check(activity, renderer) {
    assert.equal((renderer.match(/addView\(compactMainControls\(/g) || []).length, 3,
        'all three layouts get the same controls');
    assert.match(renderer, /controls\.splitScreen,[^\n]*"Dividir tela", callbacks::onSplitScreen/);
    assert.match(renderer, /controls\.settingsButton,[^\n]*"Ajustes", callbacks::onOpenSettings/);
    assert.equal((activity.match(/requestManualSplitScreen\(\)/g) || []).length, 3,
        'both manual entry points share a guard');
    assert.match(activity, /private fun requestManualSplitScreen\(\) \{[\s\S]*?SystemClock\.elapsedRealtime\(\)[\s\S]*?launchSplitScreenWithInDrive\(force = true\)/);
    assert.match(activity, /Região · \$radiusText km/);
    assert.match(activity, /"Editar raio"[\s\S]*?"Mover centro no mapa"[\s\S]*?"Desligar filtro"/);
    assert.match(activity, /tag = "compact_ride_summary"[\s\S]*?addUnverifiedRegionLabel\(this, route, visual\)/);
    assert.match(activity, /if \(route !in unverifiedRegionRoutes\) return[\s\S]*?text = "Região não verificada"/);
    assert.match(activity, /setContentView\(buildUI\(oldMap\)\)/);
    assert.match(activity, /text = "Versão \${getAppVersionName\(\)}"/);
}
if (require.main === module) { check(read('MainActivity.kt'), read('MainLayoutRenderer.kt')); console.log('Compact layout wiring passed.'); }
module.exports = check;
