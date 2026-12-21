#!/usr/bin/env node
// Unit tests for src/engine/study.ts (study packs: format, sessions, scoring, "Don't know", formulas).
// Plain node, no dependencies: node tests/study.test.mjs (Node loads the .ts file directly).

process.removeAllListeners('warning');
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const S = await import(pathToFileURL(join(here, '../src/engine/study.ts')).href);
const fixtureText = readFileSync(
    join(here, 'fixtures/TEST101-sample.studypack.json'),
    'utf8',
);

let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);

const fixture = () => JSON.parse(fixtureText);
const errorsOf = (r) => r.issues.filter((i) => i.severity === 'error').map((i) => i.message);
const warningsOf = (r) => r.issues.filter((i) => i.severity === 'warning').map((i) => i.message);
const refused = (r, ...fragments) => {
    assert.equal(r.pack, null, `should be refused: ${JSON.stringify(r.issues)}`);
    const all = errorsOf(r).join('\n');
    for (const f of fragments) assert.ok(all.includes(f), `expected "${f}" in:\n${all}`);
};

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
const pool = (topics, per) =>
    Array.from({ length: topics }, (_, t) =>
        Array.from({ length: per }, (_, i) => q(`t${t}-q${i}`, `t${t}`)),
    ).flat();

// ---------------------------------------------------------------------------------------------
// Format

test('the fixture parses', () => {
    const r = S.parsePack(fixtureText);
    assert.ok(r.pack, JSON.stringify(r.issues));
    assert.equal(r.pack.info.moduleCode, 'TEST101');
    assert.equal(r.pack.topics.length, 3);
    assert.equal(r.pack.questions.length, 7);
    assert.deepEqual(errorsOf(r), []);
    assert.equal(r.pack.questions[2].variantGroup, 'calc-rc');
});

test('unknown fields are ignored and a byte-order mark is fine', () => {
    const p = fixture();
    p.generator = 'x';
    p.questions[0].hint = 'y';
    assert.ok(S.parsePack('﻿' + JSON.stringify(p)).pack);
});

test('wrong format or newer schema is refused', () => {
    refused(
        S.parsePack({ ...fixture(), format: 'quizlet' }),
        '"format" must be "studypack-mcq"',
        'found "quizlet"',
    );
    refused(S.parsePack({ ...fixture(), schemaVersion: 2 }), 'Update the app');
    refused(S.parsePack('{ nope'), 'not valid JSON');
});

test('missing pack fields are errors', () => {
    const p = fixture();
    delete p.pack.moduleCode;
    refused(S.parsePack(p), 'pack.moduleCode is missing');
    refused(
        S.parsePack({ ...fixture(), pack: { ...fixture().pack, id: 'Bad ID!' } }),
        'pack.id "Bad ID!"',
    );
    refused(
        S.parsePack({ ...fixture(), pack: { ...fixture().pack, version: 'one' } }),
        'not a version number',
    );
});

test('question errors name the question', () => {
    const p = fixture();
    p.questions[0].topic = 'nope';
    p.questions[1].distractors = ['a', 'b'];
    p.questions[4].explanation = '';
    const r = S.parsePack(p);
    refused(
        r,
        'Question filters-001',
        'topic "nope" is not in "topics"',
        'exactly 3 distractors (found 2)',
        'Question leakage-001: the explanation is empty',
    );
    assert.equal(errorsOf(r).length, 3);
});

test('duplicate ids, duplicate or matching distractors are errors', () => {
    const p = fixture();
    p.questions[1].id = 'filters-001';
    refused(S.parsePack(p), 'used by more than one question');
    const d = fixture();
    d.questions[0].distractors = ['a', 'A', 'c'];
    refused(S.parsePack(d), 'two distractors are the same');
    const m = fixture();
    m.questions[0].distractors = [m.questions[0].correct, 'b', 'c'];
    refused(S.parsePack(m), 'same as the correct answer');
});

