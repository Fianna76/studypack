#!/usr/bin/env node
// Unit tests for src/engine/focus.ts (the focus timer and the focus dashboard's sums).

process.removeAllListeners('warning');
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const F = await import(pathToFileURL(join(here, '../src/engine/focus.ts')).href);
const S = await import(pathToFileURL(join(here, '../src/engine/study.ts')).href);

let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);
const M = F.MINUTE;
const rand = (seed) => S.seededRandom(seed);

test('a block runs work, review, break, ready', () => {
    const run = F.startBlock(F.DEFAULT_FOCUS, ' Laplace ', 'If phone, note it', 0, rand(1));
    assert.equal(run.task, 'Laplace');
    assert.equal(run.phase, 'work');
    assert.equal(F.remainingMs(run, 0), 25 * M);
    const { run: done, events } = F.tick(run, F.DEFAULT_FOCUS, 25 * M + 10);
    assert.deepEqual(events, ['work-done']);
    assert.equal(done.phase, 'review');
    assert.equal(F.workedMinutes(done, 26 * M), 25);
    const rest = F.startBreak(done, 26 * M);
    assert.equal(rest.phaseEndsAt, 31 * M);
    const ready = F.tick(rest, F.DEFAULT_FOCUS, 31 * M);
    assert.deepEqual(ready.events, ['break-done']);
    assert.equal(ready.run.phase, 'ready');
});

test('pauses stop the clock and are left out of worked time', () => {
    const run = F.startBlock(F.DEFAULT_FOCUS, 't', '', 0, rand(2));
    const paused = F.pause(run, 10 * M);
    assert.equal(F.remainingMs(paused, 15 * M), 15 * M);
    assert.deepEqual(F.tick(paused, F.DEFAULT_FOCUS, 40 * M).events, [], 'nothing fires while paused');
    const resumed = F.resume(paused, 15 * M);
    assert.equal(resumed.phaseEndsAt, 30 * M);
    assert.deepEqual(resumed.probeTimes, run.probeTimes.map((t) => t + 5 * M));
    assert.equal(F.workedMinutes(resumed, 20 * M), 15);
});

test('check-ins come inside the block, and the wrap-up warning once', () => {
    for (let seed = 0; seed < 20; seed++) {
        const times = F.probeTimes(0, 25 * M, 2, rand(seed));
        assert.equal(times.length, 2);
        assert.ok(times.every((t) => t >= 3 * M && t <= 22 * M) && times[0] < times[1]);
    }
    assert.deepEqual(F.probeTimes(0, 5 * M, 2, rand(0)), []);
    const run = F.startBlock(F.DEFAULT_FOCUS, 't', '', 0, rand(3));
    const probed = F.tick(run, F.DEFAULT_FOCUS, run.probeTimes[0]);
    assert.deepEqual(probed.events, ['probe']);
    assert.ok(probed.run.probePending);
    const answered = F.answerProbe(probed.run, 'phone');
    assert.equal(answered.probesPhone, 1);
    assert.ok(!answered.probePending);
    const wrap = F.tick({ ...answered, probeTimes: [] }, F.DEFAULT_FOCUS, 23 * M);
    assert.deepEqual(wrap.events, ['wrap-up']);
    assert.deepEqual(F.tick(wrap.run, F.DEFAULT_FOCUS, 23.5 * M).events, []);
});

test('the sound experiment splits silence and the chosen noise', () => {
    const pinkTrial = { ...F.DEFAULT_FOCUS, sound: 'pink', soundExperiment: true };
    const sounds = new Set(Array.from({ length: 40 }, (_, i) => F.startBlock(pinkTrial, 't', '', 0, rand(i)).sound));
    assert.deepEqual(sounds, new Set(['silence', 'pink']));
    const fromSilence = new Set(Array.from({ length: 40 }, (_, i) => F.startBlock({ ...pinkTrial, sound: 'silence' }, 't', '', 0, rand(i)).sound));
    assert.deepEqual(fromSilence, new Set(['silence', 'brown']));
});

test('bedtime covers late night and early morning', () => {
    assert.ok(!F.isPastBedtime(23 * 60, 22, 59));
    assert.ok(F.isPastBedtime(23 * 60, 23, 0));
    assert.ok(F.isPastBedtime(23 * 60, 2, 30));
    assert.ok(!F.isPastBedtime(23 * 60, 7, 0));
    assert.ok(!F.isPastBedtime(null, 2, 30));
});

test('settings are kept in range', () => {
    const s = F.normalizeFocus({ workMinutes: 500, volume: 3, sound: 'rain' });
    assert.equal(s.workMinutes, 120);
    assert.equal(s.volume, F.MAX_VOLUME);
    assert.equal(s.sound, 'silence');
    assert.equal(F.normalizeFocus(null).breakMinutes, 5);
});

test('the dashboard sums the week and compares sounds', () => {
    const day = 86_400_000;
    const today = 100;
    const block = (d, minutes, sound, onTask, off, finished = 'yes') => ({
        startedAt: d * day + 1000,
        endedAt: d * day + 1000 + minutes * M,
        workedMinutes: minutes,
        finished,
        sound,
        experiment: true,
        probesOnTask: onTask,
        probesOffTask: off,
        probesPhone: 0,
    });
    const blocks = [block(today, 25, 'silence', 2, 0), block(today - 1, 25, 'brown', 1, 1, 'no'), block(today - 20, 25, 'brown', 0, 2)];
    const answers = [
        { answeredAt: today * day + 2000, correct: true },
        { answeredAt: today * day + 5000, correct: false },
    ];
    const s = F.summarize(blocks, answers, today, (t) => Math.floor(t / day));
    assert.deepEqual(s.minutesByDay, [0, 0, 0, 0, 0, 25, 25]);
    assert.equal(s.totalMinutes, 50);
    assert.equal(s.blocks, 2);
    assert.deepEqual(s.finished, F.share(1, 2));
    assert.deepEqual(s.onTask, F.share(3, 4));
    const [silence, brown] = s.experiment;
    assert.equal(silence.sound, 'silence');
    assert.deepEqual(silence.answers, F.share(1, 2));
    assert.equal(brown.blocks, 2);
    assert.equal(brown.onTask.percent, 25);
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
console.log(`${passed}/${tests.length} focus tests passed`);
