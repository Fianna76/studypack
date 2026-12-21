// The focus timer's rules and the focus dashboard's sums: a port of the Android app's FocusModels.kt and
// FocusStats.kt. Pure functions over plain objects, so they can be tested without a window.

export type FocusSound = 'silence' | 'brown' | 'pink' | 'white';
export const FOCUS_SOUNDS: FocusSound[] = ['silence', 'brown', 'pink', 'white'];
export const SOUND_NAMES: Record<FocusSound, string> = {
    silence: 'Silence',
    brown: 'Brown noise',
    pink: 'Pink noise',
    white: 'White noise',
};

/**
 * Blocks have fixed breaks (25/5 by default), a wrap-up warning, optional attention check-ins, a bedtime after which
 * starting asks first, and background sound (silence by default). With `soundExperiment`, each block gets silence or
 * `sound` at random, so the dashboard can show which goes better.
 */
export type FocusSettings = {
    workMinutes: number;
    breakMinutes: number;
    wrapUpMinutes: number;
    probes: boolean;
    probesPerBlock: number;
    /** Minutes after midnight, or null for none. */
    bedtimeMinutes: number | null;
    sound: FocusSound;
    soundExperiment: boolean;
    /** 0 to MAX_VOLUME. */
    volume: number;
    /** Keep the window on top of others during work. */
    alwaysOnTop: boolean;
};

export const MAX_VOLUME = 0.6;
export const PRESETS: [number, number][] = [
    [25, 5],
    [12, 3],
    [50, 10],
];

export const DEFAULT_FOCUS: FocusSettings = {
    workMinutes: 25,
    breakMinutes: 5,
    wrapUpMinutes: 2,
    probes: true,
    probesPerBlock: 2,
    bedtimeMinutes: 23 * 60,
    sound: 'silence',
    soundExperiment: false,
    volume: 0.25,
    alwaysOnTop: false,
};

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));

export function normalizeFocus(s: Partial<FocusSettings> | null | undefined): FocusSettings {
    const v = { ...DEFAULT_FOCUS, ...(s ?? {}) };
    return {
        ...v,
        workMinutes: clamp(Math.round(v.workMinutes), 5, 120),
        breakMinutes: clamp(Math.round(v.breakMinutes), 1, 60),
        wrapUpMinutes: clamp(Math.round(v.wrapUpMinutes), 0, 10),
        probesPerBlock: clamp(Math.round(v.probesPerBlock), 1, 3),
        bedtimeMinutes: v.bedtimeMinutes === null ? null : clamp(Math.round(v.bedtimeMinutes), 0, 24 * 60 - 1),
        sound: FOCUS_SOUNDS.includes(v.sound) ? v.sound : 'silence',
        volume: clamp(v.volume, 0, MAX_VOLUME),
    };
}

/** WORK: counting down. REVIEW: "did you finish?" and the park-it note. BREAK: move about. READY: start the next block. */
export type FocusPhase = 'work' | 'review' | 'break' | 'ready';
export type ProbeAnswer = 'on-task' | 'zoned-out' | 'phone';
export const PROBE_NAMES: Record<ProbeAnswer, string> = { 'on-task': 'On the task', 'zoned-out': 'Drifted off', phone: 'On my phone' };

export type FocusRun = {
    task: string;
    plan: string;
    phase: FocusPhase;
    /** When the phase ends (for a paused phase: when it would end if resumed now, see remainingMs). */
    phaseEndsAt: number;
    pausedAt: number | null;
    block: number;
    blockStartedAt: number;
    plannedMinutes: number;
    breakMinutes: number;
    sound: FocusSound;
    experiment: boolean;
    probeTimes: number[];
    probePending: boolean;
    probesOnTask: number;
    probesOffTask: number;
    probesPhone: number;
    pausedMs: number;
    wrapUpShown: boolean;
};

export const MINUTE = 60_000;

export function remainingMs(run: FocusRun, now: number): number {
    const end = run.pausedAt !== null ? run.phaseEndsAt + (now - run.pausedAt) : run.phaseEndsAt;
    return Math.max(0, end - now);
}