test('soft problems are warnings: long text, lone variant group, broken formula', () => {
    const p = fixture();
    p.questions[0].prompt = 'x'.repeat(500);
    p.questions[4].variantGroup = 'lonely';
    p.questions[5].explanation = 'Because $\\frac{1}{2$ ok';
    const r = S.parsePack(p);
    assert.ok(r.pack);
    const w = warningsOf(r).join('\n');
    assert.ok(w.includes('the prompt is 500 characters'));
    assert.ok(w.includes('Variant group "lonely"'));
    assert.ok(w.includes('Question leakage-002: in the explanation, the formula'));
});

test('a guessable longest-answer pattern is flagged, measured as shown', () => {
    const base = fixture();
    const make = (correct, distractors = ['x1', 'x2', 'x3']) => ({
        ...base,
        topics: [{ id: 'a', name: 'A' }],
        questions: Array.from({ length: 10 }, (_, i) => ({
            id: `q${i}`,
            topic: 'a',
            type: 'single',
            prompt: 'p?',
            correct,
            distractors,
            explanation: 'e',
        })),
    });
    assert.ok(
        warningsOf(S.parsePack(make('a much longer correct answer'))).some((w) =>
            w.includes('longest option'),
        ),
    );
    // A short formula with a long LaTeX source is not "longest".
    assert.ok(
        !warningsOf(
            S.parsePack(
                make('$\\frac{\\Delta V}{\\Delta t}$', ['slope of V', 'area under V', 'peak of V']),
            ),
        ).some((w) => w.includes('longest option')),
    );
});

test('versions compare as semver', () => {
    assert.ok(S.compareVersions('1.0.1', '1.0.0') > 0);
    assert.ok(S.compareVersions('1.10.0', '1.9.9') > 0);
    assert.equal(S.compareVersions('1.2', '1.2.0'), 0);
    assert.ok(S.compareVersions('1.0.0-beta', '1.0.0') < 0);
    assert.ok(S.compareVersions('1.0.0-beta.2', '1.0.0-beta.10') < 0);
});

// ---------------------------------------------------------------------------------------------
// Sessions

test('stratified picks cover every topic when long enough (1,000 seeds)', () => {
    const p = pool(10, 8);
    for (let seed = 0; seed < 1000; seed++) {
        for (const length of ['warmup', 'bench', 'mock']) {
            const s = S.buildSession(p, length, {}, S.seededRandom(seed));
            assert.equal(s.length, S.LENGTH_COUNT[length]);
            assert.equal(new Set(s.map((a) => a.question.topicId)).size, 10);
            assert.equal(new Set(s.map((a) => S.studyKey(a.question))).size, s.length);
        }
    }
});

test('mixed asks as many as the slider says, across topics', () => {
    const p = pool(10, 8);
    for (const count of [1, 10, 37, 80]) {
        const s = S.buildSession(p, 'mixed', {}, S.seededRandom(count), count);
        assert.equal(s.length, count);
        assert.equal(S.sessionSize(p, 'mixed', {}, count), count);
        assert.equal(new Set(s.map((a) => S.studyKey(a.question))).size, s.length);
        if (count >= 10) assert.equal(new Set(s.map((a) => a.question.topicId)).size, 10);
    }
    assert.equal(S.buildSession(p, 'mixed', {}, S.seededRandom(1), 500).length, 80);
    assert.equal(S.buildSession(p, 'mixed', {}, S.seededRandom(1)).length, 80);
});

test('variant groups fill one slot, and the instance varies', () => {
    const p = [
        q('v1', 't', { variantGroup: 'g' }),
        q('v2', 't', { variantGroup: 'g' }),
        q('v3', 't', { variantGroup: 'g' }),
        q('x', 't'),
    ];
    assert.equal(S.slotsOf(p).length, 2);
    const seen = new Set();
    for (let seed = 0; seed < 200; seed++) {
        const s = S.buildSession(p, 'everything', {}, S.seededRandom(seed));
        assert.equal(s.length, 2);
        seen.add(s.find((a) => a.question.variantGroup).question.id);
    }
    assert.equal(seen.size, 3);
});

