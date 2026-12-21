#!/usr/bin/env node
// Unit tests for src/engine/recall.ts (the spaced-review scheduler, mastery and calibration) and its use in study.ts.
// The numbers match the Android app's RecallTest, so both apps schedule a question the same way.

process.removeAllListeners('warning');
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const R = await import(pathToFileURL(join(here, '../src/engine/recall.ts')).href);
const S = await import(pathToFileURL(join(here, '../src/engine/study.ts')).href);
const fixtureText = readFileSync(join(here, 'fixtures/TEST101-sample.studypack.json'), 'utf8');

let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);
const DAY = R.DAY_MS;
const near = (a, b, eps = 1e-6) => assert.ok(Math.abs(a - b) < eps, `${a} is not ${b}`);

function q(id, topic, extra = {}) {
    return {
        packId: 'p',
        id,
        topicId: topic,
        difficulty: 2,
        prompt: `Prompt ${id}`,
        correct: `right ${id}`,
        distractors: [`d1 ${id}`, `d2 ${id}`, `d3 ${id}`],
        explanation: `because ${id}`,
        tags: [],
        ...extra,
    };
}

test('recall is 90 % after `stability` days, and the interval at 90 % is the stability', () => {
    near(R.retrievability(10, 10), 0.9);
    near(R.intervalDays(10), 10);
    assert.ok(R.intervalDays(10, 0.8) > 10);
    assert.equal(R.retrievability(0, 3), 0);
});

test('first reviews start from the FSRS weights; success grows stability, a lapse shrinks it', () => {
    near(R.review(0, 0, R.GOOD, 0).stability, 3.7145);
    near(R.review(0, 0, R.AGAIN, 0).stability, 0.4872);
    const good = R.review(3.7145, 5, R.GOOD, 4);
    assert.ok(good.stability > 3.7145);
    const lapse = R.review(20, 5, R.AGAIN, 20);
    assert.ok(lapse.stability < 20);
    assert.ok(lapse.difficulty > 5);
});

test('a guess grows the memory less than a plain right answer, a sure one more', () => {
    const at = (g) => R.review(5, 5, g, 5).stability;
    assert.ok(at(R.HARD) < at(R.GOOD));
    assert.ok(at(R.GOOD) < at(R.EASY));
    assert.equal(R.grade(true, 'guess', true), R.HARD);
    assert.equal(R.grade(true, 'sure', false), R.GOOD, 'sure on a new question is only Good');
    assert.equal(R.grade(true, 'sure', true), R.EASY);
    assert.equal(R.grade(false, 'sure', true), R.AGAIN);
});

test('relearning on the same day does not stretch the memory', () => {
    const s = R.review(5, 5, R.GOOD, 0.2);
    near(s.stability, 5);
});

test('answers schedule the question: due after its interval, mastery rises with stability', () => {
    let h = S.recordAnswer(undefined, true, true, 1000);
    assert.ok(!R.isDue(h, DAY));
    assert.ok(R.isDue(h, 5 * DAY));
    assert.equal(R.mastery(h), 'familiar');
    h = { ...h, stability: 30 };
    assert.equal(R.mastery(h), 'mastered');
    assert.equal(R.mastery(S.recordAnswer(h, false, true, 40 * DAY)), 'attempted');
    assert.equal(R.mastery(undefined), 'not-started');
    assert.ok(!R.isDue(undefined, 0), 'never answered is not due');
});