/** Random times at least 3 minutes from the block's edges and 3 minutes apart (fewer if the block is short). */
export function probeTimes(start: number, length: number, count: number, rand: () => number): number[] {
    const margin = 3 * MINUTE;
    const usable = length - 2 * margin;
    if (usable <= 0) return [];
    const slots = Math.min(count, Math.max(1, Math.floor(usable / margin)));
    const width = usable / slots;
    return Array.from({ length: slots }, (_, i) => Math.floor(start + margin + i * width + rand() * (width - 1)));
}

export function startBlock(
    settings: FocusSettings,
    task: string,
    plan: string,
    now: number,
    rand: () => number,
    block = 1,
): FocusRun {
    const s = normalizeFocus(settings);
    let sound = s.sound;
    if (s.soundExperiment) {
        // Silence against the chosen sound (brown noise if silence was chosen), half the blocks each.
        const other: FocusSound = s.sound === 'silence' ? 'brown' : s.sound;
        sound = rand() < 0.5 ? 'silence' : other;
    }
    const length = s.workMinutes * MINUTE;
    return {
        task: task.trim(),
        plan: plan.trim(),
        phase: 'work',
        phaseEndsAt: now + length,
        pausedAt: null,
        block,
        blockStartedAt: now,
        plannedMinutes: s.workMinutes,
        breakMinutes: s.breakMinutes,
        sound,
        experiment: s.soundExperiment,
        probeTimes: s.probes ? probeTimes(now, length, s.probesPerBlock, rand) : [],
        probePending: false,
        probesOnTask: 0,
        probesOffTask: 0,
        probesPhone: 0,
        pausedMs: 0,
        wrapUpShown: false,
    };
}

export function pause(run: FocusRun, now: number): FocusRun {
    return run.pausedAt !== null || run.phase !== 'work' ? run : { ...run, pausedAt: now };
}

export function resume(run: FocusRun, now: number): FocusRun {
    if (run.pausedAt === null) return run;
    const paused = now - run.pausedAt;
    return {
        ...run,
        pausedAt: null,
        phaseEndsAt: run.phaseEndsAt + paused,
        pausedMs: run.pausedMs + paused,
        probeTimes: run.probeTimes.map((t) => t + paused),
    };
}

/** Minutes worked in the block so far, pauses left out. */
export function workedMinutes(run: FocusRun, now: number): number {
    const end = run.phase === 'work' ? now : Math.min(now, run.phaseEndsAt);
    const pausedNow = run.pausedAt !== null ? now - run.pausedAt : 0;
    return Math.floor(Math.max(0, end - run.blockStartedAt - run.pausedMs - pausedNow) / MINUTE);
}

export function endWork(run: FocusRun, now: number): FocusRun {
    const r = resume(run, now);
    return { ...r, phase: 'review', phaseEndsAt: Math.min(now, r.phaseEndsAt), probeTimes: [], probePending: false };
}

export function startBreak(run: FocusRun, now: number): FocusRun {
    return { ...run, phase: 'break', phaseEndsAt: now + run.breakMinutes * MINUTE, pausedAt: null };
}

export function endBreak(run: FocusRun): FocusRun {
    return { ...run, phase: 'ready' };
}

export function answerProbe(run: FocusRun, answer: ProbeAnswer): FocusRun {
    if (answer === 'on-task') return { ...run, probesOnTask: run.probesOnTask + 1, probePending: false };
    if (answer === 'zoned-out') return { ...run, probesOffTask: run.probesOffTask + 1, probePending: false };
    return { ...run, probesPhone: run.probesPhone + 1, probePending: false };
}

/** What happened since the run was last looked at. */
export type FocusEvent = 'work-done' | 'wrap-up' | 'probe' | 'break-done';

/** Moves the run on to `now`: ends work or the break when time is up, and raises a due probe or wrap-up warning. */
export function tick(run: FocusRun, settings: FocusSettings, now: number): { run: FocusRun; events: FocusEvent[] } {
    const events: FocusEvent[] = [];
    let r = run;
    if (r.phase === 'work' && r.pausedAt === null) {
        if (now >= r.phaseEndsAt) {
            r = endWork(r, r.phaseEndsAt);
            events.push('work-done');
        } else {
            const due = r.probeTimes.filter((t) => t <= now);
            if (due.length) {
                r = { ...r, probeTimes: r.probeTimes.filter((t) => t > now), probePending: true };
                events.push('probe');
            }
            const wrap = settings.wrapUpMinutes * MINUTE;
            if (!r.wrapUpShown && wrap > 0 && r.phaseEndsAt - now <= wrap && r.plannedMinutes * MINUTE > 2 * wrap) {
                r = { ...r, wrapUpShown: true };
                events.push('wrap-up');
            }
        }
    } else if (r.phase === 'break' && now >= r.phaseEndsAt) {
        r = endBreak(r);
        events.push('break-done');
    }
    return { run: r, events };
}

