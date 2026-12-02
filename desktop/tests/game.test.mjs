#!/usr/bin/env node
// Group game engine (src/game/engine.ts). Also writes ../game/fixtures/scenario.json: a scripted game with the expected
// public state after every step, which the Android port (GameEngineTest.kt) replays to check it behaves the same.
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { test, run } from './harness.mjs';
const G = await import(new URL('../src/game/engine.ts', import.meta.url).href);

const questions = [
    { prompt: 'Doubling $V$ across $R$ changes $P$ by?', options: ['×2', '×4', '×½', 'No change'], correct: 1, explanation: '$P = V^2/R$.', sayIt: 'Power goes with V squared.', topic: "Ohm's law" },
    { prompt: 'Two 10 kΩ in parallel?', options: ['20 kΩ', '10 kΩ', '5 kΩ', '2.5 kΩ'], correct: 2, explanation: 'Equal resistors in parallel halve.', sayIt: null, topic: 'Series & parallel' },
    { prompt: 'τ for 1 kΩ and 1 µF?', options: ['1 ms', '1 s', '1 µs', '10 ms'], correct: 0, explanation: 'τ = RC.', sayIt: null, topic: 'RC circuits' },
];

test('names are cleaned and made unique', () => {
    const g = new G.GameEngine('T', questions);
    assert.equal(g.join('a', '  Sam\n  O\u0007Brien  '), 'Sam OBrien');
    assert.equal(g.join('b', 'sam obrien'), 'sam obrien 2');
    assert.equal(g.join('c', ''), 'Player 3');
    assert.equal(g.join('a', 'Sam'), 'Sam', 'rejoining renames');
    assert.equal(g.playerCount, 3);
    assert.equal(G.cleanName('x'.repeat(40)).length, G.MAX_NAME);
});

test('points: 1000 instant, 500 at the buzzer, streak bonus capped at +500', () => {
    assert.equal(G.pointsFor(0, 20000, 1), 1000);
    assert.equal(G.pointsFor(20000, 20000, 1), 500);
    assert.equal(G.pointsFor(10000, 20000, 1), 750);
    assert.equal(G.pointsFor(0, 20000, 3), 1200);
    assert.equal(G.pointsFor(0, 20000, 20), 1500);
});

test('only the first answer counts, only while the question is open, and the answer is hidden until the reveal', () => {
    const g = new G.GameEngine('T', questions, 10000);
    g.join('a', 'A');
    g.join('b', 'B');
    assert.equal(g.answer('a', 0, 1, 0), false, 'not started');
    g.start(1000);
    const open = g.publicState(1000);
    assert.equal(open.reveal, null);
    assert.ok(!JSON.stringify(open).includes('"correct"'), 'no correct answer in the open question');
    assert.equal(g.answer('a', 0, 1, 2000), true);
    assert.equal(g.answer('a', 0, 2, 2500), false, 'second answer ignored');
    assert.equal(g.answer('b', 1, 1, 2500), false, 'wrong question');
    assert.equal(g.answer('b', 0, 7, 2500), false, 'no such option');
    assert.equal(g.answer('zz', 0, 1, 2500), false, 'unknown player');
    assert.equal(g.answer('b', 0, 1, 11001), false, 'too late');
    assert.equal(g.publicState(2000).players.find((p) => p.id === 'a').answered, true);
    assert.equal(g.shouldReveal(5000), false);
    assert.equal(g.shouldReveal(11000), true, 'time is up');
});

test('everyone answered ends the question; counts, group choice and ties', () => {
    const g = new G.GameEngine('T', questions, 10000);
    for (const id of ['a', 'b', 'c', 'd']) g.join(id, id);
    g.start(0);
    g.answer('a', 0, 1, 1000);
    g.answer('b', 0, 1, 2000);
    g.answer('c', 0, 3, 3000);
    assert.equal(g.shouldReveal(3000), false);
    g.answer('d', 0, 3, 4000);
    assert.equal(g.shouldReveal(4000), true);
    g.reveal();
    const s = g.publicState(4000);
    assert.deepEqual(s.reveal.counts, [0, 2, 0, 2]);
    assert.equal(s.reveal.groupChoice, null, 'a tie has no group choice');
    assert.equal(s.reveal.groupRight, false);
    assert.equal(s.reveal.rightCount, 2);
    g.next(5000);
    g.next(5000);
    g.answer('a', 1, 2, 5500);
    g.answer('b', 1, 2, 6000);
    g.answer('c', 1, 0, 6000);
    g.reveal();
    const s2 = g.publicState(7000);
    assert.equal(s2.reveal.groupChoice, 2);
    assert.equal(s2.reveal.groupRight, true);
    assert.equal(s2.reveal.answeredCount, 3);
    assert.equal(s2.reveal.streaks.a, 2);
    assert.equal(s2.reveal.points.a, G.pointsFor(500, 10000, 2));
    assert.equal(s2.reveal.points.d, 0, 'no answer, no points');
    assert.equal(s2.reveal.streaks.c, 0);
});

