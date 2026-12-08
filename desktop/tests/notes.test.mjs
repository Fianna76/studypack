#!/usr/bin/env node
// Notes PDFs (src/engine/notes.ts): sections, chapters, cleaning, titles, module linking. Ported from the Android tests.
import assert from 'node:assert/strict';
import { test, run } from './harness.mjs';
const N = await import(new URL('../src/engine/notes.ts', import.meta.url).href);
const R = await import(new URL('../src/engine/rsvp.ts', import.meta.url).href);

const footer = 'EE5105 · ECG amplifier overview';
const page = (number, ...paragraphs) => ({ lines: [...paragraphs, footer, `${number}`], paragraphs: [...paragraphs, footer] });
const titlePage = page(1, 'EE5105 · Applied Circuit Design for Medical Electronics', 'ECG Amplifier: Single-Supply Bench Demo', 'Prepared 18 Nov 2026 · Sources: handout, lab notes');
const contentsPage = (withNumbers = true) =>
    page(2, 'Contents', ...[['1. The big picture', 3], ['2. Requirements', 3], ['3. CMRR', 4], ['3.1 Mechanisms', 4], ['4. Drill sheet', 5], ['5. Formula sheet', 6], ['Sources', 6]].map(([t, p]) => (withNumbers ? `${t} ........ ${p}` : t)));
const body = [
    page(3, '1. The big picture', 'The amplifier is a three-op-amp instrumentation amp.', 'Its signal path:', '1. Electrodes', '2. Stage 1 gain', '2. Requirements', 'The gain must be about 130.'),
    page(4, '3. CMRR', 'CMRR is limited by three mechanisms.', '3.1 Mechanisms', 'Time-constant mismatch at low frequency.'),
    page(5, '4. Drill sheet', 'Why does CMRR peak near 5 Hz? Mismatch below, stray capacitance above.'),
    page(6, '5. Formula sheet', 'τ = RC; G = 1 + 2R2/R1', 'Sources', 'Annotated design reference; lab handout.'),
];
const sections = (pages, outline = []) => N.detectSections(pages, outline).map((s) => [s.title, s.kind, s.startPage, s.startParagraph]);

