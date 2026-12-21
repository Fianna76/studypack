#!/usr/bin/env node
// Storage, import, PDFs and Drive sync (src/data), on fake-indexeddb and the real pdf.js.
import 'fake-indexeddb/auto';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test, run } from './harness.mjs';
const { Db } = await import(new URL('../src/data/db.ts', import.meta.url).href);
const { Importer, sniff } = await import(new URL('../src/data/importer.ts', import.meta.url).href);
const P = await import(new URL('../src/data/pdf.ts', import.meta.url).href);
const S = await import(new URL('../src/data/sync.ts', import.meta.url).href);
const N = await import(new URL('../src/engine/notes.ts', import.meta.url).href);
const R = await import(new URL('../src/engine/rsvp.ts', import.meta.url).href);
const Q = await import(new URL('../src/engine/study.ts', import.meta.url).href);

const buf = (b) => b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength);
const file = (path) => buf(readFileSync(new URL(path, import.meta.url)));
const samplePack = () => file('../public/sample/demo.studypack.json');
const samplePdf = () => file('../public/sample/DEMO101-circuits-overview.pdf');
const text = (s) => buf(Buffer.from(s, 'utf8'));
let n = 0;
async function setup() {
    const db = await Db.open(indexedDB, `test-${++n}`);
    let now = 1000;
    const importer = new Importer(db, P.inspectPdf, () => now);
    return { db, importer, tick: (t) => (now = t) };
}
const packJson = (version = '1.0.0', ids = ['a-1', 'a-2', 'b-1', 'b-2'], notes = ['TEST101-notes.pdf'], id = 'test-pack') =>
    JSON.stringify({
        format: 'studypack-mcq',
        schemaVersion: 1,
        pack: { id, title: `Pack ${id}`, moduleCode: 'TEST101', moduleName: 'Testing', version, created: '2026-11-18', notes },
        topics: [{ id: 'a', name: 'Topic A' }, { id: 'b', name: 'Topic B' }],
        questions: ids.map((q) => ({
            id: q, topic: q[0], type: 'single', prompt: `Question ${q}?`, correct: `Right answer ${q}`,
            distractors: [`Wrong one for ${q}`, `Wrong two for ${q}`, `Wrong three for ${q}`], explanation: `Because ${q}.`,
        })),
    });
const never = { replacePack: async () => assert.fail('asked to replace'), chooseModule: async () => assert.fail('asked for a module') };

test('an answer updates history and is logged; focus blocks are kept', async () => {
    const { db } = await setup();
    await db.recordAnswer('p/q1', (h) => ({ ...(h ?? { seen: 0, wrong: 0, lastAt: 0, lastCorrect: null, dontKnow: 0 }), seen: 1 }), {
        packId: 'p',
        questionId: 'q1',
        answeredAt: 5,
        correct: true,
        confidence: 'sure',
    });
    assert.equal((await db.history())['p/q1'].seen, 1);
    const answers = await db.answers();
    assert.equal(answers.length, 1);
    assert.equal(answers[0].confidence, 'sure');
    assert.equal(answers[0].source, 'quiz');
    await db.saveFocusBlock({
        startedAt: 1, endedAt: 2, plannedMinutes: 25, workedMinutes: 25, task: 't', plan: '', finished: 'yes', parkNote: null,
        sound: 'silence', experiment: false, probesOnTask: 1, probesOffTask: 0, probesPhone: 0,
    });
    assert.equal((await db.focusBlocks())[0].workedMinutes, 25);
});

test('identifies files by their first bytes', () => {
    assert.equal(sniff(samplePdf(), 'x.bin'), 'pdf');
    assert.equal(sniff(text('﻿  {"a":1}'), 'x.bin'), 'pack');
    assert.equal(sniff(text('hello'), 'notes.txt'), 'unknown');
});

test('imports the sample pack and its notes together, notes attached by pack.notes', async () => {
    const { db, importer } = await setup();
    const reports = await importer.import([{ name: 'DEMO101-circuits-overview.pdf', bytes: samplePdf() }, { name: 'demo.studypack.json', bytes: samplePack() }], never);
    assert.equal(reports[0].outcome.kind, 'notes', JSON.stringify(reports[0]));
    assert.equal(reports[1].outcome.kind, 'pack');
    assert.equal(reports[0].outcome.moduleCode, 'DEMO101');
    assert.deepEqual(reports[1].outcome.infos, [], 'no "import the notes" hint when they came together');
    assert.equal((await db.modules())[0].code, 'DEMO101');
    const note = (await db.notes())[0];
    assert.ok(note.pageCount >= 5, `pages ${note.pageCount}`);
});

