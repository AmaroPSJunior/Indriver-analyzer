const fs = require('node:fs');
const assert = require('node:assert/strict');
const path = require('node:path');
const root = path.join(__dirname, '..');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
const screen = read('app/src/main/java/com/uberanalyzer/AppUpdateActivity.kt');
const client = read('app/src/main/java/com/uberanalyzer/update/ReleaseClient.kt');
const workflow = read('.github/workflows/android.yml');

assert.match(screen, /"O que há de novo"/, 'O atualizador deve apresentar as novidades antes da instalação');
assert.match(client, /json\.opt\("body"\) as\? String/, 'Ler apenas um valor textual opcional da mesma release consultada');
assert.match(screen, /releaseNotesSection\.visibility = if \(phase == Phase\.AVAILABLE && candidate != null\)/, 'Mostrar a seção só para uma oferta real');
assert.match(screen, /candidate\?\.notes/, 'Usar as notas vinculadas ao mesmo objeto de versão');
assert.ok(screen.indexOf('card.addView(releaseNotesSection') < screen.indexOf('card.addView(action,'), 'Notas aparecem antes do botão');
assert.match(screen, /setContentView\(ScrollView\(this\)/, 'Manter rolagem do atualizador');
assert.doesNotMatch(screen, /Html\.fromHtml|Linkify|WebView|autoLinkMask/);
assert.match(workflow, /body_path:.*release-notes\.md/, 'Release usa as notas curadas geradas, não mensagem genérica');
console.log('Contrato do atualizador de novidades passou');
