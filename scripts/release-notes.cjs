const { execFileSync } = require('node:child_process');
const START = '<!-- analyzer-release-notes:start -->';
const END = '<!-- analyzer-release-notes:end -->';
const FALLBACK = 'As notas desta versão ainda não foram disponibilizadas.';

function buildReleaseNotes(repo, buildCode) {
    if (!Number.isSafeInteger(buildCode) || buildCode < 1) throw new Error('Versão inválida.');
    const git = (...args) => execFileSync('git', args, { cwd: repo, encoding: 'utf8' });
    const head = git('rev-parse', 'HEAD').trim();
    const tags = git('tag', '--merged', head, '--list', 'v1.0.*').split('\n')
        .map(tag => ({ tag, code: Number(/^v1\.0\.(\d+)$/.exec(tag)?.[1]) }))
        .filter(({ code }) => Number.isSafeInteger(code) && code > 0 && code < buildCode)
        .sort((a, b) => b.code - a.code);
    // A re-run publishing a new version of exactly this commit uses the same notes.
    const previous = tags.find(({ tag }) => git('rev-list', '-n', '1', tag).trim() !== head);
    const args = previous
        ? ['diff', '--no-renames', '--diff-filter=A', '--name-only', '-z', previous.tag, head]
        : ['diff-tree', '--root', '--no-commit-id', '--no-renames', '--diff-filter=A', '--name-only', '-r', '-z', head];
    const files = git(...args, '--', 'docs/release-notes/').split('\0').filter(Boolean).sort();
    const notes = [];
    for (const file of files) {
        if (!/^docs\/release-notes\/[a-zA-Z0-9_-]+\.md$/.test(file))
            throw new Error('Notas inválidas: nome de arquivo fora do padrão.');
        const contents = git('show', head + ':' + file).replace(/\r\n/g, '\n');
        const lines = contents.split('\n').map(line => line.trim()).filter(Boolean);
        if (!lines.length || lines.some(line =>
            !line.startsWith('- ') || line.length < 3 || line.length > 240 ||
            /https?:\/\/|www\.|[<>\[\]`\u0000-\u001f\u007f]/i.test(line)))
            throw new Error('Notas inválidas: use somente tópicos curtos em português, sem links nem marcação.');
        notes.push(...lines);
    }
    const curated = [...new Set(notes)];
    if (curated.length > 20 || curated.join('\n').length > 2400)
        throw new Error('Notas inválidas: o conjunto excede o limite de tamanho.');
    return [
        START, ...(curated.length ? curated : [FALLBACK]), END, '',
        'APK de testes com assinatura persistente. Instale sobre a versão anterior, sem desinstalar.',
        'Dados e permissões existentes normalmente são preservados em atualizações compatíveis.',
        'Se a versão antiga foi assinada com outra chave, será necessária uma migração inicial.', '',
    ].join('\n');
}

module.exports = { buildReleaseNotes };
if (require.main === module) process.stdout.write(buildReleaseNotes(process.cwd(), Number(process.argv[2])));
