import type { ComponentChildren } from 'preact';
import { createContext } from 'preact';
import { useContext, useEffect, useMemo, useRef, useState } from 'preact/hooks';
import type { Db, FocusBlockRecord } from '../data/db.ts';
import {
    answerProbe,
    BREAK_IDEAS,
    DASH_DAYS,
    endBreak,
    endWork,
    FOCUS_SOUNDS,
    isPastBedtime,
    MAX_VOLUME,
    normalizeFocus,
    pause,
    PRESETS,
    PROBE_NAMES,
    remainingMs,
    resume,
    SOUND_NAMES,
    startBlock,
    startBreak,
    summarize,
    tick,
    workedMinutes,
    type FocusEvent,
    type FocusRun,
    type FocusSettings,
    type ProbeAnswer,
    type Share,
} from '../engine/focus.ts';
import { Dialog, Icon, TopBar, useDbQuery, useKeys, useServices } from './common.tsx';
import { chime, playNoise, stopNoise } from './sound.ts';

const SETTINGS_KEY = 'focusSettings';
const RUN_KEY = 'focusRun';
const PARKED_KEY = 'focusParked';

/** Where the last block left off ("Park it"). */
type Parked = { task: string; plan: string; note: string; at: number };

type TauriWindow = { setAlwaysOnTop(on: boolean): Promise<void>; requestUserAttention(kind: number | null): Promise<void> };
const tauriWindow = (): TauriWindow | null => {
    const t = (window as unknown as { __TAURI__?: { window?: { getCurrentWindow(): TauriWindow } } }).__TAURI__;
    try {
        return t?.window?.getCurrentWindow() ?? null;
    } catch {
        return null;
    }
};

type FocusApi = {
    settings: FocusSettings;
    run: FocusRun | null;
    parked: Parked | null;
    now: number;
    /** The last alert, shown as a banner until dismissed. */
    alert: FocusEvent | null;
    dismissAlert(): void;
    setSettings(change: Partial<FocusSettings>): void;
    start(task: string, plan: string): void;
    startNext(task: string, plan: string): void;
    pause(): void;
    resume(): void;
    finishWork(): void;
    review(finished: string | null, note: string): void;
    endBreak(): void;
    answerProbe(answer: ProbeAnswer): void;
    stop(): void;
};

const FocusContext = createContext<FocusApi | null>(null);
export const useFocus = () => useContext(FocusContext)!;

/**
 * Keeps the focus session going whatever screen is open: the run is saved in settings (so it survives a restart), moved
 * on every second, and its sounds, alerts and window behaviour follow it.
 */
