#!/usr/bin/env node
// Unit tests for src/engine/diagram.ts and the diagram fields of a pack (parsePack in study.ts).
// Plain node, no dependencies: node tests/diagram.test.mjs (Node loads the .ts files directly).

process.removeAllListeners('warning');
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const S = await import(pathToFileURL(join(here, '../src/engine/study.ts')).href);
const D = await import(pathToFileURL(join(here, '../src/engine/diagram.ts')).href);
const fixtureText = readFileSync(join(here, 'fixtures/TEST101-sample.studypack.json'), 'utf8');

let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);
const warningsOf = (r) => r.issues.filter((i) => i.severity === 'warning').map((i) => i.message);
const errorsOf = (r) => r.issues.filter((i) => i.severity === 'error').map((i) => i.message);

const loop = {
    id: 'loop',
    title: 'Feedback loop',
    alt: 'An amplifier A with feedback beta.',
    frame: { type: 'canvas', w: 300, h: 120 },
    elements: [
        { type: 'box', id: 'amp', at: [150, 40], label: 'A' },
        { type: 'box', id: 'beta', at: [150, 100], label: 'β' },
        { type: 'arrow', id: 'fb', from: 'amp', to: 'beta' },
        { type: 'text', id: 'note', at: [20, 20], text: 'Vin' },
    ],
};
const plot = {
    id: 'plot',
    title: 'Step',
    alt: 'A rising curve.',
    frame: { type: 'axes', x: [0, 5], y: [0, 1], xLabel: 't', yLabel: 'v', grid: true },
    elements: [{ type: 'path', id: 'curve', points: [[0, 0], [1, 0.63], [5, 1]], color: 'blue' }],
};

/** The fixture with diagrams, and `extra` merged into its first question. */
function pack(extra = {}, diagrams = [loop, plot]) {
    const p = JSON.parse(fixtureText);
    p.diagrams = diagrams;
    Object.assign(p.questions[0], extra);
    return p;
}

test('a pack without diagrams reads as before', () => {
    const r = S.parsePack(JSON.parse(fixtureText));
    assert.ok(r.pack);
    assert.equal(r.pack.diagrams, undefined);
    assert.ok(r.pack.questions.every((q) => q.diagrams === undefined));
});

test('reads diagrams and a question diagram with a view', () => {
    const r = S.parsePack(pack({ diagram: 'loop', diagramView: { highlight: ['beta'] } }));
    assert.deepEqual(warningsOf(r), []);
    assert.deepEqual(r.pack.diagrams.map((d) => d.id), ['loop', 'plot']);
    const d = r.pack.questions[0].diagrams;
    assert.equal(d.prompt.title, 'Feedback loop', 'a highlight keeps the title');
    assert.deepEqual(d.prompt.elements.map((e) => e.emphasis), ['dim', 'highlight', 'dim', 'dim']);
    assert.equal(d.options, undefined);
    assert.equal(d.optionCaptions, true);
});

test('mask, hide and patch drop the title unless the view gives one', () => {
    let d = S.parsePack(pack({ diagram: 'loop', diagramView: { mask: ['beta'], hide: ['note'] } })).pack.questions[0].diagrams.prompt;
    assert.equal(d.title, '');
    assert.equal(d.elements.find((e) => e.id === 'beta').label, '?');
    assert.equal(d.elements.find((e) => e.id === 'note'), undefined);
    d = S.parsePack(pack({ diagramView: { diagram: 'loop', patch: { amp: { label: 'G' } }, title: 'Loop', alt: 'Gain G' } })).pack.questions[0].diagrams.prompt;
    assert.equal(d.title, 'Loop');
    assert.equal(d.alt, 'Gain G');
    assert.equal(d.elements[0].label, 'G');
});

test('hiding a box takes its arrows with it', () => {
    const d = S.parsePack(pack({ diagram: 'loop', diagramView: { hide: ['beta'] } })).pack.questions[0].diagrams.prompt;
    assert.deepEqual(d.elements.map((e) => e.id), ['amp', 'note']);
});

test('option diagrams are kept in answer order, with optionCaptions', () => {
    const r = S.parsePack(
        pack({ optionDiagrams: ['plot', { diagram: 'plot', patch: { curve: { color: 'red' } } }, 'loop', { diagram: 'loop', mask: ['amp'] }], optionCaptions: false }),
    );
    assert.deepEqual(warningsOf(r), []);
    const d = r.pack.questions[0].diagrams;
    assert.equal(d.prompt, undefined);
    assert.equal(d.options.length, 4);
    assert.equal(d.options[1].elements[0].color, 'red');
    assert.equal(d.options[3].elements[0].label, '?');
    assert.equal(d.optionCaptions, false);
    // The order of shown options maps back to answers like the text does.
    const a = { question: r.pack.questions[0], order: [2, 0, 3, 1] };
    assert.equal(S.optionsOf(a)[1], r.pack.questions[0].correct);
    assert.equal(a.question.diagrams.options[a.order[1]].id, 'plot');
});