test("the sample notes read as sections, starting after the title page and contents", async () => {
    const extracted = await P.extractPdf(samplePdf());
    const book = N.buildBook(extracted, R.countWords);
    const titles = book.chapters.map((c) => c.title);
    assert.equal(book.chapters[book.firstBody].title, "1. Ohm's law and power", JSON.stringify(titles));
    assert.equal(book.chapters.length, 7, JSON.stringify(titles));
    assert.equal(book.chapters[0].kind, 'front');
    assert.equal(book.chapters.at(-1).kind, 'back');
});

test('a broken pack is refused with its errors; the other files still import', async () => {
    const { db, importer } = await setup();
    const reports = await importer.import([{ name: 'broken.studypack.json', bytes: text('{"format": "studypack-mcq",') }, { name: 'ok.studypack.json', bytes: text(packJson()) }], never);
    assert.equal(reports[0].outcome.kind, 'failed');
    assert.ok(reports[0].outcome.messages.length > 0);
    assert.equal(reports[1].outcome.kind, 'pack');
    assert.ok(await db.pack('test-pack'));
});

test('the same version asks before replacing; unattended keeps it; a newer version keeps history', async () => {
    const { db, importer } = await setup();
    await importer.import([{ name: 'p.json', bytes: text(packJson()) }], never);
    await db.updateHistory('test-pack/a-1', (h) => Q.recordAnswer(h, false, false, 5));
    let asked = null;
    const ask = { ...never, replacePack: async (d) => ((asked = d), false) };
    const [kept] = await importer.import([{ name: 'p.json', bytes: text(packJson()) }], ask);
    assert.equal(asked.currentVersion, '1.0.0');
    assert.equal(asked.isOlder, false);
    assert.equal(kept.outcome.kind, 'kept');
    const [unattended] = await importer.import([{ name: 'p.json', bytes: text(packJson()) }]);
    assert.equal(unattended.outcome.kind, 'kept');
    const [newer] = await importer.import([{ name: 'p.json', bytes: text(packJson('1.1.0', ['a-1', 'a-2', 'b-1', 'b-3'])) }], never);
    assert.equal(newer.outcome.replacedVersion, '1.0.0');
    assert.equal((await db.history())['test-pack/a-1'].wrong, 1, 'history kept by question ID');
});

test('the same version with diagrams replaces a copy stored without them, without asking', async () => {
    const { db, importer } = await setup();
    await importer.import([{ name: 'p.json', bytes: text(packJson()) }], never);
    const withDiagrams = JSON.parse(packJson());
    withDiagrams.diagrams = [{ id: 'd', alt: 'A box.', frame: { type: 'canvas', w: 100, h: 60 }, elements: [{ type: 'box', id: 'b', at: [50, 30], label: 'B' }] }];
    withDiagrams.questions[0].diagram = 'd';
    const [added] = await importer.import([{ name: 'p.json', bytes: text(JSON.stringify(withDiagrams)) }]);
    assert.equal(added.outcome.kind, 'pack', JSON.stringify(added));
    const stored = await db.pack('test-pack');
    assert.equal(stored.diagrams.length, 1);
    assert.equal(stored.questions.find((q) => q.id === 'a-1').diagrams.prompt.id, 'd');
    const [again] = await importer.import([{ name: 'p.json', bytes: text(JSON.stringify(withDiagrams)) }]);
    assert.equal(again.outcome.kind, 'kept', 'once it has diagrams, the same version is kept again');
});

test('a PDF with no module asks (interactive) or waits (sync)', async () => {
    const { db, importer } = await setup();
    const [waiting] = await importer.import([{ name: 'lecture.pdf', bytes: samplePdf() }]);
    assert.equal(waiting.outcome.kind, 'waiting');
    const ask = { ...never, chooseModule: async (d) => ({ code: 'ee9999', name: 'New module' }) };
    const [chosen] = await importer.import([{ name: 'lecture.pdf', bytes: samplePdf() }], ask);
    assert.equal(chosen.outcome.moduleCode, 'EE9999');
    assert.equal((await db.modules())[0].name, 'New module');
    // Same file again: replaced, keeping its ID.
    const [again] = await importer.import([{ name: 'lecture.pdf', bytes: samplePdf() }], ask);
    assert.equal(again.outcome.replaced, true);
    assert.equal(again.outcome.noteId, chosen.outcome.noteId);
});

test('a file that is not a PDF but says so is refused', async () => {
    const { importer } = await setup();
    const [r] = await importer.import([{ name: 'fake.pdf', bytes: text('%PDF-1.7 not really') }], never);
    assert.equal(r.outcome.kind, 'failed');
});

