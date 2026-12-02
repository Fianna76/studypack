/**
 * Drive sync, the same as the Android app's (see docs/DRIVE_SYNC.md): through the Apps Script relay the folder owner
 * deployed, pull new and changed packs and notes PDFs from the folder's packs/, and push this computer's progress to
 * devices/<device name>/progress.json when it changed.
 *
 * - Downloads go through the Importer like any import, unattended: an equal or older version is kept, and a PDF with no
 *   module waits until a pack that lists it arrives. A file is downloaded again only when Drive's modified time or size
 *   changes. Nothing is ever deleted because it left Drive.
 * - The progress document is the Android app's (studypack-progress, schema 1), keyed by pack and question ID.
 * - Runs never overlap. The relay URL and token are never logged or shown in messages.
 */
import { moduleForNotes } from '../engine/notes.ts';
import type { Db, SyncFileRecord } from './db.ts';
import type { Importer, ImportReport } from './importer.ts';

export type RemoteFile = { id: string; name: string; mimeType: string; size: number; modified: number };

/** The relay answered ok: false; `code` is its error string. */
export class RelayError extends Error {
    code: string;
    constructor(code: string) {
        super(`Relay error: ${code}`);
        this.code = code;
    }
    get unauthorised() {
        return this.code === 'unauthorised';
    }
    get fileProblem() {
        return this.code === 'too_large' || this.code === 'outside_sync_folder';
    }
    get clientBug() {
        return ['bad_json', 'unknown_action', 'missing_id', 'bad_name', 'bad_path', 'writes_only_allowed_under_devices', 'use_post'].includes(this.code);
    }
}

/** The URL answered, but not with the relay's JSON (wrong URL, a /dev URL, or the wrong access setting). */
export class RelayConfigError extends Error {}

/** One POST to the relay: returns the response's status and text. Tauri does it from Rust (no CORS); a browser uses fetch. */
export type Transport = (url: string, body: string) => Promise<{ status: number; text: string }>;

export const fetchTransport: Transport = async (url, body) => {
    // text/plain keeps it a "simple" request: Apps Script cannot answer a CORS preflight.
    const res = await fetch(url, { method: 'POST', body, headers: { 'Content-Type': 'text/plain;charset=utf-8' }, redirect: 'follow' });
    return { status: res.status, text: await res.text() };
};

export interface SyncRemote {
    ping(): Promise<string>;
    list(path: string): Promise<RemoteFile[]>;
    get(id: string): Promise<ArrayBuffer>;
    put(path: string, name: string, mimeType: string, bytes: Uint8Array): Promise<void>;
}

function toBase64(bytes: Uint8Array): string {
    let s = '';
    for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    return btoa(s);
}

function fromBase64(b64: string): ArrayBuffer {
    const s = atob(b64.replace(/\s+/g, ''));
    const out = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
    return out.buffer;
}

export class Relay implements SyncRemote {
    private url: string;
    private token: string;
    private transport: Transport;

    constructor(url: string, token: string, transport: Transport = fetchTransport) {
        this.url = url;
        this.token = token;
        this.transport = transport;
    }

    private async call(body: Record<string, unknown>): Promise<Record<string, unknown>> {
        const res = await this.transport(this.url, JSON.stringify({ ...body, token: this.token }));
        if (res.status < 200 || res.status >= 300) throw new Error(`HTTP ${res.status}`);
        let json: unknown;
        try {
            json = JSON.parse(res.text);
        } catch {
            throw new RelayConfigError('The relay did not answer with JSON');
        }
        if (!json || typeof json !== 'object') throw new RelayConfigError('The relay did not answer with JSON');
        const o = json as Record<string, unknown>;
        if (o.ok !== true) throw new RelayError(typeof o.error === 'string' && o.error ? o.error : 'unknown');
        return o;
    }

    async ping() {
        return String((await this.call({ action: 'ping' })).root ?? '');
    }

    async list(path: string): Promise<RemoteFile[]> {
        const files = (await this.call({ action: 'list', path })).files;
        if (!Array.isArray(files)) throw new Error("The relay's file list was missing");
        return files
            .filter((f) => f && typeof f.id === 'string' && typeof f.name === 'string')
            .map((f) => ({ id: f.id, name: f.name, mimeType: String(f.mimeType ?? ''), size: Number(f.size ?? 0), modified: Number(f.modified ?? 0) }));
    }