test('diagram problems are warnings, never errors, and the question stays', () => {
    const cases = [
        [{ diagram: 'nope' }, 'is not in "diagrams"'],
        [{ diagram: 'loop', diagramView: { highlight: ['ghost'] } }, 'no element with id "ghost"'],
        [{ diagram: 'loop', diagramView: { hide: ['amp', 'beta', 'fb', 'note'] } }, 'hides every element'],
        [{ diagram: 'loop', diagramView: { patch: { amp: { at: 'x' } } } }, "can't be drawn"],
        [{ diagram: 7 }, '"diagram" must be a diagram id'],
        [{ optionDiagrams: ['loop', 'plot'] }, 'needs 4 entries'],
        [{ optionDiagrams: ['loop', 'plot', 'loop', 'gone'] }, 'answers are shown as text'],
        [{ optionDiagrams: 'loop' }, 'must be a list of 4'],
    ];
    for (const [extra, fragment] of cases) {
        const r = S.parsePack(pack(extra));
        assert.ok(r.pack, `refused for ${JSON.stringify(extra)}`);
        assert.deepEqual(errorsOf(r), []);
        const all = warningsOf(r).join('\n');
        assert.ok(all.includes(fragment), `expected "${fragment}" in:\n${all}`);
        assert.equal(r.pack.questions.length, JSON.parse(fixtureText).questions.length);
    }
    // An unknown highlight ID still shows the diagram.
    assert.ok(S.parsePack(pack({ diagram: 'loop', diagramView: { highlight: ['ghost'] } })).pack.questions[0].diagrams.prompt);
});

test('broken diagrams are left out with a warning', () => {
    const r = S.parsePack(
        pack({}, [loop, loop, { id: 'x' }, { id: 'bad id!', frame: loop.frame, elements: loop.elements }, { ...plot, id: 'p2', alt: undefined }, 'str']),
    );
    assert.ok(r.pack);
    assert.deepEqual(r.pack.diagrams.map((d) => d.id), ['loop', 'p2']);
    const all = warningsOf(r).join('\n');
    for (const f of ['appears more than once', 'Diagram "x": the frame is missing', 'no usable id', 'no alt text', 'not a JSON object']) assert.ok(all.includes(f), f);
    assert.ok(S.parsePack({ ...pack(), diagrams: {} }).pack, '"diagrams" not a list is a warning');
});

test('layout keeps arrows at box edges and maps axes into the plot', () => {
    const scene = D.layout(loop);
    assert.equal(scene.width, 300);
    assert.equal(scene.height, 120);
    const arrow = scene.shapes.find((s) => s.kind === 'poly' && !s.closed);
    // amp is 36 high at y 40, beta at y 100: the arrow runs from 58 to 82.
    assert.ok(Math.abs(arrow.points[0][1] - 58) < 0.01 && Math.abs(arrow.points.at(-1)[1] - 82) < 0.01, JSON.stringify(arrow.points));
    const axes = D.layout(plot);
    assert.ok(axes.plot && axes.plot.x === 44 && axes.plot.y === 14);
    assert.deepEqual(D.ticks(0, 5), [0, 1, 2, 3, 4, 5]);
    assert.equal(D.tickLabel(-0.5), '−0.5');
});

test('SVG: palette as CSS variables, text escaped, highlight glows, dimmed fade', () => {
    const shown = S.parsePack(pack({ diagram: 'loop', diagramView: { highlight: ['beta'], patch: { note: { text: 'a<b & "c"' } } } })).pack.questions[0].diagrams.prompt;
    const svg = D.toSvg(shown);
    assert.ok(svg.startsWith('<svg') && svg.endsWith('</svg>'));
    assert.ok(svg.includes('var(--dg-ink)'));
    assert.ok(svg.includes('a&lt;b &amp; &quot;c&quot;'));
    assert.ok(svg.includes('class="dg-glow"'));
    assert.ok(svg.includes('opacity="0.4"'));
    assert.ok(svg.includes('aria-label="An amplifier A with feedback beta."'));
    assert.ok(D.toSvg(plot).includes('clipPath'));
});

test('embedded images: data URIs drawn, links and missing sizes refused, masked shows a "?" panel', () => {
    const src = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';
    const card = {
        id: 'card',
        title: 'A card',
        alt: 'A painted card.',
        frame: { type: 'canvas', w: 160, h: 320 },
        elements: [
            { type: 'image', id: 'art', at: [80, 160], w: 160, h: 320, src },
            { type: 'image', at: [80, 160], w: 160, h: 320, src: 'https://example.com/card.jpg' },
            { type: 'image', at: [80, 160], src },
        ],
    };
    const r = S.parsePack(pack({ diagram: 'card' }, [card]));
    const d = r.pack.diagrams[0];
    assert.deepEqual(d.elements.map((e) => e.type), ['image']);
    const all = warningsOf(r).join('\n');
    assert.ok(all.includes('data:image') && all.includes('"w"'), all);
    const svg = D.toSvg(d);
    assert.ok(svg.includes(`<image x="0" y="0" width="160" height="320" href="${src}"`), svg);
    const masked = S.parsePack(pack({ diagram: 'card', diagramView: { mask: ['art'] } }, [card])).pack.questions[0].diagrams.prompt;
    const ms = D.toSvg(masked);
    assert.ok(!ms.includes('<image') && ms.includes('>?</text>'), ms);
    assert.equal(D.imageOk('data:image/svg+xml;base64,PHN2Zz4='), false);
});

test('the sample pack has diagram questions and reads without warnings', () => {
    const r = S.parsePack(readFileSync(join(here, '../public/sample/demo.studypack.json'), 'utf8'));
    assert.deepEqual(warningsOf(r), []);
    const withDiagrams = r.pack.questions.filter((q) => q.diagrams);
    assert.ok(withDiagrams.some((q) => q.diagrams.options?.length === 4));
    assert.ok(withDiagrams.some((q) => q.diagrams.prompt));
    for (const q of withDiagrams) for (const d of [q.diagrams.prompt, ...(q.diagrams.options ?? [])].filter(Boolean)) D.toSvg(d);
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
console.log(`${passed}/${tests.length} diagram tests passed`);
