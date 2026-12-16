'use strict';
// Sandbox/QA fixture only. No Android/WebView, native I/O, accessibility or network imports.
const text = value => typeof value === 'string' && value.length > 0;
const time = value => Number.isSafeInteger(value) && value >= 0;
const identity = row => row && text(row.offerId) && text(row.pickup) && text(row.dropoff)
  && Number.isSafeInteger(row.cents) && row.cents > 0
  ? {offerId:row.offerId, pickup:row.pickup, dropoff:row.dropoff, cents:row.cents} : null;
const shape = row => JSON.stringify([row.pickup, row.dropoff, row.cents]);
const key = row => JSON.stringify([row.offerId, shape(row)]);
const scope = snapshot => snapshot.context && ['session','target','window'].every(field => text(snapshot.context[field]))
  ? JSON.stringify(['session','target','window'].map(field => snapshot.context[field])) : null;
const positivelySafe = snapshot => !!scope(snapshot) && snapshot.consent === true && snapshot.focused === true
  && snapshot.split === true && snapshot.interactionEvidence === 'verified' && snapshot.touchActive === false
  && Array.isArray(snapshot.offers) && time(snapshot.interactionEpoch) && time(snapshot.revision) && time(snapshot.observedAt);
function uniqueMatch(wanted, snapshot) {
  const rows = snapshot.offers.filter(row => row &&
    (row.offerId === wanted.offerId || shape(row) === shape(wanted)));
  if (rows.length !== 1 || key(rows[0]) !== key(wanted)) return false;
  const [row] = rows;
  return row.alternative === true && row.protected === false && row.evidence === 'verified' && row.visible === true;
}
function prove(wanted, view, now) {
  const {snapshot, lineage} = view;
  return !!wanted && positivelySafe(snapshot) && time(now) &&
    snapshot.observedAt <= now && now - snapshot.observedAt <= 1_000 &&
    uniqueMatch(wanted,snapshot) && lineage.has(key(wanted)) ? {
      context: scope(snapshot), revision: snapshot.revision, observedAt: snapshot.observedAt,
      interactionEpoch: snapshot.interactionEpoch, lineage: lineage.get(key(wanted)),
      transaction: view.transaction, expected: wanted
    } : null;
}
class FakeDeclineAdapter {
  #snapshot;
  #transaction = 0;
  #lineage = new Map();
  #nextLineage = 0;
  #actions = [];
  constructor(initial) { this.replace(initial); }
  get actions() { return structuredClone(this.#actions); }
  replace(patch) {
    const previous = this.#snapshot;
    this.#snapshot = {...previous, ...structuredClone(patch)};
    const next = new Map();
    const s = this.#snapshot;
    if (positivelySafe(s)) for (const row of s.offers) {
      const id = identity(row);
      if (!id || !uniqueMatch(id,s)) continue;
      const k = key(id);
      const continuous = previous && scope(previous) === scope(s) &&
        previous.interactionEpoch === s.interactionEpoch && s.revision >= previous.revision;
      next.set(k, (continuous && this.#lineage.get(k)) || ++this.#nextLineage);
    }
    this.#lineage = next;
    this.#transaction++;
  }
  snapshot() {
    return {snapshot:structuredClone(this.#snapshot), transaction:this.#transaction, lineage:new Map(this.#lineage)};
  }
  compareAndRecord(proof, now) {
    // Hook is arbitrary fixture churn at the last possible moment. The fake never acts on an index.
    const next = this.beforeCompare; this.beforeCompare = null;
    if (next) next();
    const current = prove(proof.expected, this.snapshot(), now);
    if (!current || current.transaction !== proof.transaction || current.lineage !== proof.lineage ||
      current.context !== proof.context || current.revision !== proof.revision ||
      current.observedAt !== proof.observedAt || current.interactionEpoch !== proof.interactionEpoch) return false;
    this.#actions.push(structuredClone(proof.expected));
    return true;
  }
}
class DeclineFixture {
  #armed;
  #terminal = false;
  #adapter;
  constructor(adapter) {
    // This gate is deliberately not a drop-in wrapper for an Android action implementation.
    if (!(adapter instanceof FakeDeclineAdapter)) throw new TypeError('Synthetic fixture adapter only');
    this.#adapter = adapter;
  }
  start(row, now, delay) {
    if (this.#terminal) return 'terminal';
    const candidate = identity(row);
    const first = prove(candidate,this.#adapter.snapshot(),now);
    if (!first || !time(delay) || delay < 5_000 || delay > 120_000 || !time(now + delay)) {
      this.#armed = null; this.#terminal = true; return 'rejected';
    }
    if (this.#armed && (key(this.#armed.expected) !== key(candidate) ||
        this.#armed.context !== first.context || this.#armed.lineage !== first.lineage)) {
      this.#armed = null; this.#terminal = true; return 'rejected';
    }
    if (this.#armed) return 'already-armed';
    this.#armed = {...first, deadline:now + delay};
    return 'armed';
  }
  finish(now) {
    const original = this.#armed;
    if (this.#terminal || !original) return 'terminal';
    if (time(now) && now < original.deadline) return 'pending';
    this.#armed = null; this.#terminal = true; // Consumed even if the live compare rejects.
    if (!time(now) || now - original.deadline > 1_500) return 'rejected';
    const live = prove(original.expected,this.#adapter.snapshot(),now);
    if (!live || live.context !== original.context || live.lineage !== original.lineage ||
      live.interactionEpoch !== original.interactionEpoch || live.revision < original.revision ||
      live.observedAt < original.observedAt) return 'rejected';
    try { return this.#adapter.compareAndRecord(live,now) ? 'committed' : 'rejected'; }
    catch { return 'rejected'; }
  }
}
module.exports = { DeclineFixture, FakeDeclineAdapter };