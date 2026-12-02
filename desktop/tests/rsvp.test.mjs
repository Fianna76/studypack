#!/usr/bin/env node
// Speed reading engine (src/engine/rsvp.ts), ported from core/rsvp's tests.
import assert from 'node:assert/strict';
import { test, run } from './harness.mjs';
const R = await import(new URL('../src/engine/rsvp.ts', import.meta.url).href);

const words = (...p) => R.tokenize(p).words;
const orp = (w) => w.slice(...R.orpRange(w));

test('splits on whitespace and keeps punctuation attached', () => {
    assert.deepEqual(words('Hello, world! How are you?').map((w) => w.text), ['Hello,', 'world!', 'How', 'are', 'you?']);
});
test('pauses for clauses, sentences and paragraph ends', () => {
    assert.deepEqual(words('One, two. Three', 'Four').map((w) => w.pause), ['clause', 'sentence', 'paragraph', 'paragraph']);
});
test('abbreviations and initials do not end sentences', () => {
    const t = R.tokenize(['Mr. Smith met J. Doe of the Army. Then left.']);
    assert.equal(t.sentenceStarts.length, 2);
    assert.equal(t.words.find((w) => w.text === 'Mr.').pause, 'none');
    assert.equal(t.words.find((w) => w.text === 'J.').pause, 'none');
    assert.equal(t.words.find((w) => w.text === 'Army.').pause, 'sentence');
});
test('terminal punctuation followed by lower case continues the sentence', () => {
    const t = words('“Wait!” she said');
    assert.equal(t[0].pause, 'clause');
    assert.equal(t[2].pause, 'paragraph');
});
test('closing quotes after a full stop still end the sentence', () => {
    assert.equal(words('He said “Go.” Then went').find((w) => w.text === '“Go.”').pause, 'sentence');
});
test('dash-joined words split after the dash', () => {
    assert.deepEqual(words('word—another').map((w) => w.text), ['word—', 'another']);
    assert.deepEqual(words('this--that').map((w) => w.text), ['this—', 'that']);
    assert.deepEqual(words('—quote').map((w) => w.text), ['—quote']);
    assert.equal(words('one—two')[0].pause, 'clause');
});
test('letter counts and digits', () => {
    const t = words('A 12V comprehension');
    assert.equal(t[1].hasDigits, true);
    assert.equal(t[0].hasDigits, false);
    assert.equal(t[2].letterCount, 13);
});
test('sentence and paragraph navigation', () => {
    const t = R.tokenize(['One two. Three four.', 'Five six seven.']);
    assert.equal(t.words.length, 7);
    assert.equal(R.sentenceStartOf(t, 3), 2);
    assert.equal(R.nextSentenceStart(t, 3), 4);
    assert.equal(R.nextSentenceStart(t, 6), null);
    assert.deepEqual(R.paragraphRanges(t), [[0, 4], [4, 7]]);
});
test('the fixation point moves right as words get longer', () => {
    assert.equal(orp('a'), 'a');
    assert.equal(orp('word'), 'o');
    assert.equal(orp('reading'), 'a');
    assert.equal(orp('comprehension'), 'p');
    assert.equal(orp('internationalization'), 'r');
});
test('punctuation does not shift the fixation point', () => {
    assert.equal(R.orpRange('Hello,')[0], 1);
    assert.equal(R.orpRange('“Hello,')[0], 2);
    assert.equal(orp('(Hello!)'), 'e');
    assert.equal(orp("don't"), 'o');
    assert.equal(orp('well-known'), 'l');
    assert.equal(orp('—'), '—');
    assert.equal(R.orpRange('...')[0], 1);
});
test('surrogate pairs and combining marks stay whole', () => {
    assert.equal(orp('𝑥𝑦𝑧'), '𝑦');
    assert.equal(orp('cafés'), 'a');
    assert.equal(orp('été'), 't');
});
test('pacing: pauses, long words, numbers, ramp-up', () => {
    const [plain, sentence] = words('word end. Next');
    assert.equal(R.durationMs(plain, 600), 100);
    assert.equal(R.durationMs(sentence, 600), 210);
    assert.equal(R.durationMs(plain, 600, 0), 200);
    assert.equal(R.durationMs(words('internationalization')[0], 600), Math.round(100 * (2.6 + 0.6)));
    assert.equal(R.durationMs(words('42')[0], 600), Math.round(100 * 2.9));
    assert.equal(R.snapWpm(437), 425);
    assert.equal(R.clampWpm(5000), 1000);
});

await run('rsvp');