test('deleting a pack takes its history and the scores only about it; deleting a module takes everything', async () => {
    const { db, importer } = await setup();
    await importer.import([{ name: 'a.json', bytes: text(packJson('1.0.0', undefined, [], 'pack-a')) }, { name: 'b.json', bytes: text(packJson('1.0.0', undefined, [], 'pack-b')) }], never);
    await db.updateHistory('pack-a/a-1', (h) => Q.recordAnswer(h, true, true, 5));
    await db.updateHistory('pack-b/a-1', (h) => Q.recordAnswer(h, true, true, 5));
    const base = { moduleCode: 'TEST101', startedAt: 1, endedAt: 2, mode: 'warmup', examMode: false, total: 4, answered: 4, correct: 3, dontKnow: 0, perTopic: [], seed: 1 };
    await db.saveSession({ ...base, packIds: ['pack-a'] });
    await db.saveSession({ ...base, packIds: ['pack-a', 'pack-b'] });
    await db.deletePack('pack-a');
    assert.deepEqual(Object.keys(await db.history()), ['pack-b/a-1']);
    assert.equal((await db.sessions()).length, 1, 'the mixed session stays');
    await db.deleteModule('TEST101');
    assert.equal((await db.packs()).length, 0);
    assert.equal((await db.sessions()).length, 0);
    assert.equal((await db.modules()).length, 0);
});

// ---- sync -----------------------------------------------------------------------------------

class FakeRemote {
    files = new Map();
    downloads = [];
    uploads = [];
    failWith = null;
    getErrors = new Map();
    add(id, name, bytes, modified = 1000) {
        this.files.set(id, { file: { id, name, mimeType: '', size: bytes.byteLength, modified }, bytes });
    }
    async ping() {
        return 'StudyPack Sync';
    }
    async list(path) {
        if (this.failWith) throw this.failWith;
        return path === 'packs' ? [...this.files.values()].map((f) => f.file) : [];
    }
    async get(id) {
        if (this.failWith) throw this.failWith;
        if (this.getErrors.has(id)) throw this.getErrors.get(id);
        const f = this.files.get(id);
        this.downloads.push(f.file.name);
        return f.bytes.slice(0);
    }
    async put(path, name, mime, bytes) {
        if (this.failWith) throw this.failWith;
        this.uploads.push({ path, name, json: JSON.parse(new TextDecoder().decode(bytes)) });
    }
}
async function syncSetup() {
    const { db, importer, tick } = await setup();
    const remote = new FakeRemote();
    const engine = new S.SyncEngine(db, importer, () => remote, '1.0.0', () => 5000);
    await engine.saveConfig({ relayUrl: 'https://example.invalid/exec', token: 'test-token', deviceName: 'test-laptop', enabled: true });
    return { db, remote, engine, tick };
}

test('sync: new files are downloaded PDF first and imported; unchanged ones are not downloaded again', async () => {
    const { db, remote, engine } = await syncSetup();
    remote.add('p1', 'demo.studypack.json', samplePack());
    remote.add('n1', 'DEMO101-circuits-overview.pdf', samplePdf());
    const first = await engine.sync();
    assert.equal(first.kind, 'done', JSON.stringify(first));
    assert.deepEqual(remote.downloads, ['DEMO101-circuits-overview.pdf', 'demo.studypack.json']);
    assert.ok(first.summary.startsWith('1 pack added, 1 notes PDF added'), first.summary);
    assert.equal((await db.notes())[0].moduleCode, 'DEMO101');
    assert.equal(remote.uploads.length, 1);
    remote.downloads = [];
    const second = await engine.sync();
    assert.equal(second.summary, 'Up to date');
    assert.deepEqual(remote.downloads, []);
    assert.equal(remote.uploads.length, 1, 'unchanged progress is not uploaded again');
});

test('sync: a changed file is downloaded again; a corrupt pack is recorded and does not block others', async () => {
    const { db, remote, engine } = await syncSetup();
    remote.add('bad', 'broken.studypack.json', text('{"format": '));
    remote.add('p1', 't.studypack.json', text(packJson()));
    const r = await engine.sync();
    assert.ok(r.summary.includes('1 file not imported'), r.summary);
    assert.ok(await db.pack('test-pack'));
    const bad = (await db.syncFiles()).find((f) => f.driveFileId === 'bad');
    assert.ok(bad.lastError);
    remote.downloads = [];
    remote.add('p1', 't.studypack.json', text(packJson('1.2.0')), 2000);
    const r2 = await engine.sync();
    assert.deepEqual(remote.downloads, ['t.studypack.json']);
    assert.ok(r2.summary.startsWith('1 pack updated'), r2.summary);
});