    async get(id: string): Promise<ArrayBuffer> {
        const data = (await this.call({ action: 'get', id })).dataB64;
        if (typeof data !== 'string') throw new Error('The relay sent no file data');
        return fromBase64(data);
    }

    async put(path: string, name: string, mimeType: string, bytes: Uint8Array) {
        await this.call({ action: 'put', path, name, mimeType, dataB64: toBase64(bytes) });
    }
}

/** A plain-English message for the screen. Never includes the URL or the token. */
export function describe(e: unknown): string {
    if (e instanceof RelayError) {
        if (e.unauthorised) return 'Token rejected.';
        if (e.clientBug) return `The relay rejected the request (${e.code}).`;
        return `The relay had a problem (${e.code.slice(0, 120)}).`;
    }
    if (e instanceof RelayConfigError) return "That URL isn't the relay. Check it ends in /exec.";
    const message = String((e as Error)?.message ?? e);
    if (/^HTTP \d+/.test(message)) return `Couldn't reach the relay (${message}).`;
    if (/invalid url|relative url|url scheme|builder error/i.test(message)) return "That URL isn't the relay. Check it starts with https:// and ends in /exec.";
    return "Couldn't reach the relay. Check the internet connection.";
}

// ---------------------------------------------------------------------------------------------
// Settings

export type SyncConfig = {
    relayUrl: string;
    token: string;
    deviceName: string;
    enabled: boolean;
    lastSyncAt: number | null;
    lastResult: string | null;
    lastFailed: boolean;
    lastProgressHash: string | null;
};

export const SYNC_KEY = 'sync';

export function emptySyncConfig(deviceName = 'computer'): SyncConfig {
    return { relayUrl: '', token: '', deviceName, enabled: false, lastSyncAt: null, lastResult: null, lastFailed: false, lastProgressHash: null };
}

export const isActive = (c: SyncConfig) => c.enabled && !!c.relayUrl.trim() && !!c.token.trim() && !!c.deviceName.trim();

/** A folder-safe device name: "Oisín's Laptop" → "oisn-s-laptop". */
export function slug(name: string): string {
    return name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40);
}

// ---------------------------------------------------------------------------------------------
// Progress export