export function FocusProvider({ db, children }: { db: Db; children: ComponentChildren }) {
    const [settings, setSettingsState] = useState<FocusSettings>(normalizeFocus(null));
    const [run, setRunState] = useState<FocusRun | null>(null);
    const [parked, setParked] = useState<Parked | null>(null);
    const [now, setNow] = useState(Date.now());
    const [alert, setAlert] = useState<FocusEvent | null>(null);
    const [loaded, setLoaded] = useState(false);
    const runRef = useRef<FocusRun | null>(null);
    const settingsRef = useRef(settings);
    settingsRef.current = settings;

    const setRun = (r: FocusRun | null) => {
        runRef.current = r;
        setRunState(r);
        void db.setSetting(RUN_KEY, r, false);
    };

    useEffect(() => {
        void Promise.all([db.getSetting<Partial<FocusSettings>>(SETTINGS_KEY), db.getSetting<FocusRun | null>(RUN_KEY), db.getSetting<Parked | null>(PARKED_KEY)]).then(
            ([s, r, p]) => {
                setSettingsState(normalizeFocus(s));
                runRef.current = r ?? null;
                setRunState(r ?? null);
                setParked(p ?? null);
                setLoaded(true);
            },
        );
    }, [db]);

    // The clock.
    useEffect(() => {
        if (!loaded) return;
        const id = setInterval(() => {
            const t = Date.now();
            setNow(t);
            const current = runRef.current;
            if (!current) return;
            const { run: next, events } = tick(current, settingsRef.current, t);
            if (!events.length) return;
            setRun(next);
            const shown = events.find((e) => e !== 'probe') ?? events[0];
            setAlert(shown);
            chime(events.length === 1 && (events[0] === 'probe' || events[0] === 'wrap-up'));
            if (events.includes('work-done') || events.includes('break-done')) void tauriWindow()?.requestUserAttention(2).catch(() => {});
        }, 1000);
        return () => clearInterval(id);
    }, [loaded]);

    // Sound and always-on-top follow the run.
    const working = !!run && run.phase === 'work' && run.pausedAt === null;
    useEffect(() => {
        if (working && run) playNoise(run.sound, settings.volume);
        else stopNoise();
    }, [working, run?.sound, settings.volume]);
    useEffect(() => {
        void tauriWindow()?.setAlwaysOnTop(working && settings.alwaysOnTop).catch(() => {});
    }, [working, settings.alwaysOnTop]);
    useEffect(() => () => stopNoise(), []);

    const save = async (r: FocusRun, at: number, finished: string | null, note: string) => {
        const block: FocusBlockRecord = {
            startedAt: r.blockStartedAt,
            endedAt: Math.min(at, r.phaseEndsAt),
            plannedMinutes: r.plannedMinutes,
            workedMinutes: workedMinutes(r, at),
            task: r.task,
            plan: r.plan,
            finished,
            parkNote: note.trim() || null,
            sound: r.sound,
            experiment: r.experiment,
            probesOnTask: r.probesOnTask,
            probesOffTask: r.probesOffTask,
            probesPhone: r.probesPhone,
        };
        await db.saveFocusBlock(block);
    };

    const api = useMemo<FocusApi>(
        () => ({
            settings,
            run,
            parked,
            now,
            alert,
            dismissAlert: () => setAlert(null),
            setSettings: (change) => {
                const next = normalizeFocus({ ...settingsRef.current, ...change });
                setSettingsState(next);
                void db.setSetting(SETTINGS_KEY, next, false);
            },
            start: (task, plan) => {
                setAlert(null);
                setRun(startBlock(settingsRef.current, task, plan, Date.now(), Math.random, (runRef.current?.block ?? 0) + 1));
            },
            startNext: (task, plan) => {
                setAlert(null);
                setRun(startBlock(settingsRef.current, task, plan, Date.now(), Math.random, (runRef.current?.block ?? 0) + 1));
            },
            pause: () => runRef.current && setRun(pause(runRef.current, Date.now())),
            resume: () => runRef.current && setRun(resume(runRef.current, Date.now())),
            finishWork: () => {
                const r = runRef.current;
                if (r?.phase === 'work') setRun(endWork(r, Date.now()));
            },
            review: (finished, note) => {
                const r = runRef.current;
                if (!r) return;
                const t = Date.now();
                setAlert(null);
                void save(r, t, finished, note);
                if (note.trim()) {
                    const p = { task: r.task, plan: r.plan, note: note.trim(), at: t };
                    setParked(p);
                    void db.setSetting(PARKED_KEY, p, false);
                }
                setRun(startBreak(r, t));
            },
            endBreak: () => {
                const r = runRef.current;
                if (r?.phase === 'break') setRun(endBreak(r));
            },
            answerProbe: (answer) => {
                const r = runRef.current;
                if (r?.probePending) setRun(answerProbe(r, answer));
                setAlert((a) => (a === 'probe' ? null : a));
            },
            stop: () => {
                const r = runRef.current;
                const t = Date.now();
                if (r && r.phase === 'work' && workedMinutes(r, t) >= 1) void save(endWork(r, t), t, null, '');
                setAlert(null);
                setRun(null);
            },
        }),
        [settings, run, parked, now, alert],
    );
    return <FocusContext.Provider value={api}>{children}</FocusContext.Provider>;
}

