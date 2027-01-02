const assert = require('node:assert/strict');
const { makeHistory } = require('./release-history.cjs');
const start = '<!-- analyzer-release-notes:start -->';
const end = '<!-- analyzer-release-notes:end -->';
const body = n => `${start}\n- Nota ${n}\n${end}`;
const release = (code, extra={}) => ({tag_name:`v1.0.${code}`,draft:false,prerelease:false,published_at:'2026-12-01T00:00:00Z',body:body(code),...extra});
const history=makeHistory(20,body(20),[
    release(30),release(20),release(19),release(19),release(18,{draft:true}),release(17,{prerelease:true}),
    release(16,{body:"sem notas"}),...Array.from({length:15},(_,i)=>release(i+1))
]);
assert.equal(history.installedCode,20);
assert.equal(history.releases.length,10);
assert.deepEqual(history.releases.map(x=>x.code),[20,19,16,15,14,13,12,11,10,9]);
assert.equal(history.releases[0].body,body(20));
assert.equal(history.releases[2].body,"sem notas");
assert.ok(!history.releases.some(x=>x.code>20));
console.log('Version history bundle: PASS');
const fs = require('node:fs');
const path = require('node:path');
const root=path.join(__dirname,'..');
const screen=fs.readFileSync(path.join(root,'app/src/main/java/com/uberanalyzer/AppUpdateActivity.kt'),'utf8');
const workflow=fs.readFileSync(path.join(root,'.github/workflows/android.yml'),'utf8');
const backfill=JSON.parse(fs.readFileSync(path.join(root,'app/src/main/assets/update-notes/backfill.json'),'utf8'));
assert.deepEqual(backfill.map(x=>x.code),[17201,17101,17001,16901,16801,16701,16601,16501]);
for (const row of backfill){
    assert.match(row.commitSha,/^[a-f0-9]{40}$/);
    assert.equal(row.source,`https://github.com/AmaroPSJunior/Indriver-analyzer/pull/${row.pr}`);
    assert.ok(row.notes.every(x=>typeof x==='string' && x.length>0 && x.length<=238));
}
assert.match(screen,/"Histórico de versões"/);
assert.match(screen,/ReleaseHistoryClient\.recent\(installed\)/);
assert.match(screen,/historyWorker\.execute/);
assert.match(screen,/VersionHistory\.visibleRows\(versionHistory,historyInstalledCode,installedCardVisible\)/);
assert.match(screen,/VersionHistory\.applyBackfill/);
assert.match(screen,/VersionHistory\.decode\(installed,readAssetText\(VersionHistory\.assetPath\(installed\)/);
assert.match(workflow,/node scripts\/release-history\.cjs/);
assert.match(workflow,/unzip -p .*\.history\.json.*\| cmp/);
assert.match(workflow,/unzip -p .*backfill\.json.*\| cmp/);
console.log('History updater wiring, provenance and offline APK checks: PASS');

const gradle=fs.readFileSync(path.join(root,'app/build.gradle.kts'),'utf8');
assert.match(gradle,/testImplementation\("org\.json:json:20240303"\)/);
assert.doesNotMatch(gradle,/^\s*implementation\("org\.json:/m);
