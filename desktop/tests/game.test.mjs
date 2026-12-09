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
    g.reveal(4000);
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
    g.reveal(7000);
    const s2 = g.publicState(7000);
    assert.equal(s2.reveal.groupChoice, 2);
    assert.equal(s2.reveal.groupRight, true);
    assert.equal(s2.reveal.answeredCount, 3);
    assert.equal(s2.reveal.streaks.a, 2);
    assert.equal(s2.reveal.points.a, G.pointsFor(500, 10000, 2));
    assert.equal(s2.reveal.points.d, 0, 'no answer, no points');
    assert.equal(s2.reveal.streaks.c, 0);
});

test('a player can leave; the host moves on', () => {
    const g = new G.GameEngine('T', questions);
    g.join('a', 'Ann');
    g.join('b', 'Bob');
    assert.equal(g.control('a', 'leave', null, 0), true);
    assert.equal(g.playerCount, 1);
    assert.equal(g.publicState(0).hostId, 'b');
    assert.equal(g.control('a', 'leave', null, 0), false);
});

test('another quiz opens in the same lobby, with everyone still in', () => {
    const g = new G.GameEngine('First', questions, 20000);
    g.join('a', 'Ann');
    g.join('b', 'Bob');
    g.start(0);
    g.answer('a', 0, questions[0].correct, 1000);
    g.finish(2000);
    assert.equal(g.phase, 'end');
    g.load('Second', questions.slice(0, 1));
    const st = g.publicState(3000);
    assert.equal(st.title, 'Second');
    assert.equal(st.phase, 'lobby');
    assert.equal(st.total, 1);
    assert.equal(st.durationMs, 20000);
    assert.equal(st.hostId, 'a');
    assert.deepEqual(st.players.map((p) => p.name), ['Ann', 'Bob']);
    assert.ok(st.leaderboard.every((p) => p.score === 0));
    assert.equal(g.control('a', 'start', null, 4000), true);
    assert.equal(g.phase, 'question');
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
    g.reveal(1500);
    g.next(2000);
    const s = g.publicState(2000);
    assert.equal(s.phase, 'end');
    assert.deepEqual(s.leaderboard.map((p) => [p.name, p.rank]), [['Ann', 1], ['Bob', 1], ['Cat', 3]]);
    assert.equal(s.summary.groupRightCount, 1);
    assert.deepEqual(s.summary.questions[0], {
        prompt: questions[0].prompt,
        topic: questions[0].topic,
        options: questions[0].options,
        correctIndex: 1,
        correct: '×4',
        counts: [1, 2, 0, 0],
        groupChoice: 1,
        groupRight: true,
        rightCount: 2,
        answeredCount: 3,
        explanation: questions[0].explanation,
        sayIt: questions[0].sayIt,
        answers: { a: 1, b: 1, c: 0 },
    }, 'the end has every question to review, with each player\'s answer');
});

test('finishing early scores the open question', () => {
    const g = new G.GameEngine('T', questions, 10000);
    g.join('a', 'A');
    g.start(0);
    g.answer('a', 0, 1, 0);
    g.finish(50);
    const s = g.publicState(100);
    assert.equal(s.phase, 'end');
    assert.equal(s.leaderboard[0].score, 1000);
    assert.equal(s.summary.questions.length, 1);
});

test('the first player to join is the host; only the host controls the game', () => {
    const g = new G.GameEngine('T', questions, 10000);
    assert.equal(g.hostId, null);
    g.join('a', 'Ann');
    g.join('b', 'Bob');
    assert.equal(g.hostId, 'a');
    assert.equal(g.publicState(0).hostId, 'a');
    assert.equal(g.control('b', 'start', null, 0), false, 'only the host can start');
    assert.equal(g.phase, 'lobby');
    assert.equal(g.control('a', 'duration', 20000, 0), true);
    assert.equal(g.durationMs, 20000);
    assert.equal(g.control('a', 'duration', 12345, 0), false, 'only the offered times');
    assert.equal(g.control('a', 'start', null, 1000), true);
    assert.equal(g.phase, 'question');
    assert.equal(g.control('a', 'duration', 60000, 1000), false, 'time is fixed once started');
    assert.equal(g.control('a', 'reveal', null, 2000), true, 'the host can end a question early');
    assert.equal(g.phase, 'reveal');
    assert.equal(g.control('a', 'transfer', 'b', 2500), true);
    assert.equal(g.hostId, 'b');
    assert.equal(g.control('a', 'next', null, 2600), false, 'the old host has no controls');
    assert.equal(g.control('a', 'transfer', 'a', 2600), false);
    assert.equal(g.control('b', 'transfer', 'nobody', 2600), false, 'only to a player');
    assert.equal(g.control('b', 'next', null, 3000), true);
    assert.equal(g.phase, 'leaderboard');
    assert.equal(g.control('b', 'bogus', null, 3000), false);
    assert.equal(g.control('b', 'end', null, 3500), true);
    assert.equal(g.phase, 'end');
});

test('a removed host is replaced by the next player who joined', () => {
    const g = new G.GameEngine('T', questions);
    g.join('a', 'A');
    g.join('b', 'B');
    g.join('c', 'C');
    g.remove('b');
    assert.equal(g.hostId, 'a', 'removing another player keeps the host');
    g.remove('a');
    assert.equal(g.hostId, 'c');
    g.remove('c');
    assert.equal(g.hostId, null);
    g.join('d', 'D');
    assert.equal(g.hostId, 'd', 'the next to join hosts an empty game');
});

