/**
 * Imports question packs and notes PDFs: picked with Import, dropped on the window, or downloaded by Drive sync. One
 * code path for all of them, as in the Android app:
 *
 * - each file is identified by its first bytes (a PDF starts with "%PDF", a pack with "{");
 * - packs go before PDFs, so a PDF named in a pack's pack.notes attaches to that pack's module even when both come
 *   together;
 * - a pack is validated (errors refuse it, warnings are reported); an equal or older version than the one imported asks
 *   before replacing it; history carries over for question IDs that are still there;
 * - a PDF goes to the module of a pack that lists it, else the module its file name starts with, else the user picks.
 *
 * Unattended imports (sync) never ask: an equal or older version is kept, and a PDF with no module waits. The exception, as
 * on Android: the same version with diagrams replaces a copy stored without them (imported before the app read diagrams).
 */
import { compareVersions, PACK_MAX_BYTES, parsePack } from '../engine/study.ts';
import { moduleForNotes, noteTitle } from '../engine/notes.ts';
import type { Db } from './db.ts';

export type IncomingFile = { name: string; bytes: ArrayBuffer };
export type FileKind = 'pack' | 'pdf' | 'unknown';

export type ImportOutcome =
    | {
          kind: 'pack';
          packId: string;
          title: string;
          moduleCode: string;
          questionCount: number;
          topicCount: number;
          version: string;
          replacedVersion: string | null;
          warnings: string[];
          infos: string[];
      }
    | { kind: 'notes'; noteId: number; title: string; moduleCode: string; pageCount: number; replaced: boolean }
    | { kind: 'kept'; version: string }
    | { kind: 'waiting' }
    | { kind: 'cancelled' }
    | { kind: 'failed'; messages: string[] };

export type ImportReport = { fileName: string; outcome: ImportOutcome };

export type ModuleChoice = { code: string; name: string | null };

/** Questions an interactive import asks; an unattended one never calls them. */
export type Asker = {
    replacePack(d: { fileName: string; title: string; currentVersion: string; newVersion: string; isOlder: boolean }): Promise<boolean>;
    chooseModule(d: { fileName: string; modules: ModuleChoice[] }): Promise<ModuleChoice | null>;
};

export type PdfInspector = (bytes: ArrayBuffer) => Promise<{ pageCount: number; title: string | null }>;

export const MAX_FILE_BYTES = 200 * 1024 * 1024;

export function sniff(bytes: ArrayBuffer, name: string): FileKind {
    const head = new Uint8Array(bytes, 0, Math.min(bytes.byteLength, 1024));
    let i = 0;
    // Skip a UTF-8 byte order mark and whitespace.
    if (head[0] === 0xef && head[1] === 0xbb && head[2] === 0xbf) i = 3;
    while (i < head.length && (head[i] === 0x20 || head[i] === 0x0a || head[i] === 0x0d || head[i] === 0x09)) i++;
    if (head[i] === 0x25 && head[i + 1] === 0x50 && head[i + 2] === 0x44 && head[i + 3] === 0x46) return 'pdf'; // %PDF
    if (head[i] === 0x7b) return 'pack'; // {
    const lower = name.toLowerCase();
    if (lower.endsWith('.pdf')) return 'pdf';
    if (lower.endsWith('.json')) return 'pack';
    return 'unknown';
}

export class Importer {
    /** Imports run one batch at a time. */
    private queue: Promise<unknown> = Promise.resolve();
    private db: Db;
    private inspectPdf: PdfInspector;
    private now: () => number;

    constructor(db: Db, inspectPdf: PdfInspector, now: () => number = Date.now) {
        this.db = db;
        this.inspectPdf = inspectPdf;
        this.now = now;
    }

    /** Imports a batch after any batch already running. Pass `ask` for an interactive import, omit it for sync. */
    import(files: IncomingFile[], ask?: Asker): Promise<ImportReport[]> {
        const run = this.queue.then(() => this.process(files, ask));
        this.queue = run.catch(() => {});
        return run;
    }

    private async process(files: IncomingFile[], ask?: Asker): Promise<ImportReport[]> {
        const order = { pack: 0, pdf: 1, unknown: 2 };
        const staged = files.map((f, index) => ({ ...f, index, kind: sniff(f.bytes, f.name) }));
        const reports: { index: number; report: ImportReport }[] = [];
        for (const f of [...staged].sort((a, b) => order[a.kind] - order[b.kind])) {
            let outcome: ImportOutcome;
            try {
                if (f.bytes.byteLength > MAX_FILE_BYTES) outcome = { kind: 'failed', messages: [`The file is larger than ${MAX_FILE_BYTES / 1024 / 1024} MB.`] };
                else if (f.kind === 'pack') outcome = await this.importPack(f, ask);
                else if (f.kind === 'pdf') outcome = await this.importPdf(f, ask);
                else outcome = { kind: 'failed', messages: ['This is neither a question pack (.studypack.json) nor a PDF.'] };
            } catch (e) {
                outcome = { kind: 'failed', messages: [`The file could not be imported: ${(e as Error)?.message ?? e}`] };
            }
            reports.push({ index: f.index, report: { fileName: f.name, outcome } });
        }
        // A pack's "Import X to attach the notes" is moot when X came in the same batch.
        const notesNow = new Set(reports.filter((r) => r.report.outcome.kind === 'notes').map((r) => r.report.fileName.toLowerCase()));
        for (const { report } of reports) {
            const o = report.outcome;
            if (o.kind === 'pack') o.infos = o.infos.filter((i) => !notesNow.has(/^Import (.+) to attach the notes\.$/.exec(i)?.[1]?.toLowerCase() ?? ''));
        }
        // In the order the files came, so sync can match reports to downloads.
        return reports.sort((a, b) => a.index - b.index).map((r) => r.report);
    }

