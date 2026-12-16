'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { DeclineFixture, FakeDeclineAdapter } = require('./direction-decline-fixture.cjs');

const offer = Object.freeze({ offerId: 'synthetic-offer-a', pickup: 'synthetic-pickup', dropoff: 'synthetic-dropoff', cents: 2200 });
const other = Object.freeze({ offerId: 'synthetic-offer-b', pickup: 'synthetic-neighbor-pickup', dropoff: 'synthetic-neighbor-dropoff', cents: 3500 });
const baseline = () => ({
  context: { session: 'synthetic-session', target: 'synthetic-target', window: 'synthetic-window' },
  revision: 7, observedAt: 1_000, interactionEpoch: 0, touchActive: false,
  interactionEvidence: 'verified', consent: true, focused: true, split: true,
  offers: [{ ...offer, alternative: true, protected: false, evidence: 'verified', visible: true }, other]
});
function setup(change = () => {}) {
  const snapshot = baseline(); change(snapshot);
  const adapter = new FakeDeclineAdapter(snapshot);
  const gate = new DeclineFixture(adapter);
  return {gate, adapter};
}
function start({gate, adapter}) {
  assert.equal(gate.start(offer, 1_000, 20_000), 'armed');
  return {gate, adapter};
}
function fresh(adapter, patch = {}) {
  adapter.replace({ revision: 8, observedAt: 21_000, ...patch });
}
test('first visual render, no reset on refresh, one exact synthetic action after deadline', () => {
  const {gate, adapter} = start(setup());
  adapter.replace({revision: 8, observedAt: 10_000});
  assert.equal(gate.start(offer, 10_000, 20_000), 'already-armed');
  fresh(adapter);
  assert.equal(gate.finish(20_999), 'pending');
  assert.equal(gate.finish(21_000), 'committed');
  assert.deepEqual(adapter.actions, [offer]);
  assert.equal(gate.finish(21_001), 'terminal');
});
test('initial invisible/unknown/safety conditions do not arm and never start a timer', () => {
  for (const change of [
    s => {s.offers[0].visible = false},
    s => {s.offers[0].evidence = 'unknown'},
    s => {s.offers[0].protected = true},
    s => {s.interactionEvidence = 'unknown'},
    s => {s.touchActive = true},
    s => {s.consent = false},
    s => {s.focused = false},
    s => {s.split = false},
  ]) {
    const {gate, adapter} = setup(change);
    assert.equal(gate.start(offer, 1_000, 20_000), 'rejected');
    assert.equal(gate.finish(21_000), 'terminal');
    assert.deepEqual(adapter.actions, []);
  }
});
test('no action on duplicate identity or equivalent row, even with independent IDs', () => {
  for (const row of [{...offer}, {...offer, offerId:'synthetic-reused-ID'}]) {
    const {gate, adapter} = start(setup());
    fresh(adapter, {offers:[...baseline().offers, row]});
    assert.equal(gate.finish(21_000), 'rejected');
    assert.deepEqual(adapter.actions, []);
  }
});
test('same addresses and fare are not continuity if source identity changed; reused ID with different endpoint also rejected', () => {
  for (const replacement of [
    {...baseline().offers[0], offerId: 'synthetic-new-offer'},
    {...baseline().offers[0], dropoff: 'synthetic-new-place'}
  ]) {
    const {gate, adapter} = start(setup());
    fresh(adapter, {offers:[replacement, other]});
    assert.equal(gate.finish(21_000), 'rejected');
    fresh(adapter);
    assert.equal(gate.finish(21_001), 'terminal');
    assert.deepEqual(adapter.actions, []);
  }
});
test('after manual tap, app/target/window change, protective flag, lost consent or lost touch evidence, no action', () => {
  for (const patch of [
    {interactionEpoch:1}, {touchActive:true}, {interactionEvidence:'unknown'},
    {context:{...baseline().context, window:'synthetic-other-window'}},
    {context:{...baseline().context, target:'synthetic-other-target'}},
    {context:{...baseline().context, session:'synthetic-other-session'}},
    {split:false}, {focused:false}, {consent:false},
    {offers:[{...baseline().offers[0], protected:true}, other]},
    {offers:[{...baseline().offers[0], evidence:'unknown'}, other]},
    {offers:[{...baseline().offers[0], alternative:false}, other]},
  ]) {
    const {gate, adapter} = start(setup());
    fresh(adapter, patch);
    assert.equal(gate.finish(21_000), 'rejected');
    assert.deepEqual(adapter.actions, []);
  }
});
test('stale or future capture, missed expiration and regressing revision are not retryable', () => {
  for (const [patch, when] of [[{observedAt:19_000},21_000], [{observedAt:21_100},21_000], [{observedAt:24_000},24_000], [{revision:2},21_000]]) {
    const {gate, adapter} = start(setup());
    fresh(adapter, patch);
    assert.equal(gate.finish(when), 'rejected');
    fresh(adapter);
    assert.equal(gate.finish(when+1), 'terminal');
    assert.deepEqual(adapter.actions, []);
  }
});
test('atomic compare protects from duplicate, same-revision replacement, touch and changed revision between reads', () => {
  for (const patch of [
    {revision:9}, {interactionEpoch:1}, {touchActive:true},
    {offers:[{...baseline().offers[0], offerId:'synthetic-impostor'}, other]},
    {offers:[...baseline().offers, {...baseline().offers[0]}]},
    {context:{...baseline().context, window:'synthetic-other-window'}},
  ]) {
    const {gate, adapter} = start(setup());
    fresh(adapter);
    adapter.beforeCompare = () => adapter.replace(patch);
    assert.equal(gate.finish(21_000), 'rejected');
    assert.equal(gate.finish(21_001), 'terminal');
    assert.deepEqual(adapter.actions, []);
  }
});
test('reordering verified rows before the decision does not touch a neighbor', () => {
  const {gate, adapter} = start(setup());
  fresh(adapter,{offers:[other, baseline().offers[0]]});
  assert.equal(gate.finish(21_000), 'committed');
  assert.deepEqual(adapter.actions, [offer]);
});
test('a vanished or ambiguous offer cannot be revived by reusing every visible field', () => {
  for (const patch of [{offers:[other]}, {offers:[...baseline().offers, {...baseline().offers[0]}]},
    {touchActive:true}, {interactionEvidence:'unknown'}, {consent:false}]) {
    const {gate,adapter} = start(setup());
    adapter.replace({revision:8, observedAt:10_000, ...patch});
    adapter.replace({...baseline(), revision:9, observedAt:21_000});
    assert.equal(gate.finish(21_000), 'rejected');
    assert.deepEqual(adapter.actions, []);
  }
});
test('invalid list and adapter failures do not produce or retry a simulated action', () => {
  const {gate,adapter}=start(setup());
  fresh(adapter); adapter.beforeCompare = () => {throw new Error('synthetic unavailable')};
  assert.equal(gate.finish(21_000), 'rejected');
  assert.equal(gate.finish(21_001), 'terminal');
  assert.deepEqual(adapter.actions, []);
  const invalid = setup(s => {s.offers = null});
  assert.equal(invalid.gate.start(offer,1_000,20_000), 'rejected');
  assert.deepEqual(invalid.adapter.actions, []);
  assert.throws(() => new DeclineFixture({snapshot(){},compareAndRecord(){}}), /Synthetic fixture adapter only/);
});