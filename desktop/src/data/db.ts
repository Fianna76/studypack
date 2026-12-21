/**
 * Everything StudyPack keeps, in the webview's IndexedDB (in the app's own data folder under Tauri): packs, modules,
 * notes PDFs (metadata and the files themselves), answer history, quiz results, settings and Drive sync state.
 *
 * The same rules as the Android app: history is keyed by pack ID and question ID, so it survives re-importing a newer
 * version of a pack; deleting a pack takes its history and the scores that were only about it; deleting a module
 * takes everything in it. `changes` notifies the UI after every write.
 */
import type { StudyHistory, StudyPack } from '../engine/study.ts';
import type { ExtractedPdf } from '../engine/notes.ts';

export type PackRecord = StudyPack & { importedAt: number };
export type ModuleRecord = { code: string; name: string | null };
export type NoteRecord = {
    id: number;
    moduleCode: string;
    fileName: string;
    title: string;
    pageCount: number;
    /** Zero-based page the viewer was last on. */
    lastPage: number;
    /** Speed reading: the word reached in the whole document, or -1. */
    rsvpWord: number;
    importedAt: number;
    size: number;
};
export type SessionRecord = {
    id?: number;
    moduleCode: string;
    startedAt: number;
    endedAt: number;
    /** A StudyLength, or "retry". */
    mode: string;
    examMode: boolean;
    packIds: string[];
    total: number;
    answered: number;
    correct: number;
    dontKnow: number;
    perTopic: { topicId: string; correct: number; answered: number }[];
    seed: number;
};
export type SyncFileRecord = {
    driveFileId: string;
    name: string;
    modified: number;
    size: number;
    importedAt: number | null;
    localPath: string | null;
    lastError: string | null;
    waiting: boolean;
};

/** One answer, for confidence calibration and the focus dashboard. */
export type AnswerRecord = {
    id?: number;
    packId: string;
    questionId: string;
    answeredAt: number;
    correct: boolean;
    /** A Confidence, if one was given. */
    confidence: string | null;
    source: 'quiz';
};

/** One focus block (a timed stretch of work) from the Focus screen. */
export type FocusBlockRecord = {
    id?: number;
    startedAt: number;
    endedAt: number;
    plannedMinutes: number;
    workedMinutes: number;
    task: string;
    plan: string;
    /** 'yes', 'partly', 'no', or null if not said. */
    finished: string | null;
    parkNote: string | null;
    sound: string;
    experiment: boolean;
    probesOnTask: number;
    probesOffTask: number;
    probesPhone: number;
};

const NAME = 'studypack';
// 2: answers and focus blocks.
const VERSION = 2;
const STORES = ['packs', 'modules', 'notes', 'noteFiles', 'noteText', 'stats', 'sessions', 'kv', 'syncFiles', 'answers', 'focus'] as const;
type StoreName = (typeof STORES)[number];

function req<T>(r: IDBRequest<T>): Promise<T> {
    return new Promise((resolve, reject) => {
        r.onsuccess = () => resolve(r.result);
        r.onerror = () => reject(r.error);
    });
}

function done(tx: IDBTransaction): Promise<void> {
    return new Promise((resolve, reject) => {
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
        tx.onabort = () => reject(tx.error ?? new Error('Transaction aborted'));
    });
}

export class Db {
    private db: IDBDatabase;
    private listeners = new Set<() => void>();
    private version = 0;

    private constructor(db: IDBDatabase) {
        this.db = db;
    }

    static async open(factory: IDBFactory = indexedDB, name = NAME): Promise<Db> {
        const open = factory.open(name, VERSION);
        open.onupgradeneeded = () => {
            const db = open.result;
            if (!db.objectStoreNames.contains('packs')) db.createObjectStore('packs', { keyPath: 'info.id' });
            if (!db.objectStoreNames.contains('modules')) db.createObjectStore('modules', { keyPath: 'code' });
            if (!db.objectStoreNames.contains('notes')) db.createObjectStore('notes', { keyPath: 'id', autoIncrement: true });
            if (!db.objectStoreNames.contains('noteFiles')) db.createObjectStore('noteFiles');
            if (!db.objectStoreNames.contains('noteText')) db.createObjectStore('noteText');
            if (!db.objectStoreNames.contains('stats')) db.createObjectStore('stats');
            if (!db.objectStoreNames.contains('sessions')) db.createObjectStore('sessions', { keyPath: 'id', autoIncrement: true });
            if (!db.objectStoreNames.contains('kv')) db.createObjectStore('kv');
            if (!db.objectStoreNames.contains('syncFiles')) db.createObjectStore('syncFiles', { keyPath: 'driveFileId' });
            if (!db.objectStoreNames.contains('answers')) db.createObjectStore('answers', { keyPath: 'id', autoIncrement: true });
            if (!db.objectStoreNames.contains('focus')) db.createObjectStore('focus', { keyPath: 'id', autoIncrement: true });
        };
        return new Db(await req(open));
    }

    /** Bumped after every write; the UI re-reads what it shows. */
    get changeCount() {
        return this.version;
    }

