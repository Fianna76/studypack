import { Memorise } from './memorise.tsx';
import { FocusDashboard, FocusDock, FocusProvider, FocusScreen } from './focus.tsx';
import { Progress } from './progress.tsx';
import { useCallback, useEffect, useMemo, useRef, useState } from 'preact/hooks';
import type { Db } from '../data/db.ts';
import type { Asker, ImportReport, Importer, IncomingFile, ModuleChoice } from '../data/importer.ts';
import { isActive, type SyncEngine, type SyncOutcome } from '../data/sync.ts';
import { Dialog, Icon, plural, ServicesContext, type Route, type Services } from './common.tsx';
import { Library, ModuleScreen } from './library.tsx';
import { NotesViewer } from './notes.tsx';
import { Quiz, Setup } from './quiz.tsx';
import { Reader } from './reader.tsx';
import { GameHost, PlayerScreen } from './game.tsx';
import { SyncScreen } from './syncScreen.tsx';

type Decision =
    | { kind: 'replace'; fileName: string; title: string; currentVersion: string; newVersion: string; isOlder: boolean; answer: (v: boolean) => void }
    | { kind: 'module'; fileName: string; modules: ModuleChoice[]; answer: (v: ModuleChoice | null) => void };

const HOUR = 60 * 60 * 1000;
const RETRY_DELAYS = [30_000, 60_000, 120_000, 240_000];

export type AppProps = {
    db: Db;
    importer: Importer;
    sync: SyncEngine;
    appVersion: string;
    makeRemote: (url: string, token: string) => { ping(): Promise<string> };
    sample: () => Promise<IncomingFile[]>;
};

