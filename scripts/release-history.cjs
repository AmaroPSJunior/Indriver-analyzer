const fs = require('node:fs');

const validCode = value => Number.isSafeInteger(value) && value >= 1 && value <= 2100000000;
function makeHistory(installedCode, currentBody, releases) {
    if (!validCode(installedCode) || typeof currentBody !== 'string' || !Array.isArray(releases)) throw new Error('Histórico inválido.');
    const records = new Map([[installedCode, { code: installedCode, body: currentBody }]]);
    for (const release of releases) {
        if (!release || release.draft !== false || release.prerelease !== false || !release.published_at) continue;
        const code = Number(/^v1\.0\.(\d+)$/.exec(release.tag_name)?.[1]);
        if (!validCode(code) || code >= installedCode || records.has(code)) continue;
        // The app parses only the explicitly curated section. Bound raw legacy
        // bodies while retaining their version even if notes are unavailable.
        const body = typeof release.body === 'string' && release.body.length <= 8192 ? release.body : null;
        records.set(code, { code, body });
    }
    return { installedCode, releases: [...records.values()].sort((a,b)=>b.code-a.code).slice(0,10) };
}
module.exports = { makeHistory };
if (require.main === module) {
    const [code, current, apiJson] = process.argv.slice(2);
    const result=makeHistory(Number(code),fs.readFileSync(current,'utf8'),JSON.parse(fs.readFileSync(apiJson,'utf8')));
    process.stdout.write(JSON.stringify(result));
}