test('answers are shuffled and the right one is tracked', () => {
    const one = q('x', 't');
    const positions = new Set();
    for (let seed = 0; seed < 300; seed++) {
        const a = S.shuffleAnswers(one, S.seededRandom(seed));
        assert.equal(S.optionsOf(a)[S.correctIndexOf(a)], one.correct);
        positions.add(S.correctIndexOf(a));
    }
    assert.deepEqual([...positions].sort(), [0, 1, 2, 3]);
});

test('the same seed gives the same session', () => {
    const p = pool(5, 6);
    assert.deepEqual(
        S.buildSession(p, 'bench', {}, S.seededRandom(42)),
        S.buildSession(p, 'bench', {}, S.seededRandom(42)),
    );
    assert.notDeepEqual(
        S.buildSession(p, 'bench', {}, S.seededRandom(1)),
        S.buildSession(p, 'bench', {}, S.seededRandom(2)),
    );
});

test('weak spots: missed questions only, worst first, top 25', () => {
    const p = pool(1, 40);
    const history = Object.fromEntries(
        p.map((x, i) => [S.studyKey(x), { ...S.emptyHistory(), seen: 40, wrong: i + 1 }]),
    );
    const s = S.buildSession(p, 'weak', history, S.seededRandom(5));
    assert.deepEqual(new Set(s.map((a) => a.question.id)), new Set(p.slice(15).map((x) => x.id)));
    assert.ok(!S.hasWeakSpots(p, {}));
});

// ---------------------------------------------------------------------------------------------
// "Don't know"

test("Don't know marks for revision without counting as wrong", () => {
    const h = S.recordDontKnow(undefined, 5);
    const { stability, difficulty, ...counts } = h;
    assert.deepEqual(counts, { seen: 1, wrong: 0, lastAt: 5, lastCorrect: false, dontKnow: 1 });
    assert.ok(stability > 0 && difficulty > 0, 'a skip counts as a failed review');
    assert.ok(S.isMarkedForRevision(h));
    assert.ok(S.isMarkedForRevision(S.recordAnswer(h, false, true, 6)));
    assert.ok(!S.isMarkedForRevision(S.recordAnswer(h, true, false, 6)));
});

test('the weak-spot rule: tutor mode makes up for a miss, exam mode does not', () => {
    const missed = S.recordAnswer(undefined, false, true, 1);
    assert.equal(missed.wrong, 1);
    assert.equal(S.recordAnswer(missed, true, true, 2).wrong, 0);
    assert.equal(S.recordAnswer(missed, true, false, 2).wrong, 1);
});

test('revise sessions ask the marked questions, and the skipped variant', () => {
    const p = [
        q('v1', 't', { variantGroup: 'g' }),
        q('v2', 't', { variantGroup: 'g' }),
        q('a', 't'),
        q('b', 't'),
    ];
    const history = {
        [S.studyKey(p[1])]: S.recordDontKnow(undefined, 1),
        [S.studyKey(p[3])]: S.recordAnswer(undefined, false, true, 1),
    };
    assert.ok(S.hasMarkedForRevision(p, history));
    for (let seed = 0; seed < 50; seed++) {
        assert.deepEqual(
            S.buildSession(p, 'revise', history, S.seededRandom(seed)).map((a) => a.question.id),
            ['v2'],
        );
    }
    assert.equal(S.sessionSize(p, 'revise', history), 1);
    assert.equal(S.sessionSize(p, 'weak', history), 1);
});

