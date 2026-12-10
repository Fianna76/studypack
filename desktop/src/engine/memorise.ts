/**
 * The memorisation helper: a pack's `memorise` items, the quiz questions made from them, and the timeline that plays
 * them as rapid cue-then-answer cards. A port of the Android app's core Memorise.kt; keep the two in step.
 *
 * Each item has a kind (acronym, term, formula, formula-part, diagram, diagram-part, sequence), a cue shown first and a
 * reveal shown second (a sequence has ordered steps instead). Problems are warnings: a bad item is left out, never the pack.
 */

import { checkView, readView, type Diagram } from './diagram.ts';

export const MEMORISE_KINDS = ['acronym', 'term', 'formula', 'formula-part', 'diagram', 'diagram-part', 'sequence'] as const;
export type MemoriseKind = (typeof MEMORISE_KINDS)[number];

export const MEMORISE_KIND_NAMES: Record<MemoriseKind, string> = {
    acronym: 'Acronym',
    term: 'Definition',
    formula: 'Formula',
    'formula-part': 'Part of a formula',
    diagram: 'Diagram',
    'diagram-part': 'Part of a diagram',
    sequence: 'Sequence',
};

export type MemoriseItem = {
    id: string;
    kind: MemoriseKind;
    topicId: string;
    /** Shown first: the acronym, term, formula's name, formula with a blank, or the sequence's name. */
    cue: string;
    /** Shown second; optional for sequences. */
    reveal?: string;
    /** A sequence's steps, in order. */
    steps: string[];
    /** Diagrams with their views already applied. */
    cueDiagram?: Diagram;
    revealDiagram?: Diagram;
    /** Three wrong answers for the main question; generated from other items when empty. */
    distractors: string[];
    /** A short hook shown with the answer. */
    note?: string;
    /** A longer explanation, shown only while the run is paused (desktop). */
    explain?: string;
    prompt?: string;
};

export const MEMORISATION_TAG = 'memorisation';
export const CALCULATION_TAG = 'calculation';
export const DIAGRAM_TAG = 'diagram';
export const QUESTION_PREFIX = 'mem-';
const MIN_STEPS = 3;
const MAX_STEPS = 12;
const MAX_TEXT = 300;
const MAX_ANSWER = 160;
const MAX_EXPLAIN = 1200;
const ITEM_ID = /^[a-z0-9][a-z0-9_-]*$/;

const str = (x: unknown): string | undefined => (typeof x === 'string' && x.trim() ? x.trim() : undefined);
const strs = (x: unknown): string[] =>
    Array.isArray(x) ? x.map((v) => (typeof v === 'string' ? v.trim() : '')).filter(Boolean) : [];