test('questions last 30 s by default; the reveal and leaderboard move on after 30 s', () => {
    const g = new G.GameEngine('T', questions);
    assert.equal(g.durationMs, 30000);
    g.join('a', 'A');
    g.start(0);
    assert.equal(g.shouldReveal(29999), false);
    assert.equal(g.shouldReveal(30000), true);
    g.reveal(30000);
    assert.equal(g.publicState(40000).nextInMs, 20000);
    assert.equal(g.shouldAdvance(59999), false);
    assert.equal(g.shouldAdvance(60000), true);
    g.next(60000);
    assert.equal(g.phase, 'leaderboard');
    assert.equal(g.publicState(60000).nextInMs, 30000);
    assert.equal(g.shouldAdvance(90000), true);
    g.next(90000);
    assert.equal(g.phase, 'question');
    assert.equal(g.publicState(90000).nextInMs, 0, 'no auto-advance while a question is open');
    assert.equal(g.shouldAdvance(200000), false);
});

test('the host can hold the reveal for discussion, then let it run on', () => {
    const g = new G.GameEngine('T', questions, 10000);
    g.join('a', 'A');
    g.join('b', 'B');
    g.start(0);
    assert.equal(g.control('a', 'hold', null, 100), false, 'no hold while the question is open');
    g.reveal(1000);
    assert.equal(g.control('b', 'hold', null, 2000), false, 'only the host holds');
    assert.equal(g.control('a', 'hold', null, 11000), true);
    assert.equal(g.publicState(11000).held, true);
    assert.equal(g.nextInMs(500000), 0);
    assert.equal(g.shouldAdvance(500000), false, 'a held reveal stays');
    assert.equal(g.control('a', 'resume', null, 600000), true);
    assert.equal(g.nextInMs(600000), G.AUTO_ADVANCE_MS - 10000, 'it runs on with the time it had left');
    g.control('a', 'hold', null, 600001);
    g.control('a', 'next', null, 600002);
    assert.equal(g.phase, 'leaderboard');
    assert.equal(g.held, false, 'moving on ends the hold');
});

test('scripted game for the Android port (writes game/fixtures/scenario.json)', () => {
    const steps = [
        ['join', 'p1', 'Aoife'],
        ['join', 'p2', 'Ben'],
        ['join', 'p3', 'aoife'],
        ['control', 'p2', 'start', null, 500],
        ['control', 'p1', 'duration', 20000, 600],
        ['start', 1000],
        ['answer', 'p1', 0, 1, 3000],
        ['answer', 'p2', 0, 0, 4000],
        ['answer', 'p1', 0, 2, 4500],
        ['state', 6000],
        ['answer', 'p3', 0, 1, 9000],
        ['reveal', 9500],
        ['control', 'p2', 'hold', null, 12000],
        ['control', 'p1', 'hold', null, 15000],
        ['state', 20000],
        ['control', 'p1', 'resume', null, 20500],
        ['control', 'p1', 'transfer', 'p2', 21000],
        ['control', 'p2', 'next', null, 22000],
        ['control', 'p2', 'hold', null, 22100],
        ['join', 'p4', '  Late   Comer '],
        ['next', 22500],
        ['answer', 'p1', 1, 2, 23000],
        ['answer', 'p2', 1, 2, 24000],
        ['answer', 'p4', 1, 2, 25000],
        ['state', 31000],
        ['reveal', 31000],
        ['next', 32000],
        ['remove', 'p2'],
        ['next', 33000],
        ['answer', 'p1', 2, 0, 34000],
        ['answer', 'p4', 2, 3, 35000],
        ['control', 'p1', 'end', null, 35500],
        ['state', 36000],
    ];
    const g = new G.GameEngine('Circuit basics', questions, 10000);
    let now = 0;
    const out = [];
    for (const step of steps) {
        const [op, ...args] = step;
        let result = null;
        if (op === 'join') result = g.join(args[0], args[1]);
        else if (op === 'start') g.start((now = args[0]));
        else if (op === 'control') result = g.control(args[0], args[1], args[2], (now = args[3]));
        else if (op === 'answer') result = g.answer(args[0], args[1], args[2], (now = args[3]));
        else if (op === 'reveal') g.reveal((now = args[0]));
        else if (op === 'next') g.next((now = args[0]));
        else if (op === 'remove') g.remove(args[0]);
        else if (op === 'finish') g.finish((now = args[0]));
        else if (op === 'state') now = args[0];
        out.push({ step, result, now, state: g.publicState(now) });
    }
    assert.equal(out.at(-1).state.phase, 'end');
    for (let i = 1; i < out.length; i++) assert.ok(out[i].now >= out[i - 1].now, `time only moves forward (step ${i})`);
    assert.equal(out.find((o) => o.step[0] === 'remove').state.hostId, 'p1', 'the removed host was replaced');
    const fixture = { title: 'Circuit basics', durationMs: 10000, questions, steps: out };
    writeFileSync(new URL('../../game/fixtures/scenario.json', import.meta.url), JSON.stringify(fixture, null, 2) + '\n');
});

await run('game');
