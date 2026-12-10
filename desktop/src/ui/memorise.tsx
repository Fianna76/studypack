import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import type { Db, PackRecord } from '../data/db.ts';
import {
    clampSettings,
    DEFAULT_MEMORISE_SETTINGS,
    MEMORISE_KIND_NAMES,
    MEMORISE_KINDS,
    MEMORISE_LIMITS,
    frameOfItem,
    memoriseFrames,
    nextItem,
    previousItem,
    rearrange,
    totalMs,
    type MemoriseFrame,
    type MemoriseItem,
    type MemoriseKind,
    type MemoriseSettings,
} from '../engine/memorise.ts';
import { buildSession, memorisationPool, memoriseKey, seededRandom, type StudyHistory } from '../engine/study.ts';
import { Icon, MathText, plural, TopBar, useDbQuery, useKeys, useServices } from './common.tsx';
import { DiagramSvg } from './diagram.tsx';

const SETTINGS_KEY = 'memoriseSettings';

type Entry = { packId: string; item: MemoriseItem };
/** Where a run was left: its items in order, and the item and showing on screen. */
type Resume = { keys: string[]; position: number; repeat: number; kindsOff?: MemoriseKind[]; topicsOff?: string[]; shuffle?: boolean };
/** A run put on hold while its setup is open: its items in order, and the item and showing it was on. */
type Held = { run: Entry[]; position: number; repeat: number };
type Data = { packs: PackRecord[]; history: Record<string, StudyHistory>; moduleName: string | null; settings: MemoriseSettings; resume: Resume | null };
const resumeKey = (code: string, packId?: string) => `memoriseResume:${code}/${packId ?? '*'}`;

async function readData(db: Db, code: string, packId?: string): Promise<Data> {
    const [packs, history, modules, settings, resume] = await Promise.all([
        db.packs(),
        db.history(),
        db.modules(),
        db.getSetting<Partial<MemoriseSettings> | null>(SETTINGS_KEY),
        db.getSetting<Resume | null>(resumeKey(code, packId)),
    ]);
    return {
        packs: packs.filter((p) => p.info.moduleCode === code && (!packId || p.info.id === packId)).sort((a, b) => a.info.title.localeCompare(b.info.title)),
        history,
        moduleName: modules.find((m) => m.code === code)?.name ?? null,
        settings: clampSettings(settings ?? {}),
        resume: resume ?? null,
    };
}

const STEP_MS = 500;
const seconds = (ms: number) => `${(ms / 1000).toFixed(1)} s`;

/**
 * The memorisation helper: plays a pack's `memorise` items as rapid cards (cue, then cue with answer, then a pause), each
 * shown a set number of times, then offers a quiz on just those items.
 */