export function App({ db, importer, sync, appVersion, makeRemote, sample }: AppProps) {
    const [stack, setStack] = useState<Route[]>([{ name: 'library' }]);
    const route = stack[stack.length - 1];
    const [decision, setDecision] = useState<Decision | null>(null);
    const [importing, setImporting] = useState(0);
    const [reports, setReports] = useState<ImportReport[]>([]);
    const [dragging, setDragging] = useState(false);
    const [syncing, setSyncing] = useState(false);
    const fileInput = useRef<HTMLInputElement>(null);
    const defaultModule = useRef<string | undefined>(undefined);

    const asker: Asker = useMemo(
        () => ({
            replacePack: (d) => new Promise((answer) => setDecision({ kind: 'replace', ...d, answer })),
            chooseModule: (d) => new Promise((answer) => setDecision({ kind: 'module', ...d, answer })),
        }),
        [],
    );

    const importFiles = useCallback(
        async (files: IncomingFile[], intoModule?: string) => {
            if (!files.length) return;
            setImporting((n) => n + 1);
            try {
                const ask: Asker = intoModule ? { ...asker, chooseModule: async () => ({ code: intoModule, name: null }) } : asker;
                const result = await importer.import(files, ask);
                setReports((r) => [...r, ...result]);
            } finally {
                setImporting((n) => n - 1);
            }
        },
        [importer, asker],
    );
    const readFiles = async (list: FileList | File[]) => Promise.all([...list].map(async (f) => ({ name: f.name, bytes: await f.arrayBuffer() })));

    // Sync: on start, every hour, after quizzes and on "Sync now"; temporary failures retry with backoff.
    const syncTimer = useRef<number>(0);
    const runSync = useCallback(
        async (attempt = 0) => {
            clearTimeout(syncTimer.current);
            if (!isActive(await sync.config())) return;
            setSyncing(true);
            let outcome: SyncOutcome;
            try {
                outcome = await sync.sync();
            } finally {
                setSyncing(false);
            }
            const delay = outcome.kind === 'retry' && attempt < RETRY_DELAYS.length ? RETRY_DELAYS[attempt] : HOUR;
            syncTimer.current = window.setTimeout(() => void runSync(outcome.kind === 'retry' ? attempt + 1 : 0), delay);
        },
        [sync],
    );
    useEffect(() => {
        const t = window.setTimeout(() => void runSync(), 1500);
        return () => {
            clearTimeout(t);
            clearTimeout(syncTimer.current);
        };
    }, [runSync]);

    const services: Services = useMemo(
        () => ({
            db,
            importer,
            sync,
            appVersion,
            pickFiles(module?: string) {
                defaultModule.current = module;
                fileInput.current?.click();
            },
            importSample: () => void sample().then((files) => importFiles(files)),
            requestSync: () => void runSync(),
            go: (r) => setStack((s) => (JSON.stringify(s[s.length - 1]) === JSON.stringify(r) ? s : [...s, r])),
            replace: (r) => setStack((s) => [...s.slice(0, -1), r]),
            back: () => setStack((s) => (s.length > 1 ? s.slice(0, -1) : s)),
        }),
        [db, importer, sync, appVersion, sample, importFiles, runSync],
    );

    // Drag and drop anywhere on the window.
    useEffect(() => {
        let depth = 0;
        const hasFiles = (e: DragEvent) => !!e.dataTransfer && [...e.dataTransfer.types].includes('Files');
        const enter = (e: DragEvent) => {
            if (!hasFiles(e)) return;
            e.preventDefault();
            depth++;
            setDragging(true);
        };
        const over = (e: DragEvent) => hasFiles(e) && e.preventDefault();
        const leave = () => {
            depth = Math.max(0, depth - 1);
            if (!depth) setDragging(false);
        };
        const drop = (e: DragEvent) => {
            if (!hasFiles(e)) return;
            e.preventDefault();
            depth = 0;
            setDragging(false);
            const current = stack[stack.length - 1];
            // Dropped on a module's screen, a PDF that matches no module goes to that one.
            void readFiles(e.dataTransfer!.files).then((files) => importFiles(files, current.name === 'module' ? current.code : undefined));
        };
        window.addEventListener('dragenter', enter);
        window.addEventListener('dragover', over);
        window.addEventListener('dragleave', leave);
        window.addEventListener('drop', drop);
        return () => {
            window.removeEventListener('dragenter', enter);
            window.removeEventListener('dragover', over);
            window.removeEventListener('dragleave', leave);
            window.removeEventListener('drop', drop);
        };
    }, [importFiles, stack]);

    let screen;
    switch (route.name) {
        case 'library':
            screen = <Library />;
            break;
        case 'module':
            screen = <ModuleScreen code={route.code} />;
            break;
        case 'setup':
            screen = <Setup code={route.code} packId={route.packId} />;
            break;
        case 'memorise':
            screen = <Memorise code={route.code} packId={route.packId} />;
            break;
        case 'quiz':
            screen = <Quiz key={route.session.seed} session={route.session} />;
            break;
        case 'notes':
            screen = <NotesViewer key={route.noteId} noteId={route.noteId} page={route.page} />;
            break;
        case 'reader':
            screen = <Reader key={`${route.noteId}:${route.page}`} noteId={route.noteId} page={route.page} />;
            break;
        case 'sync':
            screen = <SyncScreen makeRemote={makeRemote} running={syncing} />;
            break;
        case 'game':
            screen = <GameHost setup={route.setup} />;
            break;
        case 'player':
            screen = <PlayerScreen key={route.url} url={route.url} />;
            break;
        case 'progress':
            screen = <Progress code={route.code} />;
            break;
        case 'focus':
            screen = <FocusScreen />;
            break;
        case 'focusDashboard':
            screen = <FocusDashboard />;
            break;
    }

    return (
        <ServicesContext.Provider value={services}>
            <FocusProvider db={db}>
            {screen}
            <FocusDock onFocusScreen={route.name === 'focus'} />
            <input
                ref={fileInput}
                type="file"
                multiple
                hidden
                accept=".json,.pdf,application/json,application/pdf"
                onChange={(e) => {
                    const input = e.target as HTMLInputElement;
                    const into = defaultModule.current;
                    if (input.files?.length) void readFiles(input.files).then((files) => importFiles(files, into));
                    input.value = '';
                }}
            />
            {dragging ? (
                <div class="drop-overlay">
                    <Icon name="upload" size={48} />
                    <p>Drop packs or notes PDFs to import them</p>
                </div>
            ) : null}
            {importing > 0 && !decision ? (
                <div class="toast" role="status">
                    <span class="spinner" /> Importing…
                </div>
            ) : syncing && route.name !== 'sync' ? (
                <div class="toast subtle" role="status">
                    <span class="spinner" /> Syncing with Drive…
                </div>
            ) : null}
            {decision ? <DecisionDialog decision={decision} onDone={() => setDecision(null)} /> : null}
            {!decision && importing === 0 && reports.length ? <ReportDialog reports={reports} onClose={() => setReports([])} /> : null}
            </FocusProvider>
        </ServicesContext.Provider>
    );
}