test('overview layout from the contents page', () => {
    assert.deepEqual(sections([titlePage, contentsPage(), ...body]), [
        [null, 'front', 0, 0],
        ['1. The big picture', 'body', 2, 0],
        ['2. Requirements', 'body', 2, 5],
        ['3. CMRR', 'body', 3, 0],
        ['4. Drill sheet', 'body', 4, 0],
        ['5. Formula sheet', 'body', 5, 0],
        ['Sources', 'back', 5, 2],
    ]);
});
test('contents without page numbers', () => {
    const r = sections([titlePage, contentsPage(false), ...body]);
    assert.deepEqual(r.map((s) => s[0]), [null, '1. The big picture', '2. Requirements', '3. CMRR', '4. Drill sheet', '5. Formula sheet', 'Sources']);
    assert.equal(r.at(-1)[1], 'back');
});
test('a heading merged into its paragraph', () => {
    const merged = [...body];
    merged[1] = { lines: ['3. CMRR', 'CMRR is limited by three mechanisms.', footer, '4'], paragraphs: ['3. CMRR CMRR is limited by three mechanisms.', footer] };
    assert.deepEqual(sections([titlePage, contentsPage(), ...merged])[3], ['3. CMRR', 'body', 3, 0]);
});
test('the running footer is never an entry or a heading', () => {
    assert.ok(sections([titlePage, contentsPage(), ...body]).every((s) => s[0] !== footer));
});
test('bookmarks when there is no contents page', () => {
    const outline = [{ page: 2, title: '1. The big picture' }, { page: 3, title: '3. CMRR' }, { page: 5, title: 'Sources' }];
    assert.deepEqual(sections([titlePage, page(2, 'A short preface with a few words in it.'), ...body], outline), [
        [null, 'front', 0, 0],
        ['1. The big picture', 'body', 2, 0],
        ['3. CMRR', 'body', 3, 0],
        ['Sources', 'back', 5, 2],
    ]);
});
test('numbered headings when there is nothing else', () => {
    const pages = [
        titlePage,
        page(2, "1. Ohm's law", 'V equals I times R, so a 12 V supply over 3 mA means 4 kΩ.'),
        page(3, '2. Series and parallel', 'In series the current is the same. Steps:', '3. measure it.'),
        page(4, '3. RC circuits', 'Tau is RC.', 'References', 'A textbook.'),
    ];
    assert.deepEqual(sections(pages), [
        [null, 'front', 0, 0],
        ["1. Ohm's law", 'body', 1, 0],
        ['2. Series and parallel', 'body', 2, 0],
        ['3. RC circuits', 'body', 3, 0],
        ['References', 'back', 3, 2],
    ]);
});
test('no structure: blocks of five pages', () => {
    const pages = Array.from({ length: 12 }, (_, i) => ({ lines: [`Some running text on page ${i + 1} with enough words ` + 'word '.repeat(100)], paragraphs: [`Text ${i + 1}`] }));
    const r = N.detectSections(pages);
    assert.deepEqual(r.map((s) => s.startPage), [0, 5, 10]);
    assert.ok(r.every((s) => s.kind === 'body' && s.title === null));
});
test('a short document without structure is one section', () => {
    assert.deepEqual(N.detectSections([{ lines: ['Hello'], paragraphs: ['Hello'] }]), [{ title: null, kind: 'body', startPage: 0, startParagraph: 0 }]);
});
test('contents on the title page', () => {
    const combined = page(1, 'ECG Amplifier Overview', 'Contents', '1. The big picture ...... 2', '3. CMRR ...... 3');
    const r = sections([combined, ...body.slice(0, 2)]);
    assert.deepEqual(r.map((s) => s[0]), [null, '1. The big picture', '3. CMRR']);
    assert.equal(r[0][1], 'front');
});
test('the book starts after the front matter and stops before sources', () => {
    const book = N.buildBook({ pages: [titlePage, contentsPage(), ...body], outline: [] }, R.countWords);
    assert.equal(book.chapters[book.firstBody].title, '1. The big picture');
    const formula = book.chapters.findIndex((c) => c.title === '5. Formula sheet');
    assert.equal(N.nextChapterAfter(book, formula), null, 'reading does not run on into Sources');
    const sources = book.chapters.findIndex((c) => c.title === 'Sources');
    assert.equal(book.chapters[sources].kind, 'back');
    // Page 4 (index 3) starts at "3. CMRR".
    const p = N.positionForPage(book, 3);
    assert.equal(book.chapters[p.chapter].title, '3. CMRR');
    assert.equal(N.positionForPage(book, 0).chapter, book.firstBody, 'a front-matter page starts at section 1');
    const abs = N.absolute(book, { chapter: 2, index: 3 });
    assert.deepEqual(N.locate(book, abs), { chapter: 2, index: 3 });
    assert.equal(N.pageOfWord(book.chapters[1], 0), 2);
});
test('paragraph cleaning: wrapped lines, hyphenation, page numbers', () => {
    assert.deepEqual(N.cleanParagraphs('The compre-\nhension of\nthis text\n12\n\u2029Next para-\nGraph here'), ['The comprehension of this text', 'Next para- Graph here']);
    assert.deepEqual(N.cleanParagraphs('Page 3 of 10\n\nReal­text'), ['Realtext']);
});
test('pages from pdf.js items: lines, gaps and headings make paragraphs', () => {
    const it = (str, y, height = 10, hasEOL = true) => ({ str, x: 0, y, height, hasEOL });
    const p = N.pageFromItems([it('1. Introduction', 700, 16), it('The first line of the', 670), it('paragraph continues.', 658), it('A second paragraph.', 630), it('7', 40)]);
    assert.deepEqual(p.paragraphs, ['1. Introduction', 'The first line of the paragraph continues.', 'A second paragraph.']);
    assert.deepEqual(p.lines, ['1. Introduction', 'The first line of the', 'paragraph continues.', 'A second paragraph.', '7']);
});
test('note titles and modules', () => {
    assert.equal(N.noteTitle('EE5105-ecg-amp-overview.pdf', null, 'EE5105'), 'Ecg amp overview');
    assert.equal(N.noteTitle('x.pdf', '  Own title ', 'EE5105'), 'Own title');
    const packs = [{ moduleCode: 'EE4104', notes: ['ct4-notes.pdf'] }];
    assert.equal(N.moduleForNotes('CT4-Notes.pdf', packs, ['EE4104']), 'EE4104');
    assert.equal(N.moduleForNotes('EE5105A-x.pdf', [], ['EE5105', 'EE5105A']), 'EE5105A');
    assert.equal(N.moduleForNotes('EE5105x.pdf', [], ['EE5105']), null);
    assert.equal(N.moduleForNotes('random.pdf', [], ['EE5105']), null);
});