    subscribe(fn: () => void): () => void {
        this.listeners.add(fn);
        return () => void this.listeners.delete(fn);
    }

    private changed() {
        this.version++;
        for (const fn of this.listeners) fn();
    }

    private async all<T>(store: StoreName): Promise<T[]> {
        return req(this.db.transaction(store).objectStore(store).getAll()) as Promise<T[]>;
    }

    private async get<T>(store: StoreName, key: IDBValidKey): Promise<T | undefined> {
        return req(this.db.transaction(store).objectStore(store).get(key)) as Promise<T | undefined>;
    }

    /** Runs `fn` in one read-write transaction over `stores`, then notifies listeners. */
    private async write(stores: StoreName[], fn: (tx: IDBTransaction) => void | Promise<void>): Promise<void> {
        const tx = this.db.transaction(stores, 'readwrite');
        const finished = done(tx);
        await fn(tx);
        await finished;
        this.changed();
    }

    // Modules and packs

    modules = () => this.all<ModuleRecord>('modules');
    packs = () => this.all<PackRecord>('packs');
    pack = (id: string) => this.get<PackRecord>('packs', id);

    /** Stores a pack, replacing an earlier version with the same ID. History is untouched (kept by question ID). */
    async savePack(pack: StudyPack, now: number): Promise<void> {
        const previous = await this.pack(pack.info.id);
        await this.write(['packs', 'modules', 'notes'], async (tx) => {
            tx.objectStore('packs').put({ ...pack, importedAt: now });
            await this.ensureModuleIn(tx, pack.info.moduleCode, pack.info.moduleName ?? null);
            if (previous && previous.info.moduleCode !== pack.info.moduleCode) await this.deleteModuleIfEmptyIn(tx, previous.info.moduleCode);
        });
    }

    private async ensureModuleIn(tx: IDBTransaction, code: string, name: string | null) {
        const store = tx.objectStore('modules');
        const existing = (await req(store.get(code))) as ModuleRecord | undefined;
        if (!existing) store.put({ code, name });
        else if (!existing.name && name) store.put({ code, name });
    }

    private async deleteModuleIfEmptyIn(tx: IDBTransaction, code: string) {
        const packs = (await req(tx.objectStore('packs').getAll())) as PackRecord[];
        const notes = (await req(tx.objectStore('notes').getAll())) as NoteRecord[];
        if (!packs.some((p) => p.info.moduleCode === code) && !notes.some((n) => n.moduleCode === code)) tx.objectStore('modules').delete(code);
    }

    /** Deletes a pack, its answer history, and the quiz scores that were only about it. */
    async deletePack(id: string): Promise<void> {
        const pack = await this.pack(id);
        if (!pack) return;
        const code = pack.info.moduleCode;
        await this.write(['packs', 'stats', 'sessions', 'modules', 'notes'], async (tx) => {
            tx.objectStore('packs').delete(id);
            tx.objectStore('stats').delete(IDBKeyRange.bound(`${id}/`, `${id}/￿`));
            const packs = ((await req(tx.objectStore('packs').getAll())) as PackRecord[]).filter((p) => p.info.moduleCode === code && p.info.id !== id);
            const remaining = new Set(packs.map((p) => p.info.id));
            const sessions = (await req(tx.objectStore('sessions').getAll())) as SessionRecord[];
            for (const s of sessions) if (s.moduleCode === code && !s.packIds.some((p) => remaining.has(p))) tx.objectStore('sessions').delete(s.id!);
            await this.deleteModuleIfEmptyIn(tx, code);
        });
    }

    /** Deletes a module and everything in it: packs, history, scores and notes. */
    async deleteModule(code: string): Promise<void> {
        const packs = (await this.packs()).filter((p) => p.info.moduleCode === code);
        const notes = (await this.notes()).filter((n) => n.moduleCode === code);
        await this.write(['packs', 'stats', 'sessions', 'modules', 'notes', 'noteFiles', 'noteText'], async (tx) => {
            for (const p of packs) {
                tx.objectStore('packs').delete(p.info.id);
                tx.objectStore('stats').delete(IDBKeyRange.bound(`${p.info.id}/`, `${p.info.id}/￿`));
            }
            for (const n of notes) {
                tx.objectStore('notes').delete(n.id);
                tx.objectStore('noteFiles').delete(n.id);
                tx.objectStore('noteText').delete(n.id);
            }
            const sessions = (await req(tx.objectStore('sessions').getAll())) as SessionRecord[];
            for (const s of sessions) if (s.moduleCode === code) tx.objectStore('sessions').delete(s.id!);
            tx.objectStore('modules').delete(code);
        });
    }

    async renameModule(code: string, name: string | null) {
        await this.write(['modules'], (tx) => void tx.objectStore('modules').put({ code, name }));
    }

    // Notes

    notes = () => this.all<NoteRecord>('notes');
    note = (id: number) => this.get<NoteRecord>('notes', id);
    noteFile = (id: number) => this.get<Blob | ArrayBuffer>('noteFiles', id);
    noteText = (id: number) => this.get<ExtractedPdf>('noteText', id);

