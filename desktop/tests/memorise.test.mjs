#!/usr/bin/env node
// Unit tests for src/engine/memorise.ts and its use in study.ts: memorisation items, generated questions, the timeline
// and the question-kind filters. Uses the same fixture as the Android core's MemoriseTest.

process.removeAllListeners('warning');
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const S = await import(pathToFileURL(join(here, '../src/engine/study.ts')).href);
const M = await import(pathToFileURL(join(here, '../src/engine/memorise.ts')).href);
const text = readFileSync(join(here, 'fixtures/memorise.studypack.json'), 'utf8');

let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);

const result = S.parsePack(text);
const pack = result.pack;
const warnings = result.issues.filter((i) => i.severity === 'warning').map((i) => i.message);

test('reads good items and warns about bad ones', () => {
    assert.ok(pack, JSON.stringify(result.issues));
    assert.deepEqual(pack.memorise.map((m) => m.id), ['tcp', 'udp', 'ip', 'dns', 'ohm', 'ohm-r', 'osi', 'rx-mix', 'rx-whole']);
    assert.ok(warnings.some((w) => w.includes('bad-kind')));
    assert.ok(warnings.some((w) => w.includes('short-seq')));
    const mix = pack.memorise.find((m) => m.id === 'rx-mix');
    assert.equal(mix.cueDiagram.elements.find((e) => e.id === 'mix').label, '?');
});

test('acronyms are asked one way, with wrong answers that keep the initials', () => {
    const qs = pack.questions.filter((q) => q.memoriseId === 'tcp');
    assert.deepEqual(qs.map((q) => q.id), ['mem-tcp-fwd']);
    const fwd = qs[0];
    assert.equal(fwd.prompt, 'What does TCP stand for?');
    assert.equal(fwd.correct, 'Transmission Control Protocol');
    assert.equal(new Set(fwd.distractors).size, 3);
    assert.ok(fwd.distractors.every((d) => d.split(' ').map((w) => w[0]).join('') === 'TCP' && d !== fwd.correct), fwd.distractors.join(' / '));
    assert.equal(fwd.variantGroup, undefined);
    assert.ok(S.isMemorisation(fwd) && !S.isCalculation(fwd));
    const dod = M.lookalikes('Department of Defense', pack.memorise, S.seededRandom(1));
    assert.ok(dod.every((d) => /^D\S+ of D\S+$/.test(d)), dod.join(' / '));
    assert.equal(M.lookalikes('of the', pack.memorise, Math.random), null);
});

test('authored distractors are used; one formula has no reverse question', () => {
    const ohm = pack.questions.find((q) => q.id === 'mem-ohm-fwd');
    assert.deepEqual(ohm.distractors, ['$V = I/R$', '$V = R/I$', '$V = I^2 R$']);
    assert.equal(pack.questions.find((q) => q.id === 'mem-ohm-rev'), undefined);
});

test('sequences make next, step and order questions', () => {
    const qs = pack.questions.filter((q) => q.memoriseId === 'osi' && q.id.startsWith('mem-'));
    assert.equal(qs.filter((q) => q.variantGroup === 'mem-osi-next').length, 6);
    assert.equal(qs.filter((q) => q.variantGroup === 'mem-osi-step').length, 7);
    assert.equal(qs.filter((q) => q.variantGroup === 'mem-osi-order').length, 4);
    assert.equal(qs.find((q) => q.id === 'mem-osi-order-1').correct, 'Physical → Data link → Network → Transport');
    for (const q of pack.questions.filter((x) => x.id.startsWith('mem-'))) {
        const d = q.distractors.map((x) => x.toLowerCase());
        assert.equal(new Set(d).size, 3, q.id);
        assert.ok(!d.includes(q.correct.toLowerCase()), q.id);
    }
});

test('diagram items carry their diagrams', () => {
    const part = pack.questions.find((q) => q.id === 'mem-rx-mix-fwd');
    assert.equal(part.diagrams.prompt.elements.find((e) => e.id === 'mix').label, '?');
    const whole = pack.questions.find((q) => q.id === 'mem-rx-whole-fwd');
    assert.ok(S.inCategory(whole, 'diagram'));
    assert.equal(whole.correct, 'Superhet receiver front end');
});

test('categories filter the pool; a run quizzes only its items', () => {
    assert.equal(pack.questions.find((q) => q.id === 'q1').memoriseId, 'osi');
    assert.ok(S.isCalculation(pack.questions.find((q) => q.id === 'q2')));
    assert.deepEqual(S.filterPool(pack.questions, null, false, new Set(['memorisation'])).map((q) => q.id), ['q2']);
    assert.ok(!S.filterPool(pack.questions, null, false, new Set(['calculation'])).some((q) => q.id === 'q2'));
    const run = S.memorisationPool(pack.questions, new Set([S.memoriseKey('mem-test', 'osi')]));
    assert.ok(run.every((q) => q.memoriseId === 'osi') && run.some((q) => q.id === 'q1'));
    assert.equal(S.buildSession(run, 'everything', {}, S.seededRandom(1)).length, 4);
});

test('generated questions are stable between imports', () => {
    assert.deepEqual(S.parsePack(text).pack.questions, pack.questions);
});

test('a pack of only memorisation items imports', () => {
    const root = JSON.parse(text);
    delete root.questions;
    const r = S.parsePack(root);
    assert.ok(r.pack, JSON.stringify(r.issues.filter((i) => i.severity === 'error')));
    assert.ok(r.pack.questions.length > 0);
});