test('contents links: each entry leads to its section, nested entries included', () => {
    const links = N.contentsLinks([titlePage, contentsPage(), ...body]);
    assert.deepEqual(
        links.map((l) => [l.contentsPage, l.line.replace(/ \.+ \d+$/, ''), l.targetPage, l.heading]),
        [
            [1, '1. The big picture', 2, '1. The big picture'],
            [1, '2. Requirements', 2, '2. Requirements'],
            [1, '3. CMRR', 3, '3. CMRR'],
            [1, '3.1 Mechanisms', 3, '3.1 Mechanisms'],
            [1, '4. Drill sheet', 4, '4. Drill sheet'],
            [1, '5. Formula sheet', 5, '5. Formula sheet'],
            [1, 'Sources', 5, 'Sources'],
        ],
    );
});
test('contents links: an entry whose heading is missing goes by its printed page, offset like the others', () => {
    const renamed = [...body];
    renamed[2] = page(5, 'Practice', 'Why does CMRR peak near 5 Hz? Mismatch below, stray capacitance above.');
    const link = N.contentsLinks([titlePage, contentsPage(), ...renamed]).find((l) => l.line.startsWith('4. Drill sheet'));
    // Printed page 5 is the PDF's fifth page (index 4): the entries found agree that printed n is index n - 1.
    assert.deepEqual([link.targetPage, link.heading], [4, null]);
});
test('no contents page, no contents links', () => {
    assert.deepEqual(N.contentsLinks(body), []);
});
test('contents links are placed on their lines, with the heading as the place to scroll to', () => {
    const entries = [
        { contentsPage: 1, line: '1. Intro ........ 3', targetPage: 2, heading: '1. Intro' },
        { contentsPage: 1, line: '2. Method ........ 4', targetPage: 3, heading: '2. Method' },
    ];
    const placed = new Map([
        [1, [
            { text: 'Contents', left: 0.1, top: 0.1, right: 0.3, bottom: 0.13 },
            { text: '1. Intro', left: 0.1, top: 0.2, right: 0.4, bottom: 0.22 },
            { text: '2. Method . . . . 4', left: 0.1, top: 0.25, right: 0.9, bottom: 0.27 },
        ]],
        [3, [{ text: 'Preamble', left: 0.1, top: 0.1, right: 0.5, bottom: 0.12 }, { text: '2. Method', left: 0.1, top: 0.4, right: 0.4, bottom: 0.43 }]],
    ]);
    const links = N.placeContentsLinks(entries, placed);
    assert.equal(links.length, 2);
    assert.deepEqual([links[0].page, links[0].targetPage, links[0].targetTop], [1, 2, null]);
    assert.ok(links[0].top < 0.2 && links[0].bottom > 0.22);
    assert.deepEqual([links[1].targetPage, links[1].targetTop], [3, 0.4]);
});
test('search: case, accents and spacing ignored, highlighted over the matching characters', () => {
    const item = (str, left, right, baseline) => ({ str, left, right, baseline, height: 0.02 });
    const pages = [
        [item('The CMRR of the', 0.1, 0.5, 0.2), item('amplifier', 0.52, 0.7, 0.2), item('Résumé', 0.1, 0.3, 0.3)],
        [item('cmrr  again', 0.1, 0.4, 0.5)],
    ];
    const hits = N.searchPages(pages, 'cmrr');
    assert.deepEqual(hits.map((h) => h.page), [0, 1]);
    const [box] = hits[0].boxes;
    // "CMRR" is characters 4–7 of the 15 in "The CMRR of the".
    assert.ok(Math.abs(box.left - (0.1 + (0.4 * 4) / 15)) < 1e-9 && Math.abs(box.right - (0.1 + (0.4 * 8) / 15)) < 1e-9);
    assert.equal(N.searchPages(pages, 'the amplifier').length, 1, 'a match across two items of a line');
    assert.equal(N.searchPages(pages, 'the amplifier')[0].boxes.length, 2);
    assert.equal(N.searchPages(pages, 'resume').length, 1);
    assert.equal(N.searchPages(pages, 'CMRR again').length, 1);
    assert.deepEqual(N.searchPages(pages, '   '), []);
});

await run('notes');
