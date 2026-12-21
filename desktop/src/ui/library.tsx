import { useState } from 'preact/hooks';
import type { Db, NoteRecord, PackRecord, SessionRecord } from '../data/db.ts';
import { isMarkedForRevision, percentOf, studyKey } from '../engine/study.ts';
import { Confirm, Dialog, EmptyState, Icon, MathText, plural, TopBar, useDbQuery, useKeys, useServices } from './common.tsx';
import { relayUrl } from './game.tsx';

/** "Join a game": a room code (online, through the relay) or a host's address on the same Wi-Fi, played in the app. */
function JoinDialog({ onClose }: { onClose: () => void }) {
    const s = useServices();
    const relay = useDbQuery((db) => relayUrl(db), []);
    const [value, setValue] = useState('');
    const v = value.trim();
    const isCode = /^[A-Za-z0-9]{4,8}$/.test(v);
    const url = isCode && relay ? `${relay}/r/${v.toUpperCase()}` : /[.:]/.test(v) ? (/^https?:\/\//.test(v) ? v : `http://${v}`) : null;
    return (
        <Dialog
            title="Join a game"
            onClose={onClose}
            actions={
                <>
                    <button class="text-btn" onClick={onClose}>
                        Cancel
                    </button>
                    <button
                        class="filled-btn"
                        disabled={!url}
                        onClick={() => {
                            onClose();
                            s.go({ name: 'player', url: url! });
                        }}>
                        Join
                    </button>
                </>
            }>
            <p class="dim">Enter the room code from the host's screen, or the address it shows for the same Wi-Fi. The game opens here in the app.</p>
            <label class="field">
                <span>Room code or address</span>
                <input value={value} onInput={(e) => setValue((e.target as HTMLInputElement).value)} placeholder="K7Q2M" autoFocus spellcheck={false} />
            </label>
            {isCode && relay === null ? <p class="error small">Room codes need an online relay: set its address in a game's lobby first.</p> : null}
        </Dialog>
    );
}

type ModuleSummary = { code: string; name: string | null; packs: PackRecord[]; notes: NoteRecord[]; questions: number; lastPercent: number | null };

async function readModules(db: Db): Promise<ModuleSummary[]> {
    const [modules, packs, notes, sessions] = await Promise.all([db.modules(), db.packs(), db.notes(), db.sessions()]);
    return modules
        .map((m) => {
            const p = packs.filter((x) => x.info.moduleCode === m.code);
            const last = sessions.filter((s) => s.moduleCode === m.code && s.answered > 0).sort((a, b) => b.endedAt - a.endedAt)[0];
            return {
                code: m.code,
                name: m.name,
                packs: p,
                notes: notes.filter((n) => n.moduleCode === m.code),
                questions: p.reduce((a, x) => a + x.questions.length, 0),
                lastPercent: last ? percentOf(last.correct, last.answered) : null,
            };
        })
        .filter((m) => m.packs.length || m.notes.length)
        .sort((a, b) => a.code.localeCompare(b.code, undefined, { sensitivity: 'base' }));
}

function deleteBody(m: { code: string; packs: unknown[]; notes: unknown[] }) {
    const parts = [m.packs.length ? plural(m.packs.length, 'question pack', 'question packs') : null, m.notes.length ? plural(m.notes.length, 'notes PDF', 'notes PDFs') : null].filter(Boolean);
    return parts.length
        ? `This removes ${parts.join(' and ')}, with your answer history and quiz scores for them. The original files are not touched.`
        : 'This removes the module and your quiz scores for it.';
}

export function Library() {
    const s = useServices();
    const modules = useDbQuery(readModules);
    const [deleting, setDeleting] = useState<ModuleSummary | null>(null);
    const [joining, setJoining] = useState(false);
    useKeys((e) => {
        if (e.key === 'i' || e.key === 'o') {
            e.preventDefault();
            s.pickFiles();
        } else if (e.key === 'f') {
            e.preventDefault();
            s.go({ name: 'focus' });
        }
    }, []);
    return (
        <div class="screen">
            <TopBar title="StudyPack">
                <button class="text-btn" onClick={() => setJoining(true)} title="Join someone's group game">
                    <Icon name="group" /> Join a game
                </button>
                <button class="text-btn" onClick={() => s.go({ name: 'focus' })} title="Focus timer (F)">
                    <Icon name="hourglass" /> Focus
                </button>
                <button class="text-btn" onClick={() => s.go({ name: 'sync' })} title="Drive sync">
                    <Icon name="sync" /> Drive sync
                </button>
                <button class="filled-btn" onClick={() => s.pickFiles()} title="Import packs or notes PDFs (I)">
                    <Icon name="upload" /> Import
                </button>
            </TopBar>
            <main class="content">
                {modules === undefined ? null : modules.length === 0 ? (
                    <EmptyState title="No modules yet" body="Import a .studypack.json question pack or a notes PDF, or drop them on this window. Drive sync can bring them in by itself.">
                        <div class="row">
                            <button class="filled-btn" onClick={() => s.pickFiles()}>
                                <Icon name="upload" /> Import
                            </button>
                            <button class="tonal-btn" onClick={s.importSample}>
                                Load sample pack
                            </button>
                        </div>
                    </EmptyState>
                ) : (
                    <div class="grid">
                        {modules.map((m) => (
                            <article class="card module-card" key={m.code} tabIndex={0} onClick={() => s.go({ name: 'module', code: m.code })} onKeyDown={(e) => e.key === 'Enter' && s.go({ name: 'module', code: m.code })}>
                                <div class="card-head">
                                    <div>
                                        <h2>{m.code}</h2>
                                        {m.name ? <p class="dim">{m.name}</p> : null}
                                    </div>
                                    <button
                                        class="icon-btn"
                                        aria-label={`Delete ${m.code}`}
                                        title="Delete module"
                                        onClick={(e) => {
                                            e.stopPropagation();
                                            setDeleting(m);
                                        }}>
                                        <Icon name="delete" />
                                    </button>
                                </div>
                                <p class="meta">
                                    {[m.packs.length ? plural(m.packs.length, 'pack', 'packs') : null, m.notes.length ? plural(m.notes.length, 'notes PDF', 'notes PDFs') : null, m.questions ? plural(m.questions, 'question', 'questions') : null]
                                        .filter(Boolean)
                                        .join(' · ')}
                                </p>
                                {m.lastPercent !== null ? <span class="badge">Last score {m.lastPercent}%</span> : null}
                            </article>
                        ))}
                    </div>
                )}
            </main>
            <p class="footer-hint">Drop .studypack.json files or PDFs anywhere on the window to import them.</p>
            {joining ? <JoinDialog onClose={() => setJoining(false)} /> : null}
            {deleting ? (
                <Confirm
                    title={`Delete ${deleting.code}?`}
                    body={deleteBody(deleting)}
                    confirm="Delete"
                    danger
                    onCancel={() => setDeleting(null)}
                    onConfirm={() => {
                        void s.db.deleteModule(deleting.code);
                        setDeleting(null);
                    }}
                />
            ) : null}
        </div>
    );
}

// ---------------------------------------------------------------------------------------------

type ModuleView = {
    code: string;
    name: string | null;
    packs: (PackRecord & { best: number | null; last: number | null; marked: number })[];
    notes: NoteRecord[];
};

async function readModule(db: Db, code: string): Promise<ModuleView | null> {
    const [modules, packs, notes, sessions, history] = await Promise.all([db.modules(), db.packs(), db.notes(), db.sessions(), db.history()]);
    const m = modules.find((x) => x.code === code);
    if (!m) return null;
    const scored = (id: string) => sessions.filter((s: SessionRecord) => s.packIds.includes(id) && s.answered > 0).sort((a, b) => b.endedAt - a.endedAt);
    return {
        code,
        name: m.name,
        packs: packs
            .filter((p) => p.info.moduleCode === code)
            .sort((a, b) => a.info.title.localeCompare(b.info.title))
            .map((p) => {
                const list = scored(p.info.id);
                return {
                    ...p,
                    best: list.length ? Math.max(...list.map((s) => percentOf(s.correct, s.answered))) : null,
                    last: list.length ? percentOf(list[0].correct, list[0].answered) : null,
                    marked: p.questions.filter((q) => isMarkedForRevision(history[studyKey(q)])).length,
                };
            }),
        notes: notes.filter((n) => n.moduleCode === code).sort((a, b) => a.title.localeCompare(b.title)),
    };
}

export function ModuleScreen({ code }: { code: string }) {
    const s = useServices();
    const view = useDbQuery((db) => readModule(db, code), [code]);
    const [confirm, setConfirm] = useState<{ title: string; body: string; run: () => void } | null>(null);
    useKeys((e) => {
        if (e.key === 'Escape' || e.key === 'Backspace') s.back();
        else if (e.key === 'q' && view?.packs.length) s.go({ name: 'setup', code });
        else if (e.key === 'p' && view?.packs.length) s.go({ name: 'progress', code });
        else if (e.key === 'i') s.pickFiles(code);
    }, [view]);
    if (view === undefined) return <div class="screen" />;
    if (view === null) {
        // Deleted (here or by another window): back to the library.
        queueMicrotask(() => s.back());
        return <div class="screen" />;
    }
    return (
        <div class="screen">
            <TopBar title={view.name ? `${view.code} · ${view.name}` : view.code} onBack={s.back}>
                <button class="text-btn" onClick={() => s.pickFiles(code)} title="Import into this module (I)">
                    <Icon name="upload" /> Import here
                </button>
                {view.packs.length ? (
                    <button class="text-btn" onClick={() => s.go({ name: 'progress', code })} title="Mastery, reviews due and how sure you were (P)">
                        <Icon name="chart" /> Progress
                    </button>
                ) : null}
                {view.packs.length ? (
                    <button class="filled-btn" onClick={() => s.go({ name: 'setup', code })} title="Quiz all packs (Q)">
                        <Icon name="quiz" /> {view.packs.length > 1 ? 'Quiz all packs' : 'Quiz'}
                    </button>
                ) : null}
                <button
                    class="icon-btn"
                    title="Delete module"
                    aria-label="Delete module"
                    onClick={() => setConfirm({ title: `Delete ${code}?`, body: deleteBody(view), run: () => void s.db.deleteModule(code).then(s.back) })}>
                    <Icon name="delete" />
                </button>
            </TopBar>
            <main class="content two-col">
                <section>
                    <h3 class="section-title">Notes</h3>
                    {view.notes.length === 0 ? <p class="dim">No notes yet. Import the module's overview PDF to read it here.</p> : null}
                    {view.notes.map((n) => (
                        <div class="card list-item" key={n.id}>
                            <div class="grow">
                                <h4>{n.title}</h4>
                                <p class="meta">
                                    {plural(n.pageCount, 'page', 'pages')}
                                    {n.lastPage > 0 ? ` · on page ${n.lastPage + 1}` : ''}
                                </p>
                            </div>
                            <button class="tonal-btn" onClick={() => s.go({ name: 'notes', noteId: n.id })}>
                                <Icon name="book" /> Open
                            </button>
                            <button class="tonal-btn" onClick={() => s.go({ name: 'reader', noteId: n.id })}>
                                <Icon name="bolt" /> Speed read
                            </button>
                            <button
                                class="icon-btn"
                                title="Delete notes"
                                aria-label={`Delete ${n.title}`}
                                onClick={() => setConfirm({ title: `Delete ${n.title}?`, body: 'This removes the PDF from StudyPack. The original file is not touched.', run: () => void s.db.deleteNote(n.id) })}>
                                <Icon name="delete" />
                            </button>
                        </div>
                    ))}
                </section>
                <section>
                    <h3 class="section-title">Question packs</h3>
                    {view.packs.length === 0 ? <p class="dim">No question packs yet. Import a .studypack.json file for this module.</p> : null}
                    {view.packs.map((p) => (
                        <div class="card list-item" key={p.info.id}>
                            <div class="grow">
                                <h4>
                                    <MathText text={p.info.title} />
                                </h4>
                                <p class="meta">
                                    {plural(p.questions.length, 'question', 'questions')} · v{p.info.version}
                                    {p.last !== null ? ` · last ${p.last}%` : ''}
                                    {p.best !== null ? ` · best ${p.best}%` : ''}
                                </p>
                                {p.marked ? <p class="meta amber">{p.marked} marked for revision</p> : null}
                                {p.info.description ? <p class="dim small">{p.info.description}</p> : null}
                            </div>
                            {p.memorise?.length ? (
                                <button
                                    class="tonal-btn"
                                    onClick={() => s.go({ name: 'memorise', code, packId: p.info.id })}
                                    title={`Memorise: ${plural(p.memorise.length, 'item', 'items')}, then a quiz on them`}>
                                    <Icon name="bolt" /> Memorise
                                </button>
                            ) : null}
                            <button class="tonal-btn" onClick={() => s.go({ name: 'setup', code, packId: p.info.id })}>
                                <Icon name="quiz" /> Quiz
                            </button>
                            <button
                                class="icon-btn"
                                title="Delete pack"
                                aria-label={`Delete ${p.info.title}`}
                                onClick={() =>
                                    setConfirm({
                                        title: `Delete ${p.info.title}?`,
                                        body: 'This removes the pack, your answer history for it and the quiz scores that were only about it. The original file is not touched.',
                                        run: () => void s.db.deletePack(p.info.id),
                                    })
                                }>
                                <Icon name="delete" />
                            </button>
                        </div>
                    ))}
                </section>
            </main>
            {confirm ? (
                <Confirm
                    title={confirm.title}
                    body={confirm.body}
                    confirm="Delete"
                    danger
                    onCancel={() => setConfirm(null)}
                    onConfirm={() => {
                        confirm.run();
                        setConfirm(null);
                    }}
                />
            ) : null}
        </div>
    );
}
