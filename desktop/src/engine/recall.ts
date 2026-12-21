// The spaced-review scheduler, mastery levels and confidence calibration: a port of the Android app's core/quiz
// Recall.kt, so both apps grade and schedule a question the same way.

import type { HistoryMap, StudyHistory, StudyQuestion } from './study.ts';
import { slotsOf, studyKey } from './study.ts';

/** How sure the user was before the answer showed. */
export type Confidence = 'sure' | 'unsure' | 'guess';
export const CONFIDENCES: Confidence[] = ['sure', 'unsure', 'guess'];
export const CONFIDENCE_NAMES: Record<Confidence, string> = { sure: 'Sure', unsure: 'Unsure', guess: 'Guess' };

/** How well a question is known, from how long its memory is expected to last. */
export type Mastery = 'not-started' | 'attempted' | 'familiar' | 'proficient' | 'mastered';
export const MASTERY_LEVELS: Mastery[] = ['not-started', 'attempted', 'familiar', 'proficient', 'mastered'];
export const MASTERY_NAMES: Record<Mastery, string> = {
    'not-started': 'Not started',
    attempted: 'Attempted',
    familiar: 'Familiar',
    proficient: 'Proficient',
    mastered: 'Mastered',
};

export const AGAIN = 1;
export const HARD = 2;
export const GOOD = 3;
export const EASY = 4;

/** A question is due when its predicted recall falls below 90 %. */
export const DEFAULT_TARGET = 0.9;
export const DAY_MS = 86_400_000;

const DECAY = -0.5;
const FACTOR = Math.pow(0.9, 1 / DECAY) - 1; // 19/81: recall is exactly 90 % after `stability` days.
// FSRS 4.5's published default weights.
const W = [
    0.4872, 1.4003, 3.7145, 13.8206, 5.1618, 1.2298, 0.8975, 0.031, 1.6474, 0.1367, 1.0461, 2.1072, 0.0793, 0.3246,
    1.587, 0.2272, 2.8755,
];
const MIN_STABILITY = 0.01;
const MAX_STABILITY = 36_500;

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));

/** Wrong or "Don't know" is Again, a right guess Hard, a right answer Good, a sure right answer on a known question Easy. */
export function grade(correct: boolean, confidence: Confidence | null | undefined, known: boolean): number {
    if (!correct) return AGAIN;
    if (confidence === 'guess') return HARD;
    if (confidence === 'sure' && known) return EASY;
    return GOOD;
}

/** Predicted chance of recall `elapsedDays` after a review that left `stability`. */
export function retrievability(stability: number, elapsedDays: number): number {
    if (stability <= 0) return 0;
    return Math.pow(1 + (FACTOR * Math.max(0, elapsedDays)) / stability, DECAY);
}

/** Days after a review until recall falls to `target`. */
export function intervalDays(stability: number, target = DEFAULT_TARGET): number {
    return (stability / FACTOR) * (Math.pow(target, 1 / DECAY) - 1);
}

function initialDifficulty(g: number): number {
    return clamp(W[4] - (g - 3) * W[5], 1, 10);
}

function nextDifficulty(d: number, g: number): number {
    return clamp(W[7] * initialDifficulty(GOOD) + (1 - W[7]) * (d - W[6] * (g - 3)), 1, 10);
}

/** The memory state after a review graded `g`, `elapsedDays` after the previous one (stability 0: first review). */
export function review(
    stability: number,
    difficulty: number,
    g: number,
    elapsedDays: number,
): { stability: number; difficulty: number } {
    g = clamp(Math.round(g), AGAIN, EASY);
    if (stability <= 0) return { stability: clamp(W[g - 1], MIN_STABILITY, MAX_STABILITY), difficulty: initialDifficulty(g) };
    const r = retrievability(stability, elapsedDays);
    const d = nextDifficulty(difficulty, g);
    let s: number;
    if (g === AGAIN) {
        s = Math.min(
            stability,
            W[11] * Math.pow(difficulty, -W[12]) * (Math.pow(stability + 1, W[13]) - 1) * Math.exp(W[14] * (1 - r)),
        );
    } else if (elapsedDays < 1) {
        // A second right answer on the same day (relearning in one sitting) doesn't stretch the memory.
        s = stability;
    } else {
        const hard = g === HARD ? W[15] : 1;
        const easy = g === EASY ? W[16] : 1;
        s =
            stability *
            (Math.exp(W[8]) * (11 - difficulty) * Math.pow(stability, -W[9]) * (Math.exp(W[10] * (1 - r)) - 1) * hard * easy + 1);
    }
    return { stability: clamp(s, MIN_STABILITY, MAX_STABILITY), difficulty: d };
}

/** The history's memory state after a review graded `g` at `now`. */
export function reviewed(h: StudyHistory, g: number, now: number): { stability: number; difficulty: number } {
    const elapsed = h.lastAt > 0 ? (now - h.lastAt) / DAY_MS : 0;
    return review(h.stability ?? 0, h.difficulty ?? 0, g, elapsed);
}

/** Whether the question is already known well enough for a sure answer to count as Easy. */
export function isKnown(h: StudyHistory | undefined): boolean {
    return !!h && (h.stability ?? 0) >= 1 && h.lastCorrect === true;
}