export function countdown(ms: number): string {
    const s = Math.ceil(ms / 1000);
    return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

const ALERT_TEXT: Record<FocusEvent, string> = {
    'work-done': 'Block done. Note where you got to, then take your break.',
    'wrap-up': 'A couple of minutes left: start wrapping up.',
    probe: 'Where was your attention just now?',
    'break-done': 'Break over. Start the next block when you are back.',
};

/** A small pill on every other screen while a session runs, and the check-in question when one is due. */
export function FocusDock({ onFocusScreen }: { onFocusScreen: boolean }) {
    const f = useFocus();
    const s = useServices();
    const run = f.run;
    if (!run) return null;
    const label =
        run.phase === 'work' ? (run.pausedAt !== null ? 'Paused' : 'Focus') : run.phase === 'break' ? 'Break' : run.phase === 'review' ? 'Block done' : 'Ready';
    const timed = run.phase === 'work' || run.phase === 'break';
    return (
        <>
            {!onFocusScreen ? (
                <button class={`focus-dock ${run.phase}`} onClick={() => s.go({ name: 'focus' })} title="Open the focus timer">
                    <Icon name="hourglass" size={18} />
                    <span>{label}</span>
                    {timed ? <span class="num">{countdown(remainingMs(run, Math.max(f.now, Date.now())))}</span> : null}
                </button>
            ) : null}
            {run.probePending ? <ProbeCard floating={!onFocusScreen} /> : null}
            {f.alert && f.alert !== 'probe' && !onFocusScreen ? (
                <div class="toast focus-alert" role="status">
                    {ALERT_TEXT[f.alert]}
                    <button class="text-btn small" onClick={() => (f.dismissAlert(), s.go({ name: 'focus' }))}>
                        Open
                    </button>
                    <button class="icon-btn" aria-label="Dismiss" onClick={f.dismissAlert}>
                        <Icon name="close" size={16} />
                    </button>
                </div>
            ) : null}
        </>
    );
}

function ProbeCard({ floating }: { floating?: boolean }) {
    const f = useFocus();
    return (
        <div class={`card probe-card ${floating ? 'floating' : ''}`} role="alertdialog" aria-label="Attention check-in">
            <strong>Where was your attention just now?</strong>
            <p class="dim small">Answer honestly: it only counts for your own dashboard.</p>
            <div class="row wrap">
                {(Object.keys(PROBE_NAMES) as ProbeAnswer[]).map((a) => (
                    <button key={a} class="tonal-btn" onClick={() => f.answerProbe(a)}>
                        {PROBE_NAMES[a]}
                    </button>
                ))}
            </div>
        </div>
    );
}

// ---------------------------------------------------------------------------------------------
// The Focus screen

const BEDTIMES = [22 * 60, 22 * 60 + 30, 23 * 60, 23 * 60 + 30];
const clock = (m: number) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`;

export function FocusScreen() {
    const s = useServices();
    const f = useFocus();
    useKeys((e) => {
        if (e.key === 'Escape') s.back();
    }, []);
    const run = f.run;
    return (
        <div class="screen">
            <TopBar title="Focus" onBack={s.back}>
                <button class="text-btn" onClick={() => s.go({ name: 'focusDashboard' })}>
                    <Icon name="chart" /> Dashboard
                </button>
            </TopBar>
            <main class="content narrow focus-screen">
                {!run ? <Setup /> : run.phase === 'work' ? <Working run={run} /> : run.phase === 'review' ? <Review run={run} /> : run.phase === 'break' ? <Break run={run} /> : <Ready run={run} />}
            </main>
        </div>
    );
}

function Switch({ title, hint, on, onChange }: { title: string; hint: string; on: boolean; onChange: (on: boolean) => void }) {
    return (
        <label class="switch-row">
            <span class="grow">
                <strong>{title}</strong>
                <span class="dim small block">{hint}</span>
            </span>
            <input type="checkbox" role="switch" checked={on} onChange={(e) => onChange((e.target as HTMLInputElement).checked)} />
        </label>
    );
}

function Setup() {
    const f = useFocus();
    const st = f.settings;
    const [task, setTask] = useState('');
    const [plan, setPlan] = useState('');
    const [askBedtime, setAskBedtime] = useState(false);
    const start = () => {
        if (!task.trim()) return;
        const d = new Date();
        if (isPastBedtime(st.bedtimeMinutes, d.getHours(), d.getMinutes())) setAskBedtime(true);
        else f.start(task, plan);
    };
    return (
        <>
            {f.parked ? (
                <div class="card parked">
                    <span class="dim small">Where you left off{f.parked.task ? `: ${f.parked.task}` : ''}</span>
                    <p>{f.parked.note}</p>
                    <button
                        class="text-btn small"
                        onClick={() => {
                            setTask(f.parked!.task);
                            setPlan(f.parked!.plan);
                        }}>
                        Pick up from here
                    </button>
                </div>
            ) : null}
            <label class="field">
                <span>What will you work on?</span>
                <input value={task} placeholder="e.g. Redo the Laplace transform examples" onInput={(e) => setTask((e.target as HTMLInputElement).value)} onKeyDown={(e) => e.key === 'Enter' && start()} />
            </label>
            <label class="field">
                <span>If I get distracted, then I will…</span>
                <input
                    value={plan}
                    placeholder="e.g. If I want my phone, then I will write the thought down and carry on"
                    onInput={(e) => setPlan((e.target as HTMLInputElement).value)}
                    onKeyDown={(e) => e.key === 'Enter' && start()}
                />
            </label>
            <p class="dim small">An if-then plan made in advance makes it easier to get back on track.</p>
            <div class="start-row">
                <span />
                <button class="filled-btn big" disabled={!task.trim()} onClick={start}>
                    Start {st.workMinutes} minutes
                </button>
            </div>

            <h3 class="section-title">Block length</h3>
            <div class="chips">
                {PRESETS.map(([w, b]) => (
                    <button key={w} class={`chip ${st.workMinutes === w && st.breakMinutes === b ? 'on' : ''}`} onClick={() => f.setSettings({ workMinutes: w, breakMinutes: b })}>
                        {w} / {b} min
                    </button>
                ))}
            </div>
            <p class="dim small">Work, then a fixed break. Fixed breaks work better than stopping when you feel tired.</p>

            <h3 class="section-title">Background sound</h3>
            <div class="chips">
                {FOCUS_SOUNDS.map((k) => (
                    <button key={k} class={`chip ${st.sound === k ? 'on' : ''}`} onClick={() => f.setSettings({ sound: k })}>
                        {SOUND_NAMES[k]}
                    </button>
                ))}
            </div>
            {st.sound !== 'silence' || st.soundExperiment ? (
                <label class="row">
                    <span>Volume</span>
                    <input
                        type="range"
                        class="count-slider grow"
                        min={0}
                        max={MAX_VOLUME}
                        step={0.01}
                        value={st.volume}
                        onInput={(e) => f.setSettings({ volume: Number((e.target as HTMLInputElement).value) })}
                    />
                </label>
            ) : null}
            <p class="dim small">
                Silence suits reading best for most people. Noise can help to cover a noisy room. Try the experiment to see which works for you.
            </p>
            <Switch
                title="Sound experiment"
                hint="Each block gets silence or your chosen noise at random (brown noise if you chose silence). The dashboard compares the two."
                on={st.soundExperiment}
                onChange={(v) => f.setSettings({ soundExperiment: v })}
            />

            <h3 class="section-title">During a block</h3>
            <Switch title="Attention check-ins" hint="Twice a block, at random, asks where your attention was." on={st.probes} onChange={(v) => f.setSettings({ probes: v })} />
            <Switch
                title="Keep StudyPack on top"
                hint="The window stays above other windows while you work, so the timer and your task stay in view."
                on={st.alwaysOnTop}
                onChange={(v) => f.setSettings({ alwaysOnTop: v })}
            />
            <Switch
                title="Bedtime cut-off"
                hint="After this time, starting a block asks first. Sleep does more for memory than late study."
                on={st.bedtimeMinutes !== null}
                onChange={(v) => f.setSettings({ bedtimeMinutes: v ? 23 * 60 : null })}
            />
            {st.bedtimeMinutes !== null ? (
                <div class="chips">
                    {BEDTIMES.map((m) => (
                        <button key={m} class={`chip ${st.bedtimeMinutes === m ? 'on' : ''}`} onClick={() => f.setSettings({ bedtimeMinutes: m })}>
                            {clock(m)}
                        </button>
                    ))}
                </div>
            ) : null}
            <p class="dim small">Windows' Focus Assist (Do Not Disturb) can't be switched from here: turn it on from the taskbar if you want it.</p>
            {askBedtime ? (
                <Dialog
                    title="It's past your bedtime"
                    onClose={() => setAskBedtime(false)}
                    actions={
                        <>
                            <button
                                class="text-btn"
                                onClick={() => {
                                    setAskBedtime(false);
                                    f.start(task, plan);
                                }}>
                                Start anyway
                            </button>
                            <button class="filled-btn" onClick={() => setAskBedtime(false)}>
                                Go to bed
                            </button>
                        </>
                    }>
                    <p>Sleep is when today's learning gets stored. A block now will probably cost you more tomorrow than it gains tonight.</p>
                </Dialog>
            ) : null}
        </>
    );
}

function Working({ run }: { run: FocusRun }) {
    const f = useFocus();
    const paused = run.pausedAt !== null;
    return (
        <div class="focus-center">
            <p class="dim">Block {run.block}</p>
            <div class="focus-clock num">{countdown(remainingMs(run, Math.max(f.now, Date.now())))}</div>
            {paused ? <p class="amber">Paused</p> : null}
            <h2>{run.task}</h2>
            {run.plan ? <p class="dim">Your plan: {run.plan}</p> : null}
            {run.sound !== 'silence' ? <p class="dim small">{SOUND_NAMES[run.sound]}</p> : null}
            {run.probePending ? <ProbeCard /> : null}
            <div class="row">
                {paused ? (
                    <button class="filled-btn" onClick={f.resume}>
                        <Icon name="play" /> Resume
                    </button>
                ) : (
                    <button class="tonal-btn" onClick={f.pause}>
                        <Icon name="pause" /> Pause
                    </button>
                )}
                <button class="tonal-btn" onClick={f.finishWork}>
                    Finish block
                </button>
            </div>
            <button class="text-btn" onClick={f.stop}>
                End session
            </button>
        </div>
    );
}

function Review({ run }: { run: FocusRun }) {
    const f = useFocus();
    const [finished, setFinished] = useState<string | null>(null);
    const [note, setNote] = useState('');
    return (
        <>
            <h2 class="screen-heading">Block done</h2>
            <p>Did you finish: {run.task}?</p>
            <div class="chips">
                {(['yes', 'partly', 'no'] as const).map((v) => (
                    <button key={v} class={`chip ${finished === v ? 'on' : ''}`} onClick={() => setFinished(v)}>
                        {v === 'yes' ? 'Yes' : v === 'partly' ? 'Partly' : 'No'}
                    </button>
                ))}
            </div>
            <label class="field">
                <span>Park it: where to pick up next time</span>
                <textarea rows={3} value={note} placeholder="e.g. Next: example 4, check the sign on the second term" onInput={(e) => setNote((e.target as HTMLTextAreaElement).value)} />
            </label>
            <p class="dim small">Writing down the next step lets your mind let go of it during the break.</p>
            <div class="start-row">
                <button class="text-btn" onClick={f.stop}>
                    End session
                </button>
                <button class="filled-btn big" onClick={() => f.review(finished, note)}>
                    Start {run.breakMinutes} minute break
                </button>
            </div>
        </>
    );
}

function Break({ run }: { run: FocusRun }) {
    const f = useFocus();
    return (
        <div class="focus-center">
            <p class="dim">Break</p>
            <div class="focus-clock num">{countdown(remainingMs(run, Math.max(f.now, Date.now())))}</div>
            <h2>{BREAK_IDEAS[(run.block - 1) % BREAK_IDEAS.length]}</h2>
            <p>Stand up and move. Leave the phone where it is.</p>
            <button class="tonal-btn" onClick={f.endBreak}>
                Skip the rest of the break
            </button>
            <button class="text-btn" onClick={f.stop}>
                End session
            </button>
        </div>
    );
}

function Ready({ run }: { run: FocusRun }) {
    const f = useFocus();
    const [task, setTask] = useState(run.task);
    const [plan, setPlan] = useState(run.plan);
    return (
        <>
            <h2 class="screen-heading">Break over</h2>
            <label class="field">
                <span>What will you work on?</span>
                <input value={task} onInput={(e) => setTask((e.target as HTMLInputElement).value)} />
            </label>
            <label class="field">
                <span>If I get distracted, then I will…</span>
                <input value={plan} onInput={(e) => setPlan((e.target as HTMLInputElement).value)} />
            </label>
            <div class="start-row">
                <button class="text-btn" onClick={f.stop}>
                    Done for now
                </button>
                <button class="filled-btn big" disabled={!task.trim()} onClick={() => f.startNext(task, plan)}>
                    Start block {run.block + 1}
                </button>
            </div>
        </>
    );
}

// ---------------------------------------------------------------------------------------------
// The focus dashboard

const DAY = 86_400_000;
const localDay = (t: number) => {
    const d = new Date(t);
    return Math.floor((Date.UTC(d.getFullYear(), d.getMonth(), d.getDate())) / DAY);
};

function Stat({ label, value }: { label: string; value: Share }) {
    return (
        <div class="topic-row">
            <span class="grow">{label}</span>
            <span class="bar">
                <span style={{ width: `${value.percent}%` }} />
            </span>
            <span class="num wide">
                {value.hits} / {value.total} · {value.percent}%
            </span>
        </div>
    );
}

const MIN_BLOCKS_PER_ARM = 8;

export function FocusDashboard() {
    const s = useServices();
    useKeys((e) => {
        if (e.key === 'Escape') s.back();
    }, []);
    const data = useDbQuery(async (db) => {
        const since = Date.now() - 60 * DAY;
        const [blocks, answers] = await Promise.all([db.focusBlocks(), db.answers()]);
        return { blocks: blocks.filter((b) => b.startedAt >= since), answers: answers.filter((a) => a.answeredAt >= since) };
    }, []);
    if (!data) return <div class="screen" />;
    const today = localDay(Date.now());
    const sum = summarize(data.blocks, data.answers, today, localDay);
    const most = Math.max(30, ...sum.minutesByDay);
    const days = sum.minutesByDay.map((m, i) => {
        const d = new Date(Date.now() - (DASH_DAYS - 1 - i) * DAY);
        return { m, name: d.toLocaleDateString(undefined, { weekday: 'short' }) };
    });
    const fewest = sum.experiment.length ? Math.min(...sum.experiment.map((a) => a.blocks)) : 0;
    return (
        <div class="screen">
            <TopBar title="Focus dashboard" onBack={s.back} />
            <main class="content narrow focus-dashboard">
                <h3 class="section-title">Last 7 days</h3>
                <p class="big-line">
                    {Math.floor(sum.totalMinutes / 60)} h {sum.totalMinutes % 60} min focused · {sum.blocks} blocks
                </p>
                <div class="day-bars">
                    {days.map((d, i) => (
                        <div class="day-bar" key={i} title={`${d.name}: ${d.m} minutes`}>
                            <div class="day-fill-wrap">
                                <div class={`day-fill ${d.m ? '' : 'empty'}`} style={{ height: `${Math.max(2, (d.m / most) * 100)}%` }} />
                            </div>
                            <span class="small dim">{d.name}</span>
                        </div>
                    ))}
                </div>
                {sum.finished.total ? (
                    <div class="card topic-table">
                        <Stat label="Blocks where you finished the task" value={sum.finished} />
                    </div>
                ) : null}
                <h3 class="section-title">Attention</h3>
                {sum.onTask.total ? (
                    <>
                        <div class="card topic-table">
                            <Stat label="On task at check-ins" value={sum.onTask} />
                        </div>
                        <p class="dim">
                            Drifted off {sum.zonedOut} times · on the phone {sum.phone} times
                        </p>
                    </>
                ) : (
                    <p class="dim">No check-ins answered yet. Turn on attention check-ins on the Focus screen.</p>
                )}
                <h3 class="section-title">Sound experiment</h3>
                {sum.experiment.length ? (
                    <>
                        {sum.experiment.map((arm) => (
                            <div class="card topic-table" key={arm.sound}>
                                <strong>
                                    {SOUND_NAMES[arm.sound]} · {arm.blocks} blocks · {arm.minutes} min
                                </strong>
                                {arm.onTask.total ? <Stat label="On task at check-ins" value={arm.onTask} /> : null}
                                {arm.finished.total ? <Stat label="Finished the task" value={arm.finished} /> : null}
                                {arm.answers.total ? <Stat label="Questions right during these blocks" value={arm.answers} /> : null}
                            </div>
                        ))}
                        <p class="dim small">
                            {sum.experiment.length < 2 || fewest < MIN_BLOCKS_PER_ARM
                                ? `Keep going: about ${MIN_BLOCKS_PER_ARM} blocks of each before the difference means much.`
                                : 'A small difference is probably chance. Pick the one that is clearly better, or the one you prefer if they are close.'}
                        </p>
                    </>
                ) : (
                    <p class="dim">Turn on the sound experiment on the Focus screen to compare silence with noise.</p>
                )}
            </main>
        </div>
    );
}