test('not-answered-yet sessions leave out answered and skipped questions', () => {
    const p = [q('v1', 't', { variantGroup: 'g' }), q('v2', 't', { variantGroup: 'g' }), q('a', 't'), q('b', 'u'), q('c', 'u')];
    const history = {
        [S.studyKey(p[1])]: S.recordDontKnow(undefined, 1),
        [S.studyKey(p[3])]: S.recordAnswer(undefined, true, true, 1),
    };
    assert.ok(S.hasNotYetAnswered(p, history));
    assert.equal(S.sessionSize(p, 'unanswered', history), 2);
    const ids = S.buildSession(p, 'unanswered', history, S.seededRandom(3)).map((a) => a.question.id).sort();
    assert.deepEqual(ids, ['a', 'c']);
    assert.ok(!S.hasNotYetAnswered([p[1], p[3]], history));
});

test("scores count Don't know apart from wrong, topics worst first", () => {
    const asked = [q('1', 'a'), q('2', 'a'), q('3', 'b'), q('4', 'b'), q('5', 'c')].map((x) => ({
        question: x,
        order: [1, 0, 2, 3],
    })); // right at index 1
    const score = S.scoreSession(asked, [1, 0, S.DONT_KNOW, 1, null], { a: 'Alpha', b: 'Beta' });
    assert.equal(score.total, 5);
    assert.equal(score.answered, 4);
    assert.equal(score.correct, 2);
    assert.equal(score.dontKnow, 1);
    assert.equal(score.wrong, 1);
    assert.equal(score.percent, 50);
    assert.equal(score.verdict, 'revise');
    assert.deepEqual(
        score.perTopic.map((t) => [t.topicName, t.correct, t.answered]),
        [
            ['Alpha', 1, 2],
            ['Beta', 1, 2],
        ],
    );
});

test('retry asks exactly the given questions', () => {
    const list = [q('a', 't'), q('b', 't'), q('a', 't')];
    assert.deepEqual(
        new Set(S.buildRetry(list, S.seededRandom(3)).map((a) => a.question.id)),
        new Set(['a', 'b']),
    );
});

// ---------------------------------------------------------------------------------------------
// Formulas

test('inline and display formulas, escaped dollars and prices', () => {
    assert.deepEqual(S.parseMath('The corner is $f_c = \\frac{1}{2\\pi RC}$.'), [
        { kind: 'text', text: 'The corner is ' },
        { kind: 'math', latex: 'f_c = \\frac{1}{2\\pi RC}', display: false },
        { kind: 'text', text: '.' },
    ]);
    assert.deepEqual(S.parseMath('Gain:$$ G = 1 + R_f/R_g $$so'), [
        { kind: 'text', text: 'Gain:' },
        { kind: 'math', latex: 'G = 1 + R_f/R_g', display: true },
        { kind: 'text', text: 'so' },
    ]);
    assert.ok(!S.hasMath('It costs $5 or $10.'));
    assert.ok(!S.hasMath('A lone $ sign'));
    assert.deepEqual(S.parseMath('Price: \\$3'), [{ kind: 'text', text: 'Price: $3' }]);
    assert.ok(S.hasMath('a \\(\\tau = RC\\) b'));
});

test('formulas read as plain text', () => {
    assert.equal(S.mathToPlain('$f_c = \\frac{1}{2\\pi RC}$'), 'f_c = (1)/(2π RC)');
    assert.equal(S.mathToPlain('$\\frac{V_{in} R_2}{R_1 + R_2}$'), '(V_in R₂)/(R₁ + R₂)');
    assert.equal(S.mathToPlain('P = $V^2/R$'), 'P = V²/R');
    assert.equal(S.mathToPlain('$e^{-t/\\tau}$'), 'e^(-t/τ)');
    assert.equal(S.mathToPlain('$10\\,\\mathrm{k}\\Omega$'), '10 kΩ');
});

test('formula problems are found', () => {
    assert.ok(S.mathProblems('$\\frac{1}{2$')[0].includes('unbalanced'));
    assert.ok(S.mathProblems('See $$x^2 here')[0].includes('not closed'));
    assert.deepEqual(S.mathProblems('Fine $\\{a\\}$ and $x_{1}$'), []);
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
console.log(`${passed}/${tests.length} study tests passed`);
