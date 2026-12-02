/**
 * Group game ("play together"): a host runs a quiz on one screen and players on the same network vote from their own
 * phones or laptops, in a browser. This is the host's game logic. The network part (an HTTP server with
 * Server-Sent Events) only carries player messages here and broadcasts `publicState()` to every player.
 * docs/GROUP_GAME.md describes the protocol. The Android app has a port of this file (game/GameEngine.kt), and both
 * must produce the same public state; game/fixtures/scenario.json checks it.
 *
 * - Players join with a name, in the lobby or later (they start on 0).
 * - Each question runs for `durationMs`. A player's first answer counts. The question ends when time is up or everyone
 *   has answered, and the host can end it early.
 * - The reveal shows the right answer, how many voted for each option, and the group's choice (the most-voted option;
 *   null on a tie). The group is right when its choice is the right answer.
 * - Points for a right answer: 1000 for an instant answer, down to 500 at the last moment, plus 100 for each answer in
 *   a row after the first (at most +500). A wrong answer or none scores 0 and ends the streak.
 * - The correct answer is never in the state while a question is open, so it cannot be read from the page.
 *
 * Pure: no imports, no TypeScript-only syntax, so node can load it for the tests.
 */

export const GAME_PROTOCOL = 1;
export const DEFAULT_DURATION_MS = 20_000;
export const MAX_NAME = 24;
export const MAX_PLAYERS = 60;

export type GameQuestion = {
    prompt: string;
    /** In display order (A, B, C, D). */
    options: string[];
    /** Index of the right option in `options`. */
    correct: number;
    explanation: string;
    sayIt: string | null;
    topic: string;
};

export type GamePhase = 'lobby' | 'question' | 'reveal' | 'leaderboard' | 'end';

type Answer = { choice: number; ms: number };
type Player = { id: string; name: string; score: number; streak: number; answers: Map<number, Answer>; points: Map<number, number> };
type QuestionResult = { counts: number[]; groupChoice: number | null; rightCount: number; answeredCount: number };

export type PublicPlayer = { id: string; name: string; score: number; answered: boolean };
export type RankedPlayer = { id: string; name: string; score: number; rank: number };
export type PublicState = {
    v: number;
    title: string;
    phase: GamePhase;
    /** Current question index, -1 in the lobby. */
    q: number;
    total: number;
    durationMs: number;
    /** Time left on the open question; 0 otherwise. */
    remainingMs: number;
    players: PublicPlayer[];
    question: { prompt: string; options: string[]; topic: string } | null;
    reveal: {
        correct: number;
        counts: number[];
        groupChoice: number | null;
        groupRight: boolean;
        rightCount: number;
        answeredCount: number;
        explanation: string;
        sayIt: string | null;
        /** Each player's choice and points on this question (players who did not answer are absent). */
        answers: Record<string, number>;
        points: Record<string, number>;
        streaks: Record<string, number>;
    } | null;
    leaderboard: RankedPlayer[];
    summary: { groupRightCount: number; questions: { prompt: string; correct: string; rightCount: number; answeredCount: number; groupRight: boolean }[] } | null;
};

/** Trims, collapses spaces, removes control characters and limits a player's name. */
export function cleanName(raw: string): string {
    return String(raw ?? '')
        .replace(/[\u0000-\u001f\u007f]/g, '')
        .replace(/\s+/g, ' ')
        .trim()
        .slice(0, MAX_NAME)
        .trim();
}

/** Points for a right answer after `ms` of a `durationMs` question, with the answer streak (1 = first in a row). */
export function pointsFor(ms: number, durationMs: number, streak: number): number {
    const t = Math.min(Math.max(ms, 0), durationMs) / durationMs;
    return Math.round(1000 * (1 - t / 2)) + Math.min(Math.max(streak - 1, 0), 5) * 100;
}

export class GameEngine {
    readonly title: string;
    readonly questions: GameQuestion[];
    durationMs: number;
    phase: GamePhase = 'lobby';
    q = -1;
    private startedAt = 0;
    private players = new Map<string, Player>();
    private results: QuestionResult[] = [];

    constructor(title: string, questions: GameQuestion[], durationMs: number = DEFAULT_DURATION_MS) {
        this.title = title;
        this.questions = questions;
        this.durationMs = durationMs;
    }

    get playerCount() {
        return this.players.size;
    }

    /** Adds a player, or renames one who rejoins with the same ID. Returns the name used, or null if the game is full. */
    join(id: string, rawName: string): string | null {
        const existing = this.players.get(id);
        let name = cleanName(rawName) || existing?.name || `Player ${this.players.size + 1}`;
        // Names are unique (case-insensitive): "Sam", "Sam 2", …
        const taken = (n: string) => [...this.players.values()].some((p) => p.id !== id && p.name.toLowerCase() === n.toLowerCase());
        if (taken(name)) {
            let k = 2;
            while (taken(`${name.slice(0, MAX_NAME - 3)} ${k}`)) k++;
            name = `${name.slice(0, MAX_NAME - 3)} ${k}`;
        }
        if (existing) {
            existing.name = name;
            return name;
        }
        if (this.players.size >= MAX_PLAYERS) return null;
        this.players.set(id, { id, name, score: 0, streak: 0, answers: new Map(), points: new Map() });
        return name;
    }

    remove(id: string) {
        this.players.delete(id);
    }

    has(id: string) {
        return this.players.has(id);
    }

    /** Starts the first question (from the lobby). */
    start(now: number) {
        if (this.phase !== 'lobby' || !this.questions.length) return;
        this.open(0, now);
    }