/** Reads the `memorise` list leniently; every problem goes to `problems`. */
export function readMemorise(
    raw: unknown,
    topicIds: string[],
    diagrams: Map<string, Diagram>,
    problems: string[],
    mathProblems: (text: string) => string[] = () => [],
): MemoriseItem[] {
    if (raw === undefined || raw === null) return [];
    if (!Array.isArray(raw)) {
        problems.push('"memorise" must be a list; the memorisation items are left out.');
        return [];
    }
    const seen = new Set<string>();
    const items: MemoriseItem[] = [];
    raw.forEach((o: any, index: number) => {
        if (!o || typeof o !== 'object' || Array.isArray(o)) {
            problems.push(`memorise item #${index + 1} is not an object; it is left out.`);
            return;
        }
        const id = str(o.id);
        const name = id ? `memorise item "${id}"` : `memorise item #${index + 1}`;
        const drop = (reason: string) => problems.push(`${name} ${reason}; it is left out.`);
        if (!id) return drop('has no id');
        if (!ITEM_ID.test(id)) return drop('has an id that is not lowercase letters, digits, hyphens or underscores');
        if (seen.has(id)) return drop('appears more than once');
        seen.add(id);
        const kind = MEMORISE_KINDS.find((k) => k === str(o.kind)?.toLowerCase());
        if (!kind) return drop(`has kind "${str(o.kind)}"; use one of ${MEMORISE_KINDS.join(', ')}`);
        const cue = str(o.cue);
        if (!cue) return drop('has no cue');
        const reveal = str(o.reveal);
        const steps = strs(o.steps);
        const topic = str(o.topic);
        let topicId: string;
        if (topic && topicIds.includes(topic)) topicId = topic;
        else if (!topicIds.length) return drop('has no topic to belong to');
        else {
            if (topic) problems.push(`${name}: topic "${topic}" is not in "topics"; using "${topicIds[0]}".`);
            topicId = topicIds[0];
        }
        const view = (key: string): Diagram | undefined => {
            if (o[key] === undefined || o[key] === null) return undefined;
            const viewProblems: string[] = [];
            const v = readView(o[key], undefined, viewProblems);
            const d = v ? diagrams.get(v.diagram) : undefined;
            if (v && !d) viewProblems.push(`diagram "${v.diagram}" is not in "diagrams".`);
            const shown = v && d ? checkView(d, v, viewProblems) : null;
            for (const m of viewProblems) problems.push(`${name}, ${key}: ${m}`);
            return shown ?? undefined;
        };
        const cueDiagram = view('cueDiagram');
        const revealDiagram = view('revealDiagram');
        if (kind === 'sequence') {
            if (steps.length < MIN_STEPS) return drop(`needs at least ${MIN_STEPS} steps`);
            if (steps.length > MAX_STEPS) return drop(`has ${steps.length} steps; split it into sequences of at most ${MAX_STEPS}`);
            if (new Set(steps.map((s) => s.toLowerCase())).size !== steps.length) return drop('repeats a step');
        } else if (kind === 'diagram') {
            if (!revealDiagram) return drop('needs a revealDiagram that can be drawn');
        } else if (kind === 'diagram-part') {
            if (!cueDiagram) return drop('needs a cueDiagram that can be drawn');
            if (!reveal) return drop('has no reveal');
        } else if (!reveal) return drop('has no reveal');
        if (cue.length > MAX_TEXT) problems.push(`${name}: the cue is ${cue.length} characters; keep it to ${MAX_TEXT}.`);
        if (reveal && reveal.length > MAX_TEXT) problems.push(`${name}: the reveal is ${reveal.length} characters; keep it to ${MAX_TEXT}.`);
        let distractors = strs(o.distractors);
        if (distractors.length) {
            const answer = (kind === 'diagram' ? cue : reveal)?.toLowerCase();
            const distinct = new Set(distractors.map((d) => d.toLowerCase()));
            if (distractors.length !== 3 || distinct.size !== 3 || (answer !== undefined && distinct.has(answer))) {
                problems.push(`${name}: "distractors" must be 3 different wrong answers; generated ones are used instead.`);
                distractors = [];
            }
        }
        const note = str(o.note);
        const explain = str(o.explain);
        if (explain && explain.length > MAX_EXPLAIN)
            problems.push(`${name}: the explanation is ${explain.length} characters; keep it to ${MAX_EXPLAIN}.`);
        const prompt = str(o.prompt);
        for (const t of [cue, reveal, note, explain, prompt, ...steps, ...distractors])
            if (t) for (const m of mathProblems(t)) problems.push(`${name}: ${m}.`);
        items.push({
            id,
            kind,
            topicId,
            cue,
            ...(reveal ? { reveal } : {}),
            steps: kind === 'sequence' ? steps : [],
            ...(cueDiagram ? { cueDiagram } : {}),
            ...(revealDiagram ? { revealDiagram } : {}),
            distractors,
            ...(note ? { note } : {}),
            ...(explain ? { explain } : {}),
            ...(prompt ? { prompt } : {}),
        });
    });
    return items;
}