    async noteByName(moduleCode: string, fileName: string): Promise<NoteRecord | undefined> {
        const lower = fileName.toLowerCase();
        return (await this.notes()).find((n) => n.moduleCode === moduleCode && n.fileName.toLowerCase() === lower);
    }

    /**
     * Adds a notes PDF, or replaces `replacing` (same module and file name) keeping its ID and page. A replaced PDF has
     * different text, so speed reading starts over. Returns the note's ID.
     */
    async saveNote(
        meta: { moduleCode: string; moduleName: string | null; fileName: string; title: string; pageCount: number; size: number },
        bytes: ArrayBuffer,
        now: number,
        replacing?: NoteRecord,
    ): Promise<number> {
        let id = replacing?.id ?? 0;
        await this.write(['notes', 'noteFiles', 'noteText', 'modules'], async (tx) => {
            await this.ensureModuleIn(tx, meta.moduleCode, meta.moduleName);
            const record: Omit<NoteRecord, 'id'> & { id?: number } = {
                moduleCode: meta.moduleCode,
                fileName: meta.fileName,
                title: meta.title,
                pageCount: meta.pageCount,
                lastPage: replacing ? Math.min(replacing.lastPage, Math.max(0, meta.pageCount - 1)) : 0,
                rsvpWord: -1,
                importedAt: now,
                size: meta.size,
            };
            if (replacing) record.id = replacing.id;
            id = (await req(tx.objectStore('notes').put(record))) as number;
            tx.objectStore('noteFiles').put(bytes, id);
            tx.objectStore('noteText').delete(id);
        });
        return id;
    }

    async deleteNote(id: number) {
        const note = await this.note(id);
        if (!note) return;
        await this.write(['notes', 'noteFiles', 'noteText', 'modules', 'packs'], async (tx) => {
            tx.objectStore('notes').delete(id);
            tx.objectStore('noteFiles').delete(id);
            tx.objectStore('noteText').delete(id);
            await this.deleteModuleIfEmptyIn(tx, note.moduleCode);
        });
    }

    /** Remembers where the viewer or the speed reader got to (no change notification: nothing on screen depends on it). */
    async setReadingPosition(id: number, page: number, word?: number) {
        const tx = this.db.transaction('notes', 'readwrite');
        const store = tx.objectStore('notes');
        const note = (await req(store.get(id))) as NoteRecord | undefined;
        if (note) store.put({ ...note, lastPage: page, rsvpWord: word ?? note.rsvpWord });
        await done(tx);
    }

    async cacheNoteText(id: number, text: ExtractedPdf) {
        const tx = this.db.transaction('noteText', 'readwrite');
        tx.objectStore('noteText').put(text, id);
        await done(tx);
    }

    // History and results

    async history(): Promise<Record<string, StudyHistory>> {
        const tx = this.db.transaction('stats');
        const store = tx.objectStore('stats');
        const [keys, values] = await Promise.all([req(store.getAllKeys()), req(store.getAll())]);
        return Object.fromEntries(keys.map((k, i) => [String(k), values[i] as StudyHistory]));
    }

    async updateHistory(key: string, change: (h: StudyHistory | undefined) => StudyHistory) {
        await this.write(['stats'], async (tx) => {
            const store = tx.objectStore('stats');
            store.put(change((await req(store.get(key))) as StudyHistory | undefined), key);
        });
    }

    /** Updates a question's history and logs the answer, in one write. */
    async recordAnswer(
        key: string,
        change: (h: StudyHistory | undefined) => StudyHistory,
        answer: Omit<AnswerRecord, 'id' | 'source'>,
    ) {
        await this.write(['stats', 'answers'], async (tx) => {
            const store = tx.objectStore('stats');
            store.put(change((await req(store.get(key))) as StudyHistory | undefined), key);
            tx.objectStore('answers').add({ ...answer, source: 'quiz' });
        });
    }

    answers = () => this.all<AnswerRecord>('answers');

    focusBlocks = () => this.all<FocusBlockRecord>('focus');

    async saveFocusBlock(block: FocusBlockRecord) {
        await this.write(['focus'], (tx) => void tx.objectStore('focus').add(block));
    }

    sessions = () => this.all<SessionRecord>('sessions');

    async saveSession(s: SessionRecord): Promise<number> {
        let id = 0;
        await this.write(['sessions'], async (tx) => {
            id = (await req(tx.objectStore('sessions').add(s))) as number;
        });
        return id;
    }

    // Settings

    async getSetting<T>(key: string): Promise<T | undefined> {
        return this.get<T>('kv', key);
    }

    async setSetting(key: string, value: unknown, notify = true) {
        const tx = this.db.transaction('kv', 'readwrite');
        tx.objectStore('kv').put(value, key);
        await done(tx);
        if (notify) this.changed();
    }

    // Drive sync

    syncFiles = () => this.all<SyncFileRecord>('syncFiles');

    async putSyncFile(row: SyncFileRecord) {
        await this.write(['syncFiles'], (tx) => void tx.objectStore('syncFiles').put(row));
    }
}