test('skipping moves by item, not by showing, and jumps keep the round', () => {
    const items = pack.memorise.filter((m) => m.kind !== 'sequence').slice(0, 3);
    const s = { cueMs: 1000, revealMs: 1000, pauseMs: 500, repeats: 3, cycle: false };
    const inRow = M.memoriseFrames(items, (x) => x, s);
    assert.deepEqual(inRow.slice(0, 10).map((f) => f.position), [0, 0, 0, 0, 0, 0, 0, 0, 0, 1]);
    assert.equal(M.nextItem(inRow, 0), 9);
    assert.equal(M.nextItem(inRow, 4), 9);
    assert.equal(M.nextItem(inRow, 20), -1);
    assert.equal(M.previousItem(inRow, 13), 9);
    assert.equal(M.previousItem(inRow, 9), 0);
    assert.equal(M.frameOfItem(inRow, 2), 18);
    assert.equal(M.frameOfItem(inRow, 2, 2), 21);
    const cycled = M.memoriseFrames(items, (x) => x, { ...s, cycle: true });
    assert.equal(M.nextItem(cycled, 1), 3);
    assert.equal(M.frameOfItem(cycled, 1, 2), 12);
    assert.equal(M.previousItem(cycled, 12), 9);
    assert.equal(M.previousItem(cycled, 0), 0);
});

test('timeline repeats each item or cycles the set', () => {
    const items = pack.memorise.slice(0, 2);
    const s = { cueMs: 1000, revealMs: 2000, pauseMs: 500, repeats: 2, cycle: false };
    const inRow = M.memoriseFrames(items, (x) => x, s);
    assert.deepEqual(inRow.slice(0, 7).map((f) => f.entry.id), ['tcp', 'tcp', 'tcp', 'tcp', 'tcp', 'tcp', 'udp']);
    assert.deepEqual(inRow.slice(0, 3).map((f) => f.phase), ['cue', 'reveal', 'pause']);
    assert.equal(M.totalMs(inRow), 2 * 2 * 3500);
    const cycled = M.memoriseFrames(items, (x) => x, { ...s, cycle: true });
    assert.deepEqual(cycled.filter((f) => f.phase === 'cue').map((f) => f.entry.id), ['tcp', 'udp', 'tcp', 'udp']);
    const osi = pack.memorise.find((m) => m.id === 'osi');
    const one = M.showing(osi, osi, 1, { ...s, pauseMs: 0 });
    assert.equal(one.length, 9);
    assert.equal(one[7].step, 6);
    assert.deepEqual(M.clampSettings({ cueMs: 1, repeats: 99 }), { ...M.DEFAULT_MEMORISE_SETTINGS, cueMs: 500, repeats: 10 });
});

test('the sample pack has memorisation items and no warnings', () => {
    const r = S.parsePack(readFileSync(join(here, '../public/sample/demo.studypack.json'), 'utf8'));
    const w = r.issues.filter((i) => i.severity === 'warning').map((i) => i.message);
    assert.deepEqual(w, []);
    assert.equal(r.pack.memorise.length, 14);
});

test('an item may carry a longer explanation for when the run is paused', () => {
    const sample = JSON.parse(readFileSync(join(here, '../public/sample/demo.studypack.json'), 'utf8'));
    const tau = S.parsePack(JSON.stringify(sample)).pack.memorise.find((m) => m.id === 'tau');
    assert.match(tau.explain, /63/);
    assert.equal(S.parsePack(JSON.stringify(sample)).pack.memorise.find((m) => m.id === 'gbw').explain, undefined);
    sample.memorise.find((m) => m.id === 'gbw').explain = 'x'.repeat(1300);
    const r = S.parsePack(JSON.stringify(sample));
    const w = r.issues.filter((i) => i.severity === 'warning').map((i) => i.message);
    assert.ok(w.some((m) => m.includes('"gbw"') && m.includes('explanation')), w.join(' / '));
    assert.equal(r.pack.memorise.length, 14, 'a long explanation warns but keeps the item');
});

test('changing the choices mid-run keeps the place', () => {
    const run = ['A', 'B', 'C', 'D', 'E'];
    assert.deepEqual(M.rearrange(run, 2, ['A', 'B', 'C', 'E', 'F']), { order: ['A', 'B', 'C', 'E', 'F'], position: 2 });
    assert.deepEqual(M.rearrange(run, 2, ['A', 'B', 'D', 'E']), { order: ['A', 'B', 'D', 'E'], position: 2 });
    assert.deepEqual(M.rearrange(run, 4, ['A', 'B', 'X']), { order: ['A', 'B', 'X'], position: 2 });
    assert.deepEqual(M.rearrange(run, 4, ['A', 'B']), { order: ['A', 'B'], position: 1 });
    assert.deepEqual(M.rearrange(run, 1, run, (r) => [...r].reverse()), { order: ['A', 'B', 'E', 'D', 'C'], position: 1 });
    assert.equal(M.rearrange(run, 1, []), null);
});

for (const [name, fn] of tests) {
    try {
        await fn();
        passed++;
    } catch (e) {
        console.error(`FAIL ${name}\n${e.stack}`);
        process.exitCode = 1;
    }
}
console.log(`memorise: ${passed}/${tests.length} passed`);