    private open(q: number, now: number) {
        this.q = q;
        this.phase = 'question';
        this.startedAt = now;
    }

    remainingMs(now: number): number {
        return this.phase === 'question' ? Math.max(0, this.durationMs - (now - this.startedAt)) : 0;
    }

    /** Records a player's answer to the open question. Only the first answer counts, and only while it is open. */
    answer(id: string, q: number, choice: number, now: number): boolean {
        const p = this.players.get(id);
        if (!p || this.phase !== 'question' || q !== this.q || p.answers.has(q)) return false;
        if (!Number.isInteger(choice) || choice < 0 || choice >= this.questions[q].options.length) return false;
        const ms = now - this.startedAt;
        if (ms > this.durationMs) return false;
        p.answers.set(q, { choice, ms: Math.max(0, ms) });
        return true;
    }

    answeredCount(): number {
        let n = 0;
        for (const p of this.players.values()) if (p.answers.has(this.q)) n++;
        return n;
    }

    /** The open question should be revealed: time is up, or every player has answered. */
    shouldReveal(now: number): boolean {
        if (this.phase !== 'question') return false;
        return this.remainingMs(now) <= 0 || (this.players.size > 0 && this.answeredCount() === this.players.size);
    }

    /** Closes the open question and scores it. */
    reveal() {
        if (this.phase !== 'question') return;
        const question = this.questions[this.q];
        const counts = question.options.map(() => 0);
        let rightCount = 0;
        let answeredCount = 0;
        for (const p of this.players.values()) {
            const a = p.answers.get(this.q);
            if (!a) {
                p.streak = 0;
                p.points.set(this.q, 0);
                continue;
            }
            answeredCount++;
            counts[a.choice]++;
            if (a.choice === question.correct) {
                rightCount++;
                p.streak++;
                const pts = pointsFor(a.ms, this.durationMs, p.streak);
                p.score += pts;
                p.points.set(this.q, pts);
            } else {
                p.streak = 0;
                p.points.set(this.q, 0);
            }
        }
        const top = Math.max(...counts);
        const leaders = counts.flatMap((c, i) => (c === top && c > 0 ? [i] : []));
        this.results[this.q] = { counts, groupChoice: leaders.length === 1 ? leaders[0] : null, rightCount, answeredCount };
        this.phase = 'reveal';
    }

    /** Reveal → leaderboard (or the end after the last question); leaderboard → next question. */
    next(now: number) {
        if (this.phase === 'reveal') this.phase = this.q + 1 >= this.questions.length ? 'end' : 'leaderboard';
        else if (this.phase === 'leaderboard') this.open(this.q + 1, now);
    }

    /** Ends the game early (after the current reveal, or straight away). */
    finish() {
        if (this.phase === 'question') this.reveal();
        this.phase = 'end';
    }

    leaderboard(): RankedPlayer[] {
        // Ties by name, case-insensitively then exactly, by UTF-16 code unit (as Kotlin's String.compareTo, so the
        // Android host orders them the same).
        const cmp = (x: string, y: string) => (x < y ? -1 : x > y ? 1 : 0);
        const list = [...this.players.values()].sort((a, b) => b.score - a.score || cmp(a.name.toLowerCase(), b.name.toLowerCase()) || cmp(a.name, b.name));
        let rank = 0;
        return list.map((p, i) => {
            if (i === 0 || p.score !== list[i - 1].score) rank = i + 1;
            return { id: p.id, name: p.name, score: p.score, rank };
        });
    }

    publicState(now: number): PublicState {
        const question = this.q >= 0 ? this.questions[this.q] : null;
        const showQuestion = this.phase === 'question' || this.phase === 'reveal';
        const result = this.results[this.q];
        const answers: Record<string, number> = {};
        const points: Record<string, number> = {};
        const streaks: Record<string, number> = {};
        if (this.phase === 'reveal' && result) {
            for (const p of this.players.values()) {
                const a = p.answers.get(this.q);
                if (a) answers[p.id] = a.choice;
                points[p.id] = p.points.get(this.q) ?? 0;
                streaks[p.id] = p.streak;
            }
        }
        const done = this.results.map((r, i) => ({ r, i })).filter(({ r }) => r);
        return {
            v: GAME_PROTOCOL,
            title: this.title,
            phase: this.phase,
            q: this.q,
            total: this.questions.length,
            durationMs: this.durationMs,
            remainingMs: this.remainingMs(now),
            players: [...this.players.values()].map((p) => ({ id: p.id, name: p.name, score: p.score, answered: this.phase === 'question' && p.answers.has(this.q) })),
            question: showQuestion && question ? { prompt: question.prompt, options: question.options, topic: question.topic } : null,
            reveal:
                this.phase === 'reveal' && question && result
                    ? {
                          correct: question.correct,
                          counts: result.counts,
                          groupChoice: result.groupChoice,
                          groupRight: result.groupChoice === question.correct,
                          rightCount: result.rightCount,
                          answeredCount: result.answeredCount,
                          explanation: question.explanation,
                          sayIt: question.sayIt,
                          answers,
                          points,
                          streaks,
                      }
                    : null,
            leaderboard: this.leaderboard(),
            summary:
                this.phase === 'end'
                    ? {
                          groupRightCount: done.filter(({ r, i }) => r.groupChoice === this.questions[i].correct).length,
                          questions: done.map(({ r, i }) => ({
                              prompt: this.questions[i].prompt,
                              correct: this.questions[i].options[this.questions[i].correct],
                              rightCount: r.rightCount,
                              answeredCount: r.answeredCount,
                              groupRight: r.groupChoice === this.questions[i].correct,
                          })),
                      }
                    : null,
        };
    }
}