test('sync: a PDF with no module waits for its pack; removing files from Drive deletes nothing', async () => {
    const { db, remote, engine } = await syncSetup();
    remote.add('n1', 'lecture.pdf', samplePdf());
    const r = await engine.sync();
    assert.ok(r.summary.includes('1 PDF waiting for its pack'), r.summary);
    remote.downloads = [];
    await engine.sync();
    assert.deepEqual(remote.downloads, [], 'not downloaded again while nothing changed');
    remote.add('p1', 't.studypack.json', text(packJson('1.0.0', undefined, ['lecture.pdf'])));
    await engine.sync();
    assert.deepEqual(remote.downloads, ['t.studypack.json', 'lecture.pdf']);
    assert.equal((await db.notes())[0].moduleCode, 'TEST101');
    remote.files.clear();
    await engine.sync();
    assert.ok(await db.pack('test-pack'));
    assert.equal((await db.notes()).length, 1);
});

test('sync: progress document keyed by pack and question', async () => {
    const { db, remote, engine } = await syncSetup();
    remote.add('p1', 't.studypack.json', text(packJson()));
    await engine.sync();
    await db.updateHistory('test-pack/a-1', (h) => Q.recordAnswer(h, true, true, 7));
    await db.updateHistory('test-pack/b-2', (h) => Q.recordDontKnow(h, 8));
    await engine.sync();
    const up = remote.uploads.at(-1);
    assert.equal(up.path, 'devices/test-laptop');
    assert.equal(up.name, 'progress.json');
    assert.equal(up.json.format, 'studypack-progress');
    assert.equal(up.json.schemaVersion, 1);
    const q = Object.fromEntries(up.json.packs[0].questions.map((x) => [x.id, x]));
    assert.equal(q['a-1'].seen, 1);
    assert.equal(q['b-2'].dontKnow, 1);
});

test('sync: a rejected token stops; a network error retries; off does nothing', async () => {
    const { remote, engine } = await syncSetup();
    remote.failWith = new S.RelayError('unauthorised');
    assert.deepEqual(await engine.sync(), { kind: 'failed', message: 'Token rejected.' });
    assert.equal((await engine.config()).lastFailed, true);
    remote.failWith = new TypeError('fetch failed');
    const r = await engine.sync();
    assert.equal(r.kind, 'retry');
    assert.ok(!(await engine.config()).lastResult.includes('example.invalid'));
    remote.failWith = null;
    assert.equal((await engine.sync()).kind, 'done');
    await engine.saveConfig({ enabled: false });
    assert.equal((await engine.sync()).kind, 'off');
});

test('relay client: JSON body with the token, errors typed, HTML is a configuration error, base64 both ways', async () => {
    const sent = [];
    const answers = [
        { status: 200, text: '{"ok":true,"root":"StudyPack Sync"}' },
        { status: 200, text: JSON.stringify({ ok: true, files: [{ id: '1', name: 'x.pdf', mimeType: 'application/pdf', size: 3, modified: 9 }] }) },
        { status: 200, text: JSON.stringify({ ok: true, dataB64: Buffer.from([1, 2, 250]).toString('base64') }) },
        { status: 200, text: '{"ok":true,"id":"x"}' },
        { status: 200, text: '{"ok":false,"error":"too_large"}' },
        { status: 200, text: '<!DOCTYPE html><html>Sign in</html>' },
        { status: 500, text: 'oops' },
    ];
    const relay = new S.Relay('https://example.invalid/exec', 'test-token', async (url, body) => (sent.push(JSON.parse(body)), answers.shift()));
    assert.equal(await relay.ping(), 'StudyPack Sync');
    assert.deepEqual(await relay.list('packs'), [{ id: '1', name: 'x.pdf', mimeType: 'application/pdf', size: 3, modified: 9 }]);
    assert.deepEqual([...new Uint8Array(await relay.get('1'))], [1, 2, 250]);
    await relay.put('devices/x', 'progress.json', 'application/json', new Uint8Array([123, 125]));
    assert.equal(Buffer.from(sent[3].dataB64, 'base64').toString(), '{}');
    assert.ok(sent.every((b) => b.token === 'test-token'));
    await assert.rejects(relay.get('2'), (e) => e instanceof S.RelayError && e.fileProblem);
    await assert.rejects(relay.ping(), (e) => e instanceof S.RelayConfigError);
    await assert.rejects(relay.ping(), (e) => !(e instanceof S.RelayError) && /HTTP 500/.test(e.message));
    assert.equal(S.slug("Oisín's Laptop"), 'ois-n-s-laptop');
});

await run('data');