/** After `bedtimeMinutes` (and before 5 am). */
export function isPastBedtime(bedtimeMinutes: number | null, hour: number, minute: number): boolean {
    if (bedtimeMinutes === null) return false;
    const m = hour * 60 + minute;
    return m >= bedtimeMinutes || m < 5 * 60;
}

export const BREAK_IDEAS = [
    'Walk around the room, or down the stairs and back',
    'Ten slow squats, then shake out your arms',
    'Fill your water glass and drink it standing',
    'Stretch: reach up, then touch your toes',
    'Look out a window at something far away',
    'Step outside for a minute of fresh air',
];

// ---------------------------------------------------------------------------------------------
// Dashboard

export type Share = { hits: number; total: number; percent: number };
export const share = (hits: number, total: number): Share => ({ hits, total, percent: total ? Math.round((hits * 100) / total) : 0 });

export type BlockRow = {
    startedAt: number;
    endedAt: number;
    workedMinutes: number;
    finished: string | null;
    sound: string;
    experiment: boolean;
    probesOnTask: number;
    probesOffTask: number;
    probesPhone: number;
};
export type AnswerRow = { answeredAt: number; correct: boolean };
export type SoundArm = { sound: FocusSound; blocks: number; minutes: number; onTask: Share; finished: Share; answers: Share };
export type FocusSummary = {
    minutesByDay: number[];
    totalMinutes: number;
    blocks: number;
    finished: Share;
    onTask: Share;
    zonedOut: number;
    phone: number;
    experiment: SoundArm[];
};

export const DASH_DAYS = 7;

const onTaskOf = (blocks: BlockRow[]) =>
    share(
        blocks.reduce((a, b) => a + b.probesOnTask, 0),
        blocks.reduce((a, b) => a + b.probesOnTask + b.probesOffTask + b.probesPhone, 0),
    );
const finishedOf = (blocks: BlockRow[]) => {
    const said = blocks.filter((b) => b.finished !== null);
    return share(said.filter((b) => b.finished === 'yes').length, said.length);
};

/** `dayOf` gives a time's day number (local days); `today` is today's. The experiment uses every block passed in. */
export function summarize(blocks: BlockRow[], answers: AnswerRow[], today: number, dayOf: (t: number) => number): FocusSummary {
    const first = today - DASH_DAYS + 1;
    const recent = blocks.filter((b) => dayOf(b.startedAt) >= first);
    const minutes = Array(DASH_DAYS).fill(0);
    for (const b of recent) minutes[clamp(dayOf(b.startedAt) - first, 0, DASH_DAYS - 1)] += b.workedMinutes;
    return {
        minutesByDay: minutes,
        totalMinutes: minutes.reduce((a, m) => a + m, 0),
        blocks: recent.length,
        finished: finishedOf(recent),
        onTask: onTaskOf(recent),
        zonedOut: recent.reduce((a, b) => a + b.probesOffTask, 0),
        phone: recent.reduce((a, b) => a + b.probesPhone, 0),
        experiment: experiment(blocks, answers),
    };
}

export function experiment(blocks: BlockRow[], answers: AnswerRow[]): SoundArm[] {
    const trial = blocks.filter((b) => b.experiment);
    return FOCUS_SOUNDS.map((sound) => {
        const arm = trial.filter((b) => b.sound === sound);
        if (!arm.length) return null;
        const during = answers.filter((a) => arm.some((b) => a.answeredAt >= b.startedAt && a.answeredAt <= b.endedAt));
        return {
            sound,
            blocks: arm.length,
            minutes: arm.reduce((a, b) => a + b.workedMinutes, 0),
            onTask: onTaskOf(arm),
            finished: finishedOf(arm),
            answers: share(during.filter((a) => a.correct).length, during.length),
        };
    }).filter((x): x is SoundArm => x !== null);
}