export function Memorise({ code, packId }: { code: string; packId?: string }) {
    const s = useServices();
    const data = useDbQuery((db) => readData(db, code, packId), [code, packId]);
    const [settings, setSettingsState] = useState<MemoriseSettings | null>(null);
    const [kindsOff, setKindsOff] = useState<Set<MemoriseKind>>(new Set());
    const [topicsOff, setTopicsOff] = useState<Set<string>>(new Set());
    const [shuffle, setShuffle] = useState(false);
    const [stage, setStage] = useState<'setup' | 'playing' | 'done'>('setup');
    const [frames, setFrames] = useState<MemoriseFrame<Entry>[]>([]);
    const [index, setIndex] = useState(0);
    const [paused, setPaused] = useState(false);
    /** The items being played, in play order (fixed when the run starts; the rest can be reshuffled). */
    const [run, setRun] = useState<Entry[]>([]);
    const [goTo, setGoTo] = useState<string | null>(null);
    /** Set while setup is open over a run that is still going: its choices change that run. */
    const [held, setHeld] = useState<Held | null>(null);
    /** Whether the run playing was shuffled. */
    const runShuffle = useRef(false);
    const timer = useRef<number | undefined>(undefined);
    const savedAt = useRef<string | null>(null);
    const resumed = useRef(false);

    useEffect(() => {
        if (data && !settings) setSettingsState(data.settings);
    }, [data]);

    const all: Entry[] = useMemo(() => (data ? data.packs.flatMap((p) => (p.memorise ?? []).map((item) => ({ packId: p.info.id, item }))) : []), [data]);
    const selected = useMemo(() => {
        const chosen = all.filter((e) => !kindsOff.has(e.item.kind) && !topicsOff.has(e.item.topicId));
        if (!shuffle) return chosen;
        const a = [...chosen];
        for (let i = a.length - 1; i > 0; i--) {
            const k = Math.floor(Math.random() * (i + 1));
            [a[i], a[k]] = [a[k], a[i]];
        }
        return a;
    }, [all, kindsOff, topicsOff, shuffle]);
    const questions = useMemo(() => (data ? data.packs.flatMap((p) => p.questions) : []), [data]);
    const quizKeys = useMemo(() => new Set(questions.filter((q) => q.memoriseId).map((q) => memoriseKey(q.packId, q.memoriseId!))), [questions]);
    const playing = stage === 'setup' ? selected : run;
    const quizCount = playing.filter((e) => quizKeys.has(memoriseKey(e.packId, e.item.id))).length;

    // Coming back to a run left part-way: the same items, paused on the same item and showing.
    useEffect(() => {
        if (!data || resumed.current) return;
        resumed.current = true;
        const r = data.resume;
        if (!r) return;
        const byKey = new Map(all.map((e) => [memoriseKey(e.packId, e.item.id), e]));
        const items = r.keys.map((k) => byKey.get(k)).filter((e): e is Entry => !!e);
        if (!items.length || items.length !== r.keys.length) return void s.db.setSetting(resumeKey(code, packId), null, false);
        const f = memoriseFrames(items, (e) => e.item, data.settings);
        const at = frameOfItem(f, Math.min(r.position, items.length - 1), r.repeat);
        setRun(items);
        setFrames(f);
        setIndex(Math.max(0, at));
        setPaused(true);
        setKindsOff(new Set(r.kindsOff ?? []));
        setTopicsOff(new Set(r.topicsOff ?? []));
        setShuffle(!!r.shuffle);
        runShuffle.current = !!r.shuffle;
        setStage('playing');
    }, [data, all]);

    // Remembers the item and showing on screen, so leaving and coming back carries on from there.
    useEffect(() => {
        const frame = frames[index];
        if (stage !== 'playing' || !frame) return;
        const value: Resume = {
            keys: run.map((e) => memoriseKey(e.packId, e.item.id)),
            position: frame.position,
            repeat: frame.repeat,
            kindsOff: [...kindsOff],
            topicsOff: [...topicsOff],
            shuffle: runShuffle.current,
        };
        const json = JSON.stringify(value);
        if (json === savedAt.current) return;
        savedAt.current = json;
        void s.db.setSetting(resumeKey(code, packId), value, false);
    }, [stage, index, frames, run]);
    const clearProgress = () => {
        savedAt.current = null;
        void s.db.setSetting(resumeKey(code, packId), null, false);
    };
    const finish = () => {
        clearProgress();
        setStage('done');
    };

    // Playback: one timer per card.
    useEffect(() => {
        window.clearTimeout(timer.current);
        if (stage !== 'playing' || paused) return;
        const frame = frames[index];
        if (!frame) return;
        timer.current = window.setTimeout(() => {
            if (index + 1 >= frames.length) finish();
            else setIndex(index + 1);
        }, frame.durationMs);
        return () => window.clearTimeout(timer.current);
    }, [stage, paused, index, frames]);

    const updateSettings = (change: Partial<MemoriseSettings>) => {
        if (!settings) return;
        const next = clampSettings({ ...settings, ...change });
        setSettingsState(next);
        void s.db.setSetting(SETTINGS_KEY, next, false);
    };
    const start = () => {
        const items = stage === 'done' && run.length ? run : selected;
        if (!settings || !items.length) return;
        setHeld(null);
        runShuffle.current = shuffle;
        setRun(items);
        setFrames(memoriseFrames(items, (e) => e.item, settings));
        setIndex(0);
        setPaused(false);
        setStage('playing');
    };
    /** Pauses the run and opens its setup, so the choices and timing can change without losing the place. */
    const openSettings = () => {
        const frame = frames[index];
        if (stage !== 'playing' || !frame) return;
        setHeld({ run, position: frame.position, repeat: frame.repeat });
        setPaused(true);
        setGoTo(null);
        setStage('setup');
    };
    /**
     * Back to the run on hold with the choices now in setup: dropped items leave it, newly chosen ones join the end,
     * new timing applies, and it carries on from the same item (or the next one still chosen).
     */
    const resumeRun = (playNow = true) => {
        if (!held) return start();
        if (!settings) return;
        const packOrder = new Map(all.map((e, i) => [e, i]));
        const rest =
            shuffle === runShuffle.current
                ? (r: Entry[]) => r
                : shuffle
                  ? (r: Entry[]) => {
                        const a = [...r];
                        for (let i = a.length - 1; i > 0; i--) {
                            const k = Math.floor(Math.random() * (i + 1));
                            [a[i], a[k]] = [a[k], a[i]];
                        }
                        return a;
                    }
                  : (r: Entry[]) => [...r].sort((a, b) => (packOrder.get(a) ?? 0) - (packOrder.get(b) ?? 0));
        const next = rearrange(held.run, held.position, selected, rest);
        if (!next) return;
        const f = memoriseFrames(next.order, (e) => e.item, settings);
        const sameItem = next.order[next.position] === held.run[held.position];
        const repeat = sameItem || settings.cycle ? Math.max(1, Math.min(held.repeat, settings.repeats)) : 1;
        runShuffle.current = shuffle;
        setHeld(null);
        setRun(next.order);
        setFrames(f);
        setIndex(Math.max(0, frameOfItem(f, next.position, repeat)));
        setPaused(!playNow);
        setStage('playing');
    };
    const jumpTo = (to: number) => {
        if (to < 0) finish();
        else setIndex(to);
    };
    /** On to the next item, skipping this one's remaining showings. */
    const jumpNext = () => jumpTo(nextItem(frames, index));
    const jumpPrevious = () => setIndex(previousItem(frames, index));
    /** Straight to item `n` (from 1): its first showing, or this round's when the set cycles. */
    const goToItem = (n: number) => {
        const at = frameOfItem(frames, Math.max(0, Math.min(n - 1, run.length - 1)), settings?.cycle ? frames[index].repeat : 1);
        if (at >= 0) setIndex(at);
        setGoTo(null);
    };
    /** Shuffles the items still to come, keeping where you are. */
    const shuffleRest = () => {
        const frame = frames[index];
        if (!frame || !settings) return;
        const rest = run.slice(frame.position + 1);
        for (let i = rest.length - 1; i > 0; i--) {
            const k = Math.floor(Math.random() * (i + 1));
            [rest[i], rest[k]] = [rest[k], rest[i]];
        }
        const order = [...run.slice(0, frame.position + 1), ...rest];
        const f = memoriseFrames(order, (e) => e.item, settings);
        setRun(order);
        setFrames(f);
        setIndex(Math.max(0, frameOfItem(f, frame.position, frame.repeat)));
    };
    const quiz = () => {
        if (!data) return;
        const keys = new Set(playing.map((e) => memoriseKey(e.packId, e.item.id)).filter((k) => quizKeys.has(k)));
        const pool = memorisationPool(questions, keys);
        if (!pool.length) return;
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        const asked = buildSession(pool, 'everything', data.history, seededRandom(seed));
        const topicNames: Record<string, string> = {};
        for (const p of data.packs) for (const t of p.topics) topicNames[t.id] ??= t.name;
        s.replace({
            name: 'quiz',
            session: { moduleCode: code, title: `${title}: memorisation`, packIds: data.packs.map((p) => p.info.id), asked, examMode: false, mode: 'memorise', seed, topicNames },
        });
    };
    // Leaving mid-run keeps the place (the back arrow); Stop ends the run. Back from the settings of a run on hold
    // returns to the run (paused), with the changes made.
    const back = () => (stage === 'setup' && held && selected.length ? resumeRun(false) : s.back());

    useKeys((e) => {
        if (e.key === 'Escape') back();
        else if (stage === 'setup' && e.key === 'Enter') (held ? resumeRun : start)();
        else if (stage === 'playing' && e.key === ' ') setPaused(!paused);
        else if (stage === 'playing' && e.key === 'ArrowRight') jumpNext();
        else if (stage === 'playing' && e.key === 'ArrowLeft') jumpPrevious();
        else if (stage === 'done' && e.key === 'Enter') (quizCount ? quiz : start)();
        else return;
        e.preventDefault();
    }, [stage, paused, index, frames, selected, run, settings, quizCount, held, shuffle, kindsOff, topicsOff]);

    if (!data || !settings) return <div class="screen" />;
    const title = packId && data.packs[0] ? data.packs[0].info.title : data.moduleName ? `${code} · ${data.moduleName}` : code;
    const kinds = MEMORISE_KINDS.map((k) => ({ kind: k, n: all.filter((e) => e.item.kind === k).length })).filter((k) => k.n > 0);
    const topicNames = new Map<string, string>();
    for (const p of data.packs) for (const t of p.topics) if (all.some((e) => e.item.topicId === t.id)) topicNames.set(t.id, t.name);
    const toggle = <T,>(set: Set<T>, value: T, apply: (next: Set<T>) => void) => {
        const next = new Set(set);
        if (next.has(value)) next.delete(value);
        else next.add(value);
        apply(next);
    };

    if (stage === 'playing') {
        const frame = frames[index];
        const count = run.length;
        const position = frame.position + 1;
        return (
            <div class="screen">
                <TopBar title="Memorise" onBack={back}>
                    <button class="icon-btn" onClick={openSettings} aria-label="Change settings" title="Change settings">
                        <Icon name="tune" />
                    </button>
                </TopBar>
                <div class="memorise-progress" style={{ width: `${((index + 1) / frames.length) * 100}%` }} />
                <main class="content narrow memorise-stage" onClick={() => setPaused(!paused)} title={paused ? 'Play (Space)' : 'Pause (Space)'}>
                    <p class="dim small">
                        {goTo === null ? (
                            <button
                                class="text-btn small"
                                onClick={(e) => {
                                    e.stopPropagation();
                                    setGoTo(String(position));
                                }}
                                title="Go to an item"
                            >
                                Item {position} of {count}
                            </button>
                        ) : (
                            <form
                                class="memorise-goto"
                                onClick={(e) => e.stopPropagation()}
                                onSubmit={(e) => {
                                    e.preventDefault();
                                    const n = parseInt(goTo, 10);
                                    if (n >= 1 && n <= count) goToItem(n);
                                }}
                            >
                                <label>
                                    Go to item{' '}
                                    <input
                                        type="number"
                                        min={1}
                                        max={count}
                                        value={goTo}
                                        autoFocus
                                        aria-label={`Item number, 1 to ${count}`}
                                        onInput={(e) => setGoTo((e.target as HTMLInputElement).value)}
                                        onKeyDown={(e) => e.key === 'Escape' && setGoTo(null)}
                                    />{' '}
                                    of {count}
                                </label>{' '}
                                <button class="text-btn small" type="submit">
                                    Go
                                </button>
                            </form>
                        )}
                        {' '}· showing {frame.repeat} of {settings.repeats}
                        {paused ? ' · paused' : ''}
                    </p>
                    <Card key={index} frame={frame} paused={paused} />
                </main>
                <footer class="memorise-controls">
                    <button class="icon-btn" onClick={shuffleRest} disabled={frame.position >= run.length - 2} aria-label="Shuffle the items still to come" title="Shuffle the items still to come">
                        <Icon name="shuffle" />
                    </button>
                    <button class="icon-btn" onClick={jumpPrevious} aria-label="Previous item" title="Previous item (←)">
                        <Icon name="prev" />
                    </button>
                    <button class="filled-btn round" onClick={() => setPaused(!paused)} aria-label={paused ? 'Play' : 'Pause'} title="Play or pause (Space)">
                        <Icon name={paused ? 'play' : 'pause'} />
                    </button>
                    <button class="icon-btn" onClick={jumpNext} aria-label="Next item" title="Next item (→)">
                        <Icon name="next" />
                    </button>
                    <button class="icon-btn" onClick={() => { setHeld(null); finish(); }} aria-label="Stop" title="Stop">
                        <Icon name="close" />
                    </button>
                </footer>
            </div>
        );
    }

    if (stage === 'done') {
        return (
            <div class="screen">
                <TopBar title="Memorise" onBack={s.back} />
                <main class="content narrow center-block">
                    <h2 class="screen-heading">Done</h2>
                    <p class="dim">{quizCount ? 'Test yourself now, or play the set again.' : 'These items have no quiz questions.'}</p>
                    <div class="stack">
                        {quizCount ? (
                            <button class="filled-btn" onClick={quiz}>
                                <Icon name="quiz" /> Quiz me on {quizCount === 1 ? 'this' : 'these'} ({plural(quizCount, 'item', 'items')})
                            </button>
                        ) : null}
                        <button class="tonal-btn" onClick={start}>
                            Play again
                        </button>
                        <button class="text-btn" onClick={() => { clearProgress(); setHeld(null); setStage('setup'); }}>
                            Change what to memorise
                        </button>
                    </div>
                </main>
            </div>
        );
    }

    const stepper = (label: string, value: string, minus: () => void, plus: () => void) => (
        <div class="stepper-row">
            <span class="grow">{label}</span>
            <button class="icon-btn" onClick={minus} aria-label={`Less: ${label}`}>
                <Icon name="minus" />
            </button>
            <span class="stepper-value">{value}</span>
            <button class="icon-btn" onClick={plus} aria-label={`More: ${label}`}>
                <Icon name="plus" />
            </button>
        </div>
    );
    const minutes = (totalMs(memoriseFrames(selected, (e) => e.item, settings)) / 60000).toFixed(1);
    return (
        <div class="screen">
            <TopBar title="Memorise" onBack={back} />
            <main class="content narrow">
                <h2 class="screen-heading">
                    <MathText text={title} />
                </h2>
                {held ? (
                    <p class="dim memorise-on-hold">
                        Changes apply to the run you were on. It carries on from item {held.position + 1} of {held.run.length}, or the next one still chosen.
                    </p>
                ) : null}
                {!all.length ? (
                    <p class="dim">This pack has nothing to memorise yet.</p>
                ) : (
                    <>
                        <h3 class="section-title">What to memorise</h3>
                        <div class="chips">
                            {kinds.map(({ kind, n }) => {
                                const on = !kindsOff.has(kind);
                                return (
                                    <button class={`chip ${on ? 'on' : ''}`} aria-pressed={on} key={kind} onClick={() => toggle(kindsOff, kind, setKindsOff)}>
                                        {on ? <Icon name="check" size={16} /> : null}
                                        {MEMORISE_KIND_NAMES[kind]} ({n})
                                    </button>
                                );
                            })}
                        </div>
                        {topicNames.size > 1 ? (
                            <>
                                <h3 class="section-title">Topics</h3>
                                <div class="chips">
                                    {[...topicNames].map(([id, name]) => {
                                        const on = !topicsOff.has(id);
                                        return (
                                            <button class={`chip ${on ? 'on' : ''}`} aria-pressed={on} key={id} onClick={() => toggle(topicsOff, id, setTopicsOff)}>
                                                {on ? <Icon name="check" size={16} /> : null}
                                                {name}
                                            </button>
                                        );
                                    })}
                                </div>
                            </>
                        ) : null}
                        <h3 class="section-title">Timing</h3>
                        {stepper('Prompt shown for', seconds(settings.cueMs), () => updateSettings({ cueMs: settings.cueMs - STEP_MS }), () => updateSettings({ cueMs: settings.cueMs + STEP_MS }))}
                        {stepper('Answer shown for', seconds(settings.revealMs), () => updateSettings({ revealMs: settings.revealMs - STEP_MS }), () => updateSettings({ revealMs: settings.revealMs + STEP_MS }))}
                        {stepper('Pause after', seconds(settings.pauseMs), () => updateSettings({ pauseMs: settings.pauseMs - STEP_MS }), () => updateSettings({ pauseMs: settings.pauseMs + STEP_MS }))}
                        {stepper('Times each is shown', String(settings.repeats), () => updateSettings({ repeats: settings.repeats - 1 }), () => updateSettings({ repeats: settings.repeats + 1 }))}
                        <label class="switch-row">
                            <span class="grow">
                                <strong>Cycle through the set</strong>
                                <span class="dim small block">
                                    {settings.cycle ? 'A B C, A B C: the whole set, round after round.' : 'A A A, B B B: each item repeated before the next.'}
                                </span>
                            </span>
                            <input type="checkbox" role="switch" checked={settings.cycle} onChange={(e) => updateSettings({ cycle: (e.target as HTMLInputElement).checked })} />
                        </label>
                        <label class="switch-row">
                            <span class="grow">
                                <strong>Shuffle</strong>
                            </span>
                            <input type="checkbox" role="switch" checked={shuffle} onChange={(e) => setShuffle((e.target as HTMLInputElement).checked)} />
                        </label>
                        <p class="dim">
                            {plural(selected.length, 'item', 'items')}, about {minutes} min
                        </p>
                        <div class="row">
                            {held ? (
                                <>
                                    <button class="filled-btn" disabled={!selected.length} onClick={() => resumeRun()} title="Carry on (Enter)">
                                        <Icon name="play" /> Carry on
                                    </button>
                                    <button class="tonal-btn" disabled={!selected.length} onClick={start}>
                                        Start over with these settings
                                    </button>
                                </>
                            ) : (
                                <button class="filled-btn" disabled={!selected.length} onClick={start} title="Start (Enter)">
                                    <Icon name="play" /> Start
                                </button>
                            )}
                            {quizCount ? (
                                <button class="text-btn" onClick={quiz}>
                                    Skip to the quiz
                                </button>
                            ) : null}
                        </div>
                        <p class="dim small">
                            Defaults: {seconds(DEFAULT_MEMORISE_SETTINGS.cueMs)} prompt, {seconds(DEFAULT_MEMORISE_SETTINGS.revealMs)} answer,{' '}
                            {seconds(DEFAULT_MEMORISE_SETTINGS.pauseMs)} pause, {DEFAULT_MEMORISE_SETTINGS.repeats} times (from{' '}
                            {MEMORISE_LIMITS.repeats[0]} to {MEMORISE_LIMITS.repeats[1]}).
                        </p>
                    </>
                )}
            </main>
        </div>
    );
}