    private async importPack(f: IncomingFile, ask?: Asker): Promise<ImportOutcome> {
        if (f.bytes.byteLength > PACK_MAX_BYTES) {
            return { kind: 'failed', messages: [`Packs can be at most ${PACK_MAX_BYTES / 1024 / 1024} MB. Split it into smaller packs.`] };
        }
        let text: string;
        try {
            text = new TextDecoder('utf-8', { fatal: true }).decode(f.bytes);
        } catch {
            return { kind: 'failed', messages: ['The pack is not UTF-8 text.'] };
        }
        const result = parsePack(text.replace(/^﻿/, ''));
        const pack = result.pack;
        if (!pack) return { kind: 'failed', messages: result.issues.filter((i) => i.severity === 'error').map((i) => i.message) };
        const info = pack.info;
        const warnings = result.issues.filter((i) => i.severity === 'warning').map((i) => i.message);
        const existing = await this.db.pack(info.id);
        if (existing) {
            const cmp = compareVersions(info.version, existing.info.version);
            const addsDiagrams = cmp === 0 && !existing.diagrams?.length && !!pack.diagrams?.length;
            if (cmp <= 0 && !addsDiagrams) {
                if (!ask) return { kind: 'kept', version: existing.info.version };
                const replace = await ask.replacePack({
                    fileName: f.name,
                    title: existing.info.title,
                    currentVersion: existing.info.version,
                    newVersion: info.version,
                    isOlder: cmp < 0,
                });
                if (!replace) return { kind: 'kept', version: existing.info.version };
            }
            const oldIds = new Set(existing.questions.map((q) => q.id));
            const kept = pack.questions.filter((q) => oldIds.has(q.id)).length;
            if (oldIds.size && kept * 2 < oldIds.size) {
                warnings.push(
                    `Only ${kept} of the ${oldIds.size} question IDs from version ${existing.info.version} are still in this version, ` +
                        'so history for the others is not carried over. Keep question IDs the same between versions.',
                );
            }
        }
        await this.db.savePack(pack, this.now());
        const have = new Set((await this.db.notes()).filter((n) => n.moduleCode === info.moduleCode).map((n) => n.fileName.toLowerCase()));
        const infos = [
            ...result.issues.filter((i) => i.severity === 'info').map((i) => i.message),
            ...info.notes.filter((n) => !have.has(n.toLowerCase())).map((n) => `Import ${n} to attach the notes.`),
        ];
        return {
            kind: 'pack',
            packId: info.id,
            title: info.title,
            moduleCode: info.moduleCode,
            questionCount: pack.questions.length,
            topicCount: pack.topics.length,
            version: info.version,
            replacedVersion: existing?.info.version ?? null,
            warnings,
            infos,
        };
    }

    private async importPdf(f: IncomingFile, ask?: Asker): Promise<ImportOutcome> {
        let pdf: { pageCount: number; title: string | null };
        try {
            pdf = await this.inspectPdf(f.bytes.slice(0));
        } catch (e) {
            const message = String((e as Error)?.message ?? e);
            if (/password/i.test(message)) return { kind: 'failed', messages: ['This PDF is password-protected. Save an unprotected copy and import that.'] };
            return { kind: 'failed', messages: ['This file is not a readable PDF.'] };
        }
        if (pdf.pageCount <= 0) return { kind: 'failed', messages: ['This PDF has no pages.'] };
        const modules = await this.db.modules();
        const packs = (await this.db.packs()).map((p) => ({ moduleCode: p.info.moduleCode, notes: p.info.notes }));
        let moduleCode = moduleForNotes(f.name, packs, modules.map((m) => m.code));
        let moduleName: string | null = null;
        if (!moduleCode) {
            if (!ask) return { kind: 'waiting' };
            const choice = await ask.chooseModule({ fileName: f.name, modules: modules.map((m) => ({ code: m.code, name: m.name })) });
            if (!choice || !choice.code.trim()) return { kind: 'cancelled' };
            moduleCode = choice.code.trim().toUpperCase();
            moduleName = choice.name?.trim() || null;
        }
        const existing = await this.db.noteByName(moduleCode, f.name);
        const title = noteTitle(f.name, pdf.title, moduleCode);
        const noteId = await this.db.saveNote(
            { moduleCode, moduleName, fileName: f.name, title, pageCount: pdf.pageCount, size: f.bytes.byteLength },
            f.bytes,
            this.now(),
            existing,
        );
        return { kind: 'notes', noteId, title, moduleCode, pageCount: pdf.pageCount, replaced: !!existing };
    }
}