test('leaderboard ranks ties together; the end has a summary', () => {
    const g = new G.GameEngine('T', questions.slice(0, 1), 10000);
    g.join('a', 'Ann');
    g.join('b', 'Bob');
    g.join('c', 'Cat');
    g.start(0);
    g.answer('a', 0, 1, 1000);
    g.answer('b', 0, 1, 1000);
    g.answer('c', 0, 0, 1000);
    g.reveal();
    g.next(2000);
    const s = g.publicState(2000);
    assert.equal(s.phase, 'end');
    assert.deepEqual(s.leaderboard.map((p) => [p.name, p.rank]), [['Ann', 1], ['Bob', 1], ['Cat', 3]]);
    assert.equal(s.summary.groupRightCount, 1);
    assert.deepEqual(s.summary.questions[0], { prompt: questions[0].prompt, correct: '×4', rightCount: 2, answeredCount: 3, groupRight: true });
});

test('finishing early scores the open question', () => {
    const g = new G.GameEngine('T', questions, 10000);
    g.join('a', 'A');
    g.start(0);
    g.answer('a', 0, 1, 0);
    g.finish();
    const s = g.publicState(100);
    assert.equal(s.phase, 'end');
    assert.equal(s.leaderboard[0].score, 1000);
    assert.equal(s.summary.questions.length, 1);
});

test('scripted game for the Android port (writes game/fixtures/scenario.json)', () => {
    const steps = [
        ['join', 'p1', 'Aoife'],
        ['join', 'p2', 'Ben'],
        ['join', 'p3', 'aoife'],
        ['start', 1000],
        ['answer', 'p1', 0, 1, 3000],
        ['answer', 'p2', 0, 0, 4000],
        ['answer', 'p1', 0, 2, 4500],
        ['state', 6000],
        ['answer', 'p3', 0, 1, 9000],
        ['reveal'],
        ['next', 12000],
        ['join', 'p4', '  Late   Comer '],
        ['next', 13000],
        ['answer', 'p1', 1, 2, 14000],
        ['answer', 'p2', 1, 2, 15000],
        ['answer', 'p4', 1, 2, 16000],
        ['state', 23000],
        ['reveal'],
        ['next', 24000],
        ['remove', 'p3'],
        ['next', 25000],
        ['answer', 'p2', 2, 0, 26000],
        ['answer', 'p4', 2, 3, 27000],
        ['finish'],
        ['state', 28000],
    ];
    const g = new G.GameEngine('Circuit basics', questions, 10000);
    let now = 0;
    const out = [];
    for (const step of steps) {
        const [op, ...args] = step;
        let result = null;
        if (op === 'join') result = g.join(args[0], args[1]);
        else if (op === 'start') g.start((now = args[0]));
        else if (op === 'answer') result = g.answer(args[0], args[1], args[2], (now = args[3]));
        else if (op === 'reveal') g.reveal();
        else if (op === 'next') g.next((now = args[0]));
        else if (op === 'remove') g.remove(args[0]);
        else if (op === 'finish') g.finish();
        else if (op === 'state') now = args[0];
        out.push({ step, result, now, state: g.publicState(now) });
    }
    assert.equal(out.at(-1).state.phase, 'end');
    const fixture = { title: 'Circuit basics', durationMs: 10000, questions, steps: out };
    writeFileSync(new URL('../../game/fixtures/scenario.json', import.meta.url), JSON.stringify(fixture, null, 2) + '\n');
});

await run('game');