/**
 * One card: the cue; a sequence's steps one at a time; then the cue with its answer; then a blank pause.
 * While paused, the card also explains the item: on the answer or the blank pause it shows the answer with the item's
 * explanation; on the prompt (or a step) the answer stays hidden until "Show the answer" is pressed.
 */
function Card({ frame, paused }: { frame: MemoriseFrame<Entry>; paused: boolean }) {
    const item = frame.entry.item;
    const [peek, setPeek] = useState(false);
    const hidden = frame.phase === 'cue' || frame.phase === 'step';
    const explaining = paused && (!hidden || peek);
    const phase = explaining ? 'reveal' : frame.phase;
    if (phase === 'pause') return <div class="memorise-card" aria-live="polite" />;
    const revealed = phase === 'reveal';
    const diagram = revealed ? (item.revealDiagram ?? item.cueDiagram) : phase === 'cue' ? item.cueDiagram : undefined;
    return (
        <div class="memorise-card" aria-live="polite">
            <p class="memorise-kind">{MEMORISE_KIND_NAMES[item.kind]}</p>
            <div class={revealed || phase === 'step' ? 'memorise-cue small' : 'memorise-cue'}>
                <MathText text={item.cue} />
            </div>
            {phase === 'step' ? (
                <>
                    <p class="dim small">
                        Step {frame.step + 1} of {item.steps.length}
                    </p>
                    <div class="memorise-reveal">
                        <MathText text={item.steps[frame.step]} />
                    </div>
                </>
            ) : null}
            {revealed && item.kind === 'sequence' ? (
                <ol class="memorise-steps">
                    {item.steps.map((step, i) => (
                        <li key={i}>
                            <MathText text={step} />
                        </li>
                    ))}
                </ol>
            ) : null}
            {revealed && item.reveal ? (
                <div class="memorise-reveal">
                    <MathText text={item.reveal} />
                </div>
            ) : null}
            {diagram ? <DiagramSvg diagram={diagram} class="memorise-diagram" /> : null}
            {revealed && item.note ? (
                <p class="memorise-note">
                    <MathText text={item.note} />
                </p>
            ) : null}
            {explaining && item.explain ? (
                <section class="memorise-explain" aria-label="Explanation" onClick={(e) => e.stopPropagation()}>
                    <p class="memorise-explain-title">Explanation</p>
                    {item.explain.split(/\n\s*\n/).map((para, i) => (
                        <p key={i}>
                            <MathText text={para.trim()} />
                        </p>
                    ))}
                </section>
            ) : null}
            {paused && hidden && !peek ? (
                <button
                    class="text-btn small"
                    onClick={(e) => {
                        e.stopPropagation();
                        setPeek(true);
                    }}
                >
                    {item.explain ? 'Show the answer and explanation' : 'Show the answer'}
                </button>
            ) : null}
        </div>
    );
}