/** A generated question, shaped like study.ts's StudyQuestion (kept structural to avoid an import cycle). */
export type GeneratedQuestion = {
    packId: string;
    id: string;
    topicId: string;
    difficulty: number;
    prompt: string;
    correct: string;
    distractors: string[];
    explanation: string;
    variantGroup?: string;
    tags: string[];
    diagrams?: { prompt?: Diagram; optionCaptions: boolean };
    memoriseId: string;
};

function hash(text: string): number {
    let h = 2166136261;
    for (let i = 0; i < text.length; i++) {
        h ^= text.charCodeAt(i);
        h = Math.imul(h, 16777619);
    }
    return h >>> 0;
}

function rng(seed: number): () => number {
    let a = seed >>> 0;
    return () => {
        a = (a + 0x6d2b79f5) >>> 0;
        let t = a;
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

function shuffle<T>(arr: T[], rand: () => number): T[] {
    const a = [...arr];
    for (let i = a.length - 1; i > 0; i--) {
        const k = Math.floor(rand() * (i + 1));
        [a[i], a[k]] = [a[k], a[i]];
    }
    return a;
}

const SMALL_WORDS = new Set(['a', 'an', 'and', 'as', 'at', 'by', 'for', 'from', 'in', 'of', 'on', 'or', 'the', 'to', 'via', 'with']);

/** Stand-in words by first letter, for expansions whose pack has too few of its own (as in Memorise.kt). */
const STOCK_WORDS: Map<string, string[]> = (() => {
    const m = new Map<string, string[]>();
    for (const w of [
        'Access Adaptive Advanced Analog Application Array Automatic Average',
        'Balanced Band Base Binary Bit Block Buffer Bus',
        'Cell Central Channel Circuit Code Common Computer Control Current Cycle',
        'Data Delay Device Digital Direct Distributed Domain Dynamic',
        'Electronic Embedded Encoded Energy Error Event Extended External',
        'Fast Feedback Field File Filter Fixed Frame Frequency Function',
        'Gain Gate General Generic Global Graph Grid Group',
        'Hardware Header High Host Hybrid Hyper',
        'Image Index Input Integrated Interface Internal Interrupt Inverse',
        'Java Job Joint Junction',
        'Kernel Key Kinetic',
        'Layer Level Line Linear Link Load Local Logic Low',
        'Machine Main Management Matrix Memory Message Mode Module Multiple',
        'Name Native Network Node Noise Nominal Normal Number',
        'Object Offset Online Open Operating Optical Order Output',
        'Packet Parallel Peak Phase Point Power Primary Process Program Protocol',
        'Quadrature Quality Quantum Query Queue Quick',
        'Radio Random Range Rate Real Register Remote Request Resource Response',
        'Sample Secure Serial Service Signal Single Source Standard State Static System',
        'Table Target Terminal Test Thread Time Total Transfer Transmission Transport',
        'Unified Uniform Unit Universal User Utility',
        'Value Variable Vector Version Virtual Voltage',
        'Wave Web Wide Window Wireless Word',
        'Xenon',
        'Yield',
        'Zero Zone',
    ].flatMap((l) => l.split(' '))) {
        const k = w[0].toLowerCase();
        m.set(k, [...(m.get(k) ?? []), w]);
    }
    return m;
})();

const WORD = /^[A-Za-z][A-Za-z-]{2,}$/;
const isWord = (w: string) => WORD.test(w) && !SMALL_WORDS.has(w.toLowerCase());

/**
 * Three wrong expansions with the same initials as `reveal`: one or two of its words swapped for others starting with the
 * same letter, from the pack's other answers first, then a stock list. `null` if there aren't three.
 */
export function lookalikes(reveal: string, items: MemoriseItem[], rand: () => number): string[] | null {
    const words = reveal.split(' ');
    const slots = words.map((w, i) => (isWord(w) ? i : -1)).filter((i) => i >= 0);
    if (!slots.length) return null;
    const packWords = new Map<string, string[]>();
    for (const m of items) {
        if (m.kind !== 'acronym' && m.kind !== 'term') continue;
        for (const w of (m.reveal ?? '').split(' ')) {
            if (!isWord(w)) continue;
            const k = w[0].toLowerCase();
            const list = packWords.get(k) ?? [];
            if (!list.some((x) => x.toLowerCase() === w.toLowerCase())) list.push(w);
            packWords.set(k, list);
        }
    }
    const swap = (word: string): string | null => {
        const k = word[0].toLowerCase();
        const pool = [...shuffle([...(packWords.get(k) ?? [])], rand), ...shuffle([...(STOCK_WORDS.get(k) ?? [])], rand)];
        const pick = pool.find((w) => w.toLowerCase() !== word.toLowerCase());
        if (!pick) return null;
        if (word.length > 1 && word === word.toUpperCase()) return pick.toUpperCase();
        if (word[0] === word[0].toUpperCase()) return pick[0].toUpperCase() + pick.slice(1);
        return pick.toLowerCase();
    };
    const out = new Map<string, string>();
    for (let attempt = 0; attempt < 60 && out.size < 3; attempt++) {
        const changes = attempt < 20 || slots.length === 1 ? 1 : 2;
        const chosen = shuffle([...slots], rand).slice(0, changes);
        const next = [...words];
        let ok = true;
        for (const i of chosen) {
            const w = swap(words[i]);
            if (w === null) ok = false;
            else next[i] = w;
        }
        if (!ok) continue;
        const text = next.join(' ');
        const key = text.toLowerCase();
        if (key !== reveal.toLowerCase() && !out.has(key)) out.set(key, text);
    }
    return out.size === 3 ? [...out.values()] : null;
}

const ALIKE: MemoriseKind[][] = [
    ['acronym', 'term'],
    ['formula', 'formula-part'],
];

function pickOthers(
    item: MemoriseItem,
    items: MemoriseItem[],
    rand: () => number,
    answer: (m: MemoriseItem) => string | undefined,
): string[] | null {
    const own = answer(item)?.toLowerCase();
    if (own === undefined) return null;
    // Same kind first (same topic first), then a kind whose answers look alike.
    const alike = ALIKE.find((set) => set.includes(item.kind)) ?? [item.kind];
    const others = items.filter((m) => m.id !== item.id && m.kind === item.kind);
    const near = items.filter((m) => m.id !== item.id && m.kind !== item.kind && alike.includes(m.kind));
    const ranked = [
        ...shuffle(others.filter((m) => m.topicId === item.topicId), rand),
        ...shuffle(others.filter((m) => m.topicId !== item.topicId), rand),
        ...shuffle(near, rand),
    ];
    const picked = new Map<string, string>();
    for (const m of ranked) {
        const t = answer(m);
        if (!t) continue;
        const key = t.toLowerCase();
        if (key !== own && !picked.has(key)) picked.set(key, t);
        if (picked.size === 3) break;
    }
    return picked.size === 3 ? [...picked.values()] : null;
}

/**
 * Quiz questions testing `items`, tagged `memorisation` and the item's kind, with `memoriseId` set. IDs are
 * `mem-<item id>-<variant>`; IDs in `taken` are never reused. An acronym without its own distractors gets its expansion
 * with words swapped for others with the same initials, and is only asked acronym → expansion. Two directions of one item, and the instances of a sequence's
 * "next", "which step" and "order" questions, share a variant group, so a session asks one of each.
 */
export function memoriseQuestions(packId: string, items: MemoriseItem[], taken: Set<string> = new Set()): GeneratedQuestion[] {
    const out: GeneratedQuestion[] = [];
    const ids = new Set(taken);
    for (const item of items) {
        const rand = rng(hash(`${packId}/${item.id}`));
        const add = (
            variant: string,
            prompt: string,
            correct: string,
            distractors: string[] | null,
            explanation: string,
            group?: string,
            diagram?: Diagram,
        ) => {
            if (!distractors || distractors.length !== 3) return;
            const id = `${QUESTION_PREFIX}${item.id}-${variant}`;
            if (ids.has(id)) return;
            ids.add(id);
            out.push({
                packId,
                id,
                topicId: item.topicId,
                difficulty: 1,
                prompt,
                correct,
                distractors,
                explanation,
                ...(group ? { variantGroup: group } : {}),
                tags: [MEMORISATION_TAG, item.kind],
                ...(diagram ? { diagrams: { prompt: diagram, optionCaptions: true } } : {}),
                memoriseId: item.id,
            });
        };
        const hook = item.note ? ` ${item.note}` : '';
        if (item.kind === 'sequence') {
            sequenceQuestions(item, items, rand, add);
        } else if (item.kind === 'diagram') {
            const wrong = item.distractors.length ? item.distractors : pickOthers(item, items, rand, (m) => m.cue);
            add('fwd', item.prompt ?? 'What does this diagram show?', item.cue, wrong, `This is ${item.cue}.${hook}`, undefined, item.revealDiagram);
        } else {
            const reveal = item.reveal;
            if (!reveal) continue;
            const prompt =
                item.prompt ??
                (item.kind === 'acronym'
                    ? `What does ${item.cue} stand for?`
                    : item.kind === 'term'
                      ? `What is meant by "${item.cue}"?`
                      : item.kind === 'formula'
                        ? `Which is the formula for ${item.cue}?`
                        : item.cue.trimEnd().endsWith('?') || item.cueDiagram
                          ? item.cue
                          : `What fills the gap? ${item.cue}`);
            // An acronym's wrong answers keep its letters (other expansions would give it away).
            const wrong = item.distractors.length
                ? item.distractors
                : ((item.kind === 'acronym' ? lookalikes(reveal, items, rand) : null) ?? pickOthers(item, items, rand, (m) => m.reveal));
            const explanation =
                item.kind === 'acronym'
                    ? `${item.cue} stands for ${reveal}.${hook}`
                    : item.kind === 'term' || item.kind === 'formula'
                      ? `${item.cue}: ${reveal}${hook}`
                      : `The answer is ${reveal}.${hook}`;
            // No "which acronym stands for …?": the letters of the expansion give the answer away.
            const reversible = item.kind === 'term' || item.kind === 'formula';
            const reverse = reversible ? pickOthers(item, items, rand, (m) => m.cue) : null;
            const group = reverse ? `${QUESTION_PREFIX}${item.id}` : undefined;
            add('fwd', prompt, reveal, wrong, explanation, group, item.cueDiagram);
            if (reverse) {
                const back =
                    item.kind === 'acronym'
                        ? `Which acronym stands for "${reveal}"?`
                        : item.kind === 'term'
                          ? `Which term has this meaning: "${reveal}"?`
                          : `Which formula is this: ${reveal}`;
                add('rev', back, item.cue, reverse, explanation, group);
            }
        }
    }
    return out;
}

function sequenceQuestions(
    item: MemoriseItem,
    items: MemoriseItem[],
    rand: () => number,
    add: (variant: string, prompt: string, correct: string, d: string[] | null, explanation: string, group?: string) => void,
): void {
    const steps = item.steps;
    const n = steps.length;
    const explanation = `${item.cue}, in order: ${steps.join(' → ')}.${item.note ? ` ${item.note}` : ''}`;
    const foreign = shuffle(
        items.filter((m) => m.kind === 'sequence' && m.id !== item.id).flatMap((m) => m.steps),
        rand,
    );
    const wrong = (exclude: string[]): string[] | null => {
        const ex = new Set(exclude.map((e) => e.toLowerCase()));
        const seen = new Set<string>();
        const pool: string[] = [];
        for (const c of [...shuffle(steps, rand), ...foreign]) {
            const key = c.toLowerCase();
            if (ex.has(key) || seen.has(key)) continue;
            seen.add(key);
            pool.push(c);
        }
        return pool.length >= 3 ? pool.slice(0, 3) : null;
    };
    for (let i = 0; i < n - 1; i++)
        add(
            `next-${i + 1}`,
            `In ${item.cue}, what comes straight after "${steps[i]}"?`,
            steps[i + 1],
            wrong([steps[i], steps[i + 1]]),
            explanation,
            `${QUESTION_PREFIX}${item.id}-next`,
        );
    for (let k = 0; k < n; k++)
        add(
            `step-${k + 1}`,
            `In ${item.cue}, which is step ${k + 1} of ${n}?`,
            steps[k],
            wrong([steps[k]]),
            explanation,
            `${QUESTION_PREFIX}${item.id}-step`,
        );
    const size = Math.min(4, n);
    for (let start = 0; start + size <= n; start++) {
        const window = steps.slice(start, start + size);
        const right = window.join(' → ');
        if (right.length > MAX_ANSWER) continue;
        const shuffles = new Set<string>();
        for (let tries = 0; shuffles.size < 3 && tries < 200; tries++) {
            const s = shuffle(window, rand).join(' → ');
            if (s !== right) shuffles.add(s);
        }
        const prompt =
            size === n
                ? `Which is the right order for ${item.cue}?`
                : `In ${item.cue}, which is the right order for steps ${start + 1} to ${start + size}?`;
        add(`order-${start + 1}`, prompt, right, [...shuffles], explanation, `${QUESTION_PREFIX}${item.id}-order`);
    }
}

// ---------------------------------------------------------------------------------------------
// Playing

export type MemoriseSettings = {
    /** How long the cue shows alone (and each step of a sequence), in ms. */
    cueMs: number;
    /** How long the cue shows with its answer. */
    revealMs: number;
    /** The blank pause after each showing. */
    pauseMs: number;
    /** Times each item is shown. */
    repeats: number;
    /** false: each item's repeats in a row (A A A, B B B). true: the whole set, round after round (A B C, A B C). */
    cycle: boolean;
};

export const DEFAULT_MEMORISE_SETTINGS: MemoriseSettings = { cueMs: 2000, revealMs: 3000, pauseMs: 1500, repeats: 3, cycle: false };
export const MEMORISE_LIMITS = {
    cueMs: [500, 10_000],
    revealMs: [500, 15_000],
    pauseMs: [0, 10_000],
    repeats: [1, 10],
} as const;

export function clampSettings(s: Partial<MemoriseSettings>): MemoriseSettings {
    const d = DEFAULT_MEMORISE_SETTINGS;
    const clamp = (v: unknown, [lo, hi]: readonly [number, number], fallback: number) =>
        typeof v === 'number' && Number.isFinite(v) ? Math.min(hi, Math.max(lo, v)) : fallback;
    return {
        cueMs: clamp(s.cueMs, MEMORISE_LIMITS.cueMs, d.cueMs),
        revealMs: clamp(s.revealMs, MEMORISE_LIMITS.revealMs, d.revealMs),
        pauseMs: clamp(s.pauseMs, MEMORISE_LIMITS.pauseMs, d.pauseMs),
        repeats: Math.round(clamp(s.repeats, MEMORISE_LIMITS.repeats, d.repeats)),
        cycle: typeof s.cycle === 'boolean' ? s.cycle : d.cycle,
    };
}

export type MemorisePhase = 'cue' | 'step' | 'reveal' | 'pause';

/** One card. `T` is the item as the caller holds it (it carries its pack). */
/** One card. `position` is the item's place in the run, from 0. */
export type MemoriseFrame<T> = { entry: T; phase: MemorisePhase; repeat: number; step: number; durationMs: number; position: number };

export function showing<T>(entry: T, item: MemoriseItem, repeat: number, s: MemoriseSettings, position = 0): MemoriseFrame<T>[] {
    const frames: MemoriseFrame<T>[] = [{ entry, phase: 'cue', repeat, step: -1, durationMs: s.cueMs, position }];
    if (item.kind === 'sequence') item.steps.forEach((_, i) => frames.push({ entry, phase: 'step', repeat, step: i, durationMs: s.cueMs, position }));
    frames.push({ entry, phase: 'reveal', repeat, step: -1, durationMs: s.revealMs, position });
    if (s.pauseMs > 0) frames.push({ entry, phase: 'pause', repeat, step: -1, durationMs: s.pauseMs, position });
    return frames;
}

/** The whole timeline: each entry shown `repeats` times, in a row or cycling through the set. */
export function memoriseFrames<T>(entries: T[], itemOf: (e: T) => MemoriseItem, settings: MemoriseSettings): MemoriseFrame<T>[] {
    const s = clampSettings(settings);
    const out: MemoriseFrame<T>[] = [];
    if (s.cycle) {
        for (let r = 1; r <= s.repeats; r++) entries.forEach((e, i) => out.push(...showing(e, itemOf(e), r, s, i)));
    } else {
        entries.forEach((e, i) => {
            for (let r = 1; r <= s.repeats; r++) out.push(...showing(e, itemOf(e), r, s, i));
        });
    }
    return out;
}

export function totalMs(frames: { durationMs: number }[]): number {
    return frames.reduce((a, f) => a + f.durationMs, 0);
}

type Framed = { phase: MemorisePhase; position: number; repeat: number };

/** The first frame of the next item (not the next showing of the same one), or -1 at the end. */
export function nextItem(frames: Framed[], index: number): number {
    const here = frames[index]?.position;
    if (here === undefined) return -1;
    for (let i = index + 1; i < frames.length; i++) if (frames[i].phase === 'cue' && frames[i].position !== here) return i;
    return -1;
}

function blockStart(frames: Framed[], index: number): number {
    let i = Math.max(0, Math.min(index, frames.length - 1));
    const here = frames[i].position;
    while (i > 0 && frames[i - 1].position === here) i--;
    return i;
}

/** Back to where this item's showings began, or to the item before if already there. */
export function previousItem(frames: Framed[], index: number): number {
    if (!frames.length) return 0;
    const start = blockStart(frames, index);
    return start < index ? start : start === 0 ? 0 : blockStart(frames, start - 1);
}

/** Where item `position` (from 0) starts: its showing in round `repeat` if there is one, else its first. -1 if absent. */
export function frameOfItem(frames: Framed[], position: number, repeat = 1): number {
    let first = -1;
    for (let i = 0; i < frames.length; i++) {
        if (frames[i].phase !== 'cue' || frames[i].position !== position) continue;
        if (frames[i].repeat === repeat) return i;
        if (first < 0) first = i;
    }
    return first;
}

/**
 * Applies new choices to a run in progress without starting again (MemorisePlan.rearrange in Kotlin). `run` is the
 * run's order and `position` the item on screen; `chosen` is what the new choices pick. Items no longer chosen drop
 * out, newly chosen ones join the end, and `rest` reorders everything after the item carried on from. The run carries
 * on from the same item, or the next one still chosen if it was dropped. `null` if nothing is chosen.
 */
export function rearrange<T>(run: T[], position: number, chosen: T[], rest: (items: T[]) => T[] = (x) => x): { order: T[]; position: number } | null {
    if (!chosen.length) return null;
    const keep = new Set(chosen);
    const kept = run.filter((e) => keep.has(e));
    const inRun = new Set(run);
    const added = chosen.filter((e) => !inRun.has(e));
    const at = Math.max(0, Math.min(position, run.length - 1));
    const here = run.slice(at).find((e) => keep.has(e));
    const before = here === undefined ? kept : kept.slice(0, kept.indexOf(here) + 1);
    const order = [...before, ...rest([...kept.slice(before.length), ...added])];
    return { order, position: here !== undefined ? before.length - 1 : Math.min(before.length, order.length - 1) };
}