function DecisionDialog({ decision, onDone }: { decision: Decision; onDone: () => void }) {
    const [choice, setChoice] = useState<string>(decision.kind === 'module' && decision.modules.length ? decision.modules[0].code : '__new');
    const [code, setCode] = useState('');
    const [name, setName] = useState('');
    if (decision.kind === 'replace') {
        const answer = (v: boolean) => {
            decision.answer(v);
            onDone();
        };
        return (
            <Dialog
                title={`Replace "${decision.title}"?`}
                onClose={() => answer(false)}
                actions={
                    <>
                        <button class="text-btn" onClick={() => answer(false)}>
                            Keep current
                        </button>
                        <button class="filled-btn" onClick={() => answer(true)}>
                            Replace anyway
                        </button>
                    </>
                }>
                <p>
                    {decision.isOlder
                        ? `The file is version ${decision.newVersion}, older than the imported ${decision.currentVersion}. Replace it anyway?`
                        : `Version ${decision.currentVersion} is already imported. Replace it anyway?`}{' '}
                    History is kept for questions whose IDs have not changed.
                </p>
            </Dialog>
        );
    }
    const answer = (v: ModuleChoice | null) => {
        decision.answer(v);
        onDone();
    };
    const isNew = choice === '__new';
    const ok = !isNew || code.trim().length > 0;
    return (
        <Dialog
            title={`Which module is "${decision.fileName}" for?`}
            onClose={() => answer(null)}
            actions={
                <>
                    <button class="text-btn" onClick={() => answer(null)}>
                        Cancel
                    </button>
                    <button
                        class="filled-btn"
                        disabled={!ok}
                        onClick={() => answer(isNew ? { code: code.trim().toUpperCase(), name: name.trim() || null } : { code: choice, name: null })}>
                        Add
                    </button>
                </>
            }>
            <p class="dim">The file name does not match a module, so pick one or create a new one.</p>
            <div class="choice-list">
                {decision.modules.map((m) => (
                    <label class={`choice ${choice === m.code ? 'on' : ''}`} key={m.code}>
                        <input type="radio" name="module" checked={choice === m.code} onChange={() => setChoice(m.code)} />
                        <span class="grow">{m.name ? `${m.code} · ${m.name}` : m.code}</span>
                    </label>
                ))}
                <label class={`choice ${isNew ? 'on' : ''}`}>
                    <input type="radio" name="module" checked={isNew} onChange={() => setChoice('__new')} />
                    <span class="grow">New module</span>
                </label>
            </div>
            {isNew ? (
                <div class="row">
                    <label class="field grow">
                        <span>Module code, e.g. EE5105</span>
                        <input value={code} onInput={(e) => setCode((e.target as HTMLInputElement).value)} autoFocus />
                    </label>
                    <label class="field grow">
                        <span>Module name (optional)</span>
                        <input value={name} onInput={(e) => setName((e.target as HTMLInputElement).value)} />
                    </label>
                </div>
            ) : null}
        </Dialog>
    );
}

function ReportDialog({ reports, onClose }: { reports: ImportReport[]; onClose: () => void }) {
    const allFailed = reports.every((r) => r.outcome.kind === 'failed');
    return (
        <Dialog
            title={allFailed ? 'Import failed' : 'Import'}
            wide
            onClose={onClose}
            actions={
                <button class="filled-btn" onClick={onClose} autoFocus>
                    OK
                </button>
            }>
            {reports.map((r, i) => {
                const o = r.outcome;
                return (
                    <div class="report" key={i}>
                        <h4>{r.fileName}</h4>
                        {o.kind === 'pack' ? (
                            <>
                                <p>
                                    {o.replacedVersion ? `Updated to version ${o.version}: ` : 'Imported '}
                                    {o.title} in {o.moduleCode}: {plural(o.questionCount, 'question', 'questions')}, {plural(o.topicCount, 'topic', 'topics')}
                                </p>
                                {o.warnings.length ? (
                                    <details open={o.warnings.length <= 3}>
                                        <summary class="amber">{plural(o.warnings.length, 'warning', 'warnings')}</summary>
                                        <ul>
                                            {o.warnings.map((w, k) => (
                                                <li key={k}>{w}</li>
                                            ))}
                                        </ul>
                                    </details>
                                ) : null}
                                {o.infos.length ? (
                                    <ul class="dim">
                                        {o.infos.map((w, k) => (
                                            <li key={k}>{w}</li>
                                        ))}
                                    </ul>
                                ) : null}
                            </>
                        ) : o.kind === 'notes' ? (
                            <p>
                                {o.replaced ? 'Notes replaced in' : 'Notes added to'} {o.moduleCode} ({o.title}, {plural(o.pageCount, 'page', 'pages')})
                            </p>
                        ) : o.kind === 'kept' ? (
                            <p class="dim">Kept version {o.version}</p>
                        ) : o.kind === 'failed' ? (
                            <ul class="error">
                                {o.messages.slice(0, 12).map((m, k) => (
                                    <li key={k}>{m}</li>
                                ))}
                                {o.messages.length > 12 ? <li>…and {o.messages.length - 12} more</li> : null}
                            </ul>
                        ) : (
                            <p class="dim">Not imported</p>
                        )}
                    </div>
                );
            })}
        </Dialog>
    );
}