test('a due session asks the lowest recall first, interleaving topics', () => {
    const p = [q('a', 't1'), q('b', 't1'), q('c', 't2'), q('d', 't2'), q('e', 't3')];
    const history = {
        'p/a': { ...S.emptyHistory(), seen: 1, lastAt: 1, lastCorrect: true, stability: 1, difficulty: 5 },
        'p/b': { ...S.emptyHistory(), seen: 1, lastAt: 1, lastCorrect: true, stability: 2, difficulty: 5 },
        'p/c': { ...S.emptyHistory(), seen: 1, lastAt: 1, lastCorrect: true, stability: 3, difficulty: 5 },
        'p/d': { ...S.emptyHistory(), seen: 1, lastAt: 1, lastCorrect: true, stability: 500, difficulty: 5 },
    };
    const now = 10 * DAY;
    assert.equal(S.sessionSize(p, 'due', history, undefined, now), 3);
    const s = S.buildSession(p, 'due', history, S.seededRandom(1), undefined, now);
    assert.deepEqual(new Set(s.map((x) => x.question.id)), new Set(['a', 'b', 'c']));
    for (let i = 1; i < s.length; i++) assert.notEqual(s[i].question.topicId, s[i - 1].question.topicId);
});

test('interleave never repeats a topic when it can avoid it', () => {
    const items = ['a', 'a', 'a', 'b', 'b', 'c'].map((t, i) => ({ question: q(`q${i}`, t) }));
    const out = R.interleave(items);
    assert.equal(out.length, 6);
    for (let i = 1; i < out.length; i++) assert.notEqual(out[i].question.topicId, out[i - 1].question.topicId);
});

test('mastery counts take variant groups once, at their best instance', () => {
    const p = [q('a', 't'), q('b', 't', { variantGroup: 'g' }), q('c', 't', { variantGroup: 'g' }), q('d', 't')];
    const strong = { ...S.emptyHistory(), seen: 3, lastAt: 1, lastCorrect: true, stability: 25, difficulty: 4 };
    const m = R.masteryCounts(p, { 'p/c': strong, 'p/d': strong });
    assert.equal(m.total, 3);
    assert.equal(m.counts.mastered, 2);
    assert.equal(m.percent, 66);
    assert.equal(m.level, 'mastered');
});

test('calibration counts right answers per confidence level', () => {
    const c = R.calibrationOf([
        ...Array(5).fill({ confidence: 'sure', correct: true }),
        ...Array(3).fill({ confidence: 'sure', correct: false }),
        { confidence: 'guess', correct: true },
    ]);
    assert.equal(R.calibrationPercent(c, 'sure'), 62);
    assert.equal(R.calibrationPercent(c, 'unsure'), null);
    assert.ok(R.isOverconfident(c));
    assert.ok(R.isCalibrationEmpty(R.calibrationOf([])));
});

test('packs may say why each distractor is wrong, and what a question tests', () => {
    const pack = JSON.parse(fixtureText);
    const first = pack.questions[0];
    first.distractorWhy = ['one', 'two', 'three'];
    first.level = 'Apply';
    pack.questions[1].distractorWhy = ['only one'];
    pack.questions[2].level = 'vibes';
    const r = S.parsePack(pack);
    assert.ok(r.pack, JSON.stringify(r.issues));
    const parsed = r.pack.questions.find((x) => x.id === first.id);
    assert.deepEqual(parsed.distractorWhy, ['one', 'two', 'three']);
    assert.equal(parsed.level, 'apply');
    assert.ok(S.testsUnderstanding(parsed));
    assert.equal(S.whyWrong(parsed, 2), 'two');
    assert.equal(S.whyWrong(parsed, 0), null);
    assert.equal(r.pack.questions.find((x) => x.id === pack.questions[1].id).distractorWhy, undefined);
    assert.equal(r.pack.questions.find((x) => x.id === pack.questions[2].id).level, undefined);
    const warnings = r.issues.filter((i) => i.severity === 'warning').map((i) => i.message).join('\n');
    assert.ok(warnings.includes('distractorWhy'));
    assert.ok(warnings.includes('"level"'));
});

for (const [name, fn] of tests) {
    try {
        fn();
        passed++;
    } catch (e) {
        console.error(`FAIL ${name}\n${e.stack}`);
        process.exitCode = 1;
    }
}
console.log(`${passed}/${tests.length} recall tests passed`);