export async function sha256(text: string): Promise<string> {
    const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
    return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

/**
 * The progress document (studypack-progress, schema 1, as the Android app writes it) and the hash of everything in it
 * but the export time, so unchanged progress is not uploaded again.
 */
export async function exportProgress(db: Db, device: string, appVersion: string, now: number): Promise<{ bytes: Uint8Array; hash: string }> {
    const [packs, history, sessions, notes] = await Promise.all([db.packs(), db.history(), db.sessions(), db.notes()]);
    const byPack = new Map<string, { id: string; seen: number; wrong: number; dontKnow: number; lastAnsweredAt: number | null; lastCorrect: boolean | null }[]>();
    for (const key of Object.keys(history).sort()) {
        const slash = key.indexOf('/');
        const packId = key.slice(0, slash);
        const h = history[key];
        const list = byPack.get(packId) ?? [];
        list.push({ id: key.slice(slash + 1), seen: h.seen, wrong: h.wrong, dontKnow: h.dontKnow, lastAnsweredAt: h.lastAt || null, lastCorrect: h.lastCorrect });
        byPack.set(packId, list);
    }
    const sortedPacks = [...packs].sort((a, b) => a.info.id.localeCompare(b.info.id));
    const content = {
        format: 'studypack-progress',
        schemaVersion: 1,
        device,
        appVersion,
        packs: [
            ...sortedPacks.map((p) => ({
                packId: p.info.id,
                packVersion: p.info.version,
                title: p.info.title,
                moduleCode: p.info.moduleCode,
                importedAt: p.importedAt,
                questions: byPack.get(p.info.id) ?? [],
            })),
            ...[...byPack.keys()].filter((id) => !packs.some((p) => p.info.id === id)).map((id) => ({ packId: id, packVersion: null, questions: byPack.get(id) })),
        ],
        sessions: [...sessions]
            .sort((a, b) => a.startedAt - b.startedAt || (a.id ?? 0) - (b.id ?? 0))
            .map((s) => ({
                moduleCode: s.moduleCode,
                packIds: s.packIds,
                mode: s.mode,
                examMode: s.examMode,
                startedAt: s.startedAt,
                endedAt: s.endedAt,
                total: s.total,
                answered: s.answered,
                correct: s.correct,
                dontKnow: s.dontKnow,
                seed: s.seed,
                perTopic: s.perTopic,
            })),
        notes: [...notes]
            .sort((a, b) => a.moduleCode.localeCompare(b.moduleCode) || a.fileName.localeCompare(b.fileName))
            .map((n) => ({ moduleCode: n.moduleCode, fileName: n.fileName, pageCount: n.pageCount, lastPage: n.lastPage, speedReadWord: n.rsvpWord })),
    };
    const hash = await sha256(JSON.stringify(content));
    const { format, schemaVersion, ...rest } = content;
    const doc = { format, schemaVersion, exportedAt: new Date(now).toISOString(), ...rest };
    return { bytes: new TextEncoder().encode(JSON.stringify(doc, null, 2)), hash };
}

// ---------------------------------------------------------------------------------------------
// One sync run

export type SyncOutcome = { kind: 'off' } | { kind: 'done'; summary: string } | { kind: 'failed'; message: string } | { kind: 'retry'; message: string };

export const PACKS_DIR = 'packs';
export const WAITING_FOR_PACK = 'Waiting for a pack that lists this PDF in pack.notes (or name it starting with the module code).';
const isPack = (name: string) => name.toLowerCase().endsWith('.studypack.json');
const isPdf = (name: string) => name.toLowerCase().endsWith('.pdf');

export class SyncEngine {
    private running: Promise<SyncOutcome> | null = null;
    private db: Db;
    private importer: Importer;
    private remoteFor: (c: SyncConfig) => SyncRemote;
    private appVersion: string;
    private now: () => number;

    constructor(db: Db, importer: Importer, remoteFor: (c: SyncConfig) => SyncRemote, appVersion: string, now: () => number = Date.now) {
        this.db = db;
        this.importer = importer;
        this.remoteFor = remoteFor;
        this.appVersion = appVersion;
        this.now = now;
    }

    /** The device folder name used until the user picks one (the computer's name, where the shell can tell). */
    defaultDevice = 'computer';

    async config(): Promise<SyncConfig> {
        return { ...emptySyncConfig(this.defaultDevice), ...((await this.db.getSetting<SyncConfig>(SYNC_KEY)) ?? {}) };
    }

    async saveConfig(change: Partial<SyncConfig>) {
        const cur = await this.config();
        const next = { ...cur, ...change };
        if (next.relayUrl.trim() !== cur.relayUrl.trim() || next.deviceName !== cur.deviceName) next.lastProgressHash = null;
        await this.db.setSetting(SYNC_KEY, next);
    }

    get isRunning() {
        return this.running !== null;
    }

    /** One sync; a call while one runs waits for it. */
    sync(): Promise<SyncOutcome> {
        this.running ??= this.runOnce().finally(() => {
            this.running = null;
        });
        return this.running;
    }

    private async runOnce(): Promise<SyncOutcome> {
        const config = await this.config();
        if (!isActive(config)) return { kind: 'off' };
        let outcome: SyncOutcome;
        try {
            outcome = { kind: 'done', summary: await this.run(config, this.remoteFor(config)) };
        } catch (e) {
            if (e instanceof RelayError) outcome = e.unauthorised || e.clientBug ? { kind: 'failed', message: describe(e) } : { kind: 'retry', message: describe(e) };
            else if (e instanceof RelayConfigError) outcome = { kind: 'failed', message: describe(e) };
            else outcome = { kind: 'retry', message: describe(e) };
        }
        const result =
            outcome.kind === 'done' ? outcome.summary : outcome.kind === 'retry' ? `${outcome.message} Trying again later.` : outcome.kind === 'failed' ? outcome.message : null;
        if (result) await this.saveConfig({ lastSyncAt: this.now(), lastResult: result, lastFailed: outcome.kind !== 'done' });
        return outcome;
    }

    private async run(config: SyncConfig, remote: SyncRemote): Promise<string> {
        const tally = { packsAdded: 0, packsUpdated: 0, notesAdded: 0, notesUpdated: 0, waiting: 0, problems: 0, uploaded: false };

        // Pull
        const listed = (await remote.list(PACKS_DIR)).filter((f) => isPack(f.name) || isPdf(f.name));
        const known = new Map((await this.db.syncFiles()).map((r) => [r.driveFileId, r]));
        const changed = listed.filter((f) => {
            const row = known.get(f.id);
            return !row || row.modified !== f.modified || row.size !== f.size;
        });
        // PDFs download first; the import takes packs first, so notes named in a pack attach to its module.
        await this.importAll(remote, [...changed].sort((a, b) => Number(isPack(a.name)) - Number(isPack(b.name))), known, tally);

        const waiting = listed.filter((f) => {
            const row = known.get(f.id);
            return row && row.waiting && row.modified === f.modified && row.size === f.size;
        });
        if (waiting.length) {
            const packs = (await this.db.packs()).map((p) => ({ moduleCode: p.info.moduleCode, notes: p.info.notes }));
            const modules = (await this.db.modules()).map((m) => m.code);
            await this.importAll(remote, waiting.filter((f) => moduleForNotes(f.name, packs, modules)), known, tally);
        }

        // Push
        const progress = await exportProgress(this.db, config.deviceName, this.appVersion, this.now());
        if (progress.hash !== config.lastProgressHash) {
            await remote.put(`devices/${config.deviceName}`, 'progress.json', 'application/json', progress.bytes);
            await this.saveConfig({ lastProgressHash: progress.hash });
            tally.uploaded = true;
        }

        const count = (n: number, one: string, many: string) => (n ? `${n} ${n === 1 ? one : many}` : null);
        const parts = [
            count(tally.packsAdded, 'pack added', 'packs added'),
            count(tally.packsUpdated, 'pack updated', 'packs updated'),
            count(tally.notesAdded, 'notes PDF added', 'notes PDFs added'),
            count(tally.notesUpdated, 'notes PDF updated', 'notes PDFs updated'),
            count(tally.waiting, 'PDF waiting for its pack', 'PDFs waiting for their packs'),
            count(tally.problems, 'file not imported', 'files not imported'),
            tally.uploaded ? 'progress uploaded' : null,
        ].filter(Boolean) as string[];
        if (!parts.length) return 'Up to date';
        const text = parts.join(', ');
        return text[0].toUpperCase() + text.slice(1);
    }

    private async importAll(
        remote: SyncRemote,
        files: RemoteFile[],
        known: Map<string, SyncFileRecord>,
        tally: { packsAdded: number; packsUpdated: number; notesAdded: number; notesUpdated: number; waiting: number; problems: number },
    ) {
        if (!files.length) return;
        const downloads: { file: RemoteFile; bytes: ArrayBuffer }[] = [];
        for (const file of files) {
            try {
                downloads.push({ file, bytes: await remote.get(file.id) });
            } catch (e) {
                if (!(e instanceof RelayError) || !e.fileProblem) throw e;
                await this.record(known, file, { lastError: e.code === 'too_large' ? 'Too large for the relay (over 25 MB).' : 'Not inside the sync folder.' });
                tally.problems++;
            }
        }
        const reports: ImportReport[] = await this.importer.import(downloads.map((d) => ({ name: d.file.name, bytes: d.bytes })));
        for (let i = 0; i < downloads.length; i++) {
            const file = downloads[i].file;
            const o = reports[i].outcome;
            if (o.kind === 'pack') {
                await this.record(known, file, { importedAt: this.now(), localPath: o.packId });
                if (o.replacedVersion === null) tally.packsAdded++;
                else tally.packsUpdated++;
            } else if (o.kind === 'notes') {
                await this.record(known, file, { importedAt: this.now(), localPath: `note:${o.noteId}` });
                if (o.replaced) tally.notesUpdated++;
                else tally.notesAdded++;
            } else if (o.kind === 'kept') {
                await this.record(known, file, { importedAt: this.now() });
            } else if (o.kind === 'waiting') {
                await this.record(known, file, { lastError: WAITING_FOR_PACK, waiting: true });
                tally.waiting++;
            } else {
                await this.record(known, file, { lastError: o.kind === 'failed' ? o.messages.join(' ').slice(0, 500) : 'Not imported.' });
                tally.problems++;
            }
        }
    }

    private async record(known: Map<string, SyncFileRecord>, file: RemoteFile, change: Partial<SyncFileRecord>) {
        const prev = known.get(file.id);
        const row: SyncFileRecord = {
            driveFileId: file.id,
            name: file.name,
            modified: file.modified,
            size: file.size,
            importedAt: change.importedAt ?? prev?.importedAt ?? null,
            localPath: change.localPath ?? prev?.localPath ?? null,
            lastError: change.lastError ?? null,
            waiting: change.waiting ?? false,
        };
        await this.db.putSyncFile(row);
        known.set(file.id, row);
    }
}
