const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { buildReleaseNotes } = require('./release-notes.cjs');

const repo = fs.mkdtempSync(path.join(os.tmpdir(), 'release-notes-test-'));
const git = (...args) => execFileSync('git', args, { cwd: repo, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
const note = (name, content) => {
    fs.mkdirSync(path.join(repo, 'docs/release-notes'), { recursive: true });
    fs.writeFileSync(path.join(repo, 'docs/release-notes', name), content);
};
const commit = message => { git('add', '.'); git('commit', '-m', message); };
try {
    git('init');
    git('config', 'user.name', 'Release Notes Test');
    git('config', 'user.email', 'test@example.invalid');
    note('old.md', '- Nota anterior que não deve reaparecer.\n');
    commit('old');
    git('tag', 'v1.0.17201');
    note('new-updater.md', '- Veja as novidades antes de baixar.\n');
    commit('technical commit details not shown');
    note('new-routes.md', '- As rotas mantêm sua apresentação.\n');
    commit('second change');
    const body = buildReleaseNotes(repo, 17301);
    assert.match(body, /<!-- analyzer-release-notes:start -->/);
    assert.match(body, /- Veja as novidades antes de baixar\./);
    assert.match(body, /- As rotas mantêm sua apresentação\./);
    assert.doesNotMatch(body, /Nota anterior|technical commit details/);
    assert.match(body, /<!-- analyzer-release-notes:end -->[\s\S]*?Instale sobre a versão anterior/);
    git('tag', 'v1.0.17301');
    assert.equal(buildReleaseNotes(repo, 17302), body, 'retry on same commit must retain notes');
    fs.writeFileSync(path.join(repo, 'README.md'), 'unrelated\n');
    commit('unrelated update without notes');
    const fallback = buildReleaseNotes(repo, 17401);
    assert.match(fallback, /As notas desta versão ainda não foram disponibilizadas\./);
    assert.doesNotMatch(fallback, /Veja as novidades|As rotas mantêm/);
    // Do not publish arbitrary file contents or identifiers, logs, links or markdown headings.
    note('unsafe.md', '# Raw content\nhttps://example.invalid/private?token=123\n');
    commit('invalid release note');
    assert.throws(() => buildReleaseNotes(repo, 17501), /Notas inválidas/);
    console.log('Geração de notas de release: somente novidades curadas, fallback e retry conferidos');
} finally {
    fs.rmSync(repo, { recursive: true, force: true });
}
