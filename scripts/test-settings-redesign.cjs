const fs=require('node:fs'), assert=require('node:assert/strict');
const read=n=>fs.readFileSync('app/src/main/java/com/uberanalyzer/'+n+'.kt','utf8');
const ui=read('SettingsActivity'), renderer=read('SettingsLayoutRenderer'), design=read('UiDesign');
for (const label of ['Ajustes','Controles do Analyzer','Metas de ganho','Editar metas e alertas  ›','Filtros e automações','Aparência','Cores e legendas','Atualizações','Salvar preferências']) assert.ok((ui+renderer).includes('"'+label+'"'),label);
for (const [name,style] of [['AURORA','Aurora'],['COCKPIT','Cockpit'],['FLOW','Flow']]) {
  assert.ok(renderer.includes(style+'Settings'));
  assert.ok(design.includes('LayoutId.'+name)||name==='AURORA');
}
assert.equal((design.match(/if \(dark\) Palette\(/g)||[]).length,3);
assert.match(ui,/val visual = settingsPalette\(\)/);
assert.match(ui,/MODE_NIGHT_FOLLOW_SYSTEM/);
assert.doesNotMatch(ui,/getThemeMode\(|setThemeMode\(/);
assert.match(design,/fun settingsPaletteFor[\s\S]+return resolvePalette\(rawId, systemDark\)/);
assert.doesNotMatch(ui,/HorizontalScrollView/);
assert.match(ui,/AppUpdateActivity\.open\(this@SettingsActivity\)/);
assert.match(ui,/override fun onSaveInstanceState/);
assert.match(ui,/pendingInputs|settingsDraft/);
assert.match(ui,/labelFor = field\.id/);
for (const key of ['MinKmValue','MinHourValue','HighProfitAlertKm','ProtectHighProfitEnabled','ProtectHighProfitRate','AutoHideEnabled','ConfirmHideBelowMinKm','RatingColor','CategoryColor']) assert.ok(ui.includes('settings.set'+key),key);
assert.match(renderer,/minHeight = dp\(context, 48\)/);
console.log('Settings hierarchy, theme pairs, controls, narrow layout and draft wiring verified');

assert.match(renderer,/private fun navigate\(/);
assert.match(renderer,/enum class SettingsPage/);
assert.match(renderer,/screen == SettingsPage\.HOME[\s\S]*parts\.dirty\(\)/);
assert.match(renderer,/chevron/);
assert.doesNotMatch(renderer,/expandido|recolhido|toggle\(/);
assert.match(ui,/onBackPressedDispatcher\.addCallback/);
assert.match(ui,/Layout atual:/);

assert.match(ui,/SwitchCompat/);
assert.match(ui,/Ocultar abaixo do piso[\s\S]*Pedir confirmação/);

assert.match(ui,/onMeasure\(widthMeasureSpec: Int, heightMeasureSpec: Int\)/);
assert.match(ui,/orientation = if \(sideBySide\) HORIZONTAL else VERTICAL/);
assert.match(ui,/automationCard\(autoHideCheck/);
assert.match(ui,/automationCard\(confirmHideCheck/);
assert.match(ui,/automationCard\(protectHighProfitCheck/);
assert.match(ui,/preferências pendentes também serão salvas/);


// API 26 uses the common theme; API 27+ adds the supported navigation-bar attribute.
const themeRoot = require('node:path').join(__dirname, '../app/src/main/res');
const baseTheme = require('node:fs').readFileSync(require('node:path').join(themeRoot, 'values/themes.xml'), 'utf8');
const theme27 = require('node:fs').readFileSync(require('node:path').join(themeRoot, 'values-v27/themes.xml'), 'utf8');
require('node:assert/strict').doesNotMatch(baseTheme, /android:windowLightNavigationBar/);
require('node:assert/strict').match(baseTheme, /Theme.UberAnalyzer" parent="Theme.UberAnalyzer.Base"/);
require('node:assert/strict').match(theme27, /Theme.UberAnalyzer" parent="Theme.UberAnalyzer.Base"/);
require('node:assert/strict').match(theme27, /android:windowLightNavigationBar/);