/** Predicted recall now, or null if never answered. */
export function recallNow(h: StudyHistory | undefined, now: number): number | null {
    if (!h || h.lastAt <= 0 || !h.stability) return null;
    return retrievability(h.stability, (now - h.lastAt) / DAY_MS);
}

/** When the question falls due (epoch ms), or null if never answered. */
export function dueAt(h: StudyHistory | undefined, target = DEFAULT_TARGET): number | null {
    if (!h || h.lastAt <= 0 || !h.stability) return null;
    return h.lastAt + intervalDays(h.stability, target) * DAY_MS;
}

export function isDue(h: StudyHistory | undefined, now: number, target = DEFAULT_TARGET): boolean {
    const due = dueAt(h, target);
    return due !== null && due <= now;
}

export function mastery(h: StudyHistory | undefined): Mastery {
    if (!h || (h.seen === 0 && h.lastAt <= 0)) return 'not-started';
    const s = h.stability ?? 0;
    if (h.lastCorrect !== true || s < 1) return 'attempted';
    if (s < 7) return 'familiar';
    if (s < 21) return 'proficient';
    return 'mastered';
}

const RANK: Record<Mastery, number> = { 'not-started': 0, attempted: 1, familiar: 2, proficient: 3, mastered: 4 };

export type MasteryCounts = { counts: Record<Mastery, number>; total: number; percent: number; level: Mastery };

/** Questions at each mastery level (variant groups count once, at their best-known instance). */
export function masteryCounts(questions: StudyQuestion[], history: HistoryMap): MasteryCounts {
    const counts: Record<Mastery, number> = { 'not-started': 0, attempted: 0, familiar: 0, proficient: 0, mastered: 0 };
    for (const slot of slotsOf(questions)) {
        let best: Mastery = 'not-started';
        for (const q of slot) {
            const m = mastery(history[studyKey(q)]);
            if (RANK[m] > RANK[best]) best = m;
        }
        counts[best]++;
    }
    const total = MASTERY_LEVELS.reduce((a, m) => a + counts[m], 0);
    const strong = counts.proficient + counts.mastered;
    let level: Mastery = 'not-started';
    let seen = 0;
    for (const m of [...MASTERY_LEVELS].reverse()) {
        seen += counts[m];
        if (total > 0 && seen * 2 >= total) {
            level = m;
            break;
        }
    }
    return { counts, total, percent: total === 0 ? 0 : Math.floor((strong * 100) / total), level };
}

export type Calibration = Record<Confidence, { right: number; total: number }>;

/** How often answers at each confidence level were right. */
export function calibrationOf(answers: { confidence: Confidence; correct: boolean }[]): Calibration {
    const out: Calibration = { sure: { right: 0, total: 0 }, unsure: { right: 0, total: 0 }, guess: { right: 0, total: 0 } };
    for (const a of answers) {
        const row = out[a.confidence];
        if (!row) continue;
        row.total++;
        if (a.correct) row.right++;
    }
    return out;
}

export function calibrationPercent(c: Calibration, level: Confidence): number | null {
    const row = c[level];
    return row.total > 0 ? Math.floor((row.right * 100) / row.total) : null;
}

export function isCalibrationEmpty(c: Calibration): boolean {
    return CONFIDENCES.every((l) => c[l].total === 0);
}

/** "Sure" answers were right less often than 80 % of the time, over at least 5 of them. */
export function isOverconfident(c: Calibration): boolean {
    const p = calibrationPercent(c, 'sure');
    return p !== null && c.sure.total >= 5 && p < 80;
}

/** Reorders `items` so the same topic never comes twice in a row where it can be avoided (interleaved practice). */
export function interleave<T extends { question: StudyQuestion }>(items: T[]): T[] {
    if (items.length < 3) return items;
    const queues = new Map<string, T[]>();
    for (const it of items) {
        const k = it.question.topicId;
        const q = queues.get(k);
        if (q) q.push(it);
        else queues.set(k, [it]);
    }
    if (queues.size < 2) return items;
    const out: T[] = [];
    let last: string | null = null;
    while (out.length < items.length) {
        let best: [string, T[]] | null = null;
        for (const entry of queues) {
            if (entry[1].length === 0 || entry[0] === last) continue;
            if (!best || entry[1].length > best[1].length) best = entry;
        }
        if (!best) best = [...queues].find((e) => e[1].length > 0)!;
        out.push(best[1].shift()!);
        last = best[0];
    }
    return out;
}

/** Up to `limit` due slots, lowest predicted recall first. */
export function dueQuestions(
    pool: StudyQuestion[],
    history: HistoryMap,
    now: number,
    rand: () => number,
    limit = DUE_LIMIT,
): StudyQuestion[] {
    return slotsOf(pool)
        .map((slot) => {
            const due = slot.filter((q) => isDue(history[studyKey(q)], now));
            if (due.length === 0) return null;
            const q = due[Math.floor(rand() * due.length)];
            return { q, r: recallNow(history[studyKey(q)], now) ?? 0 };
        })
        .filter((x): x is { q: StudyQuestion; r: number } => x !== null)
        .sort((a, b) => a.r - b.r)
        .slice(0, limit)
        .map((x) => x.q);
}

export function dueCount(pool: StudyQuestion[], history: HistoryMap, now: number): number {
    return slotsOf(pool).filter((s) => s.some((q) => isDue(history[studyKey(q)], now))).length;
}

export const DUE_LIMIT = 30;
