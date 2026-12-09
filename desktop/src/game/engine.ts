/**
 * Group game ("play together"): a host runs a quiz on one screen and players on the same network vote from their own
 * phones or laptops, in a browser. This is the host's game logic. The network part (an HTTP server with
 * Server-Sent Events) only carries player messages here and broadcasts `publicState()` to every player.
 * docs/GROUP_GAME.md describes the protocol. The Android app has a port of this file (game/GameEngine.kt), and both
 * must produce the same public state; game/fixtures/scenario.json checks it.
 *
 * - Players join with a name, in the lobby or later (they start on 0). The first player to join is the game's host: from
 *   their phone they can set the time per question, start, end a question early, move on, end the game, and hand the
 *   host role to another player. If the host is removed, the next player (in joining order) takes over. The device
 *   running the app can do all of this too.
 * - Each question runs for `durationMs`. A player's first answer counts. The question ends when time is up or everyone
 *   has answered, and the host can end it early. The reveal and the leaderboard move on by themselves after
 *   AUTO_ADVANCE_MS (30 s), or sooner when the host says so. The host can hold the reveal or leaderboard (to talk
 *   the question through): it then stays until the host moves on, or lets it run again with the time it had left.
 * - The reveal shows the right answer, how many voted for each option, and the group's choice (the most-voted option;
 *   null on a tie). The group is right when its choice is the right answer.
 * - Points for a right answer: 1000 for an instant answer, down to 500 at the last moment, plus 100 for each answer in
 *   a row after the first (at most +500). A wrong answer or none scores 0 and ends the streak.
 * - The correct answer is never in the state while a question is open, so it cannot be read from the page.
 *
 * Pure: no imports, no TypeScript-only syntax, so node can load it for the tests.
 */

export const GAME_PROTOCOL = 2;
export const DEFAULT_DURATION_MS = 30_000;
/** The reveal and the leaderboard move on by themselves after this long. */
export const AUTO_ADVANCE_MS = 30_000;
/** Times per question the host can choose. */
export const DURATIONS = [10_000, 20_000, 30_000, 60_000];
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
    /** Time until the reveal or leaderboard moves on by itself; 0 in other phases and while held. */
    nextInMs: number;
    /** The host is holding the reveal or leaderboard (for discussion): it won't move on by itself. */
    held: boolean;
    /** The player who controls the game from their phone (the first to join), or null with no players. */
    hostId: string | null;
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
    /** At the end: every question played, for reviewing (right answer, votes, explanation, each player's answer). */
    summary: { groupRightCount: number; questions: ReviewQuestion[] } | null;
};

export type ReviewQuestion = {
    prompt: string;
    topic: string;
    options: string[];
    correctIndex: number;
    /** The right answer's text. */
    correct: string;
    counts: number[];
    groupChoice: number | null;
    groupRight: boolean;
    rightCount: number;
    answeredCount: number;
    explanation: string;
    sayIt: string | null;
    /** Each player's choice (players who did not answer are absent). */
    answers: Record<string, number>;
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
    /** The quiz being played; `load` replaces it with the next one, in the same lobby. */
    title: string;
    questions: GameQuestion[];
    durationMs: number;
    phase: GamePhase = 'lobby';
    q = -1;
    hostId: string | null = null;
    private startedAt = 0;
    /** When the reveal or the leaderboard started (for moving on by itself). */
    private phaseAt = 0;
    /** The reveal or leaderboard is held, and how long it had left to run when it was. */
    held = false;
    private heldLeft = 0;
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
        this.hostId ??= id;
        return name;
    }

    /** Removes a player. A removed host is replaced by the next player in joining order. */
    remove(id: string) {
        this.players.delete(id);
        if (this.hostId === id) this.hostId = this.players.keys().next().value ?? null;
    }

    /**
     * The next quiz, in the same room: everyone stays in, back in the lobby with scores at 0, with the same host and
     * time per question. Players don't need to join again.
     */
    load(title: string, questions: GameQuestion[]) {
        this.title = title;
        this.questions = questions;
        this.phase = 'lobby';
        this.held = false;
        this.q = -1;
        this.results = [];
        for (const p of this.players.values()) {
            p.score = 0;
            p.streak = 0;
            p.answers.clear();
            p.points.clear();
        }
    }

    /** Makes another player the host. */
    transferHost(to: string): boolean {
        if (!this.players.has(to)) return false;
        this.hostId = to;
        return true;
    }

    setDuration(ms: number): boolean {
        if (this.phase !== 'lobby' || !DURATIONS.includes(ms)) return false;
        this.durationMs = ms;
        return true;
    }

    /**
     * A control from a player's phone. Any player can leave (the app's in-app player does when its Leave is tapped);
     * the rest count from the host only. Actions: start, reveal (end the question now), next, end, hold and resume (the
     * reveal or leaderboard), transfer (`arg`: the new host's ID), duration (`arg`: milliseconds). Returns whether
     * anything changed.
     */
    control(id: string, action: string, arg: string | number | null, now: number): boolean {
        if (action === 'leave') {
            if (!this.players.has(id)) return false;
            this.remove(id);
            return true;
        }
        if (id !== this.hostId) return false;
        const before = `${this.phase}/${this.q}/${this.hostId}/${this.durationMs}/${this.held}`;
        if (action === 'start') this.start(now);
        else if (action === 'reveal') this.reveal(now);
        else if (action === 'next') this.next(now);
        else if (action === 'end') this.finish(now);
        else if (action === 'hold') this.hold(true, now);
        else if (action === 'resume') this.hold(false, now);
        else if (action === 'transfer') this.transferHost(String(arg));
        else if (action === 'duration') this.setDuration(Number(arg));
        else return false;
        return before !== `${this.phase}/${this.q}/${this.hostId}/${this.durationMs}/${this.held}`;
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
        this.held = false;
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
    reveal(now: number) {
        if (this.phase !== 'question') return;
        this.phaseAt = now;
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
        this.held = false;
        if (this.phase === 'reveal') {
            this.phase = this.q + 1 >= this.questions.length ? 'end' : 'leaderboard';
            this.phaseAt = now;
        } else if (this.phase === 'leaderboard') this.open(this.q + 1, now);
    }

    /** Time until the reveal or the leaderboard moves on by itself (0 in other phases). */
    nextInMs(now: number): number {
        if (this.held) return 0;
        return this.phase === 'reveal' || this.phase === 'leaderboard' ? Math.max(0, AUTO_ADVANCE_MS - (now - this.phaseAt)) : 0;
    }

    /** The reveal or the leaderboard has been shown for AUTO_ADVANCE_MS: time to move on. */
    shouldAdvance(now: number): boolean {
        return (this.phase === 'reveal' || this.phase === 'leaderboard') && !this.held && this.nextInMs(now) <= 0;
    }

    /**
     * Holds the reveal or leaderboard so it doesn't move on by itself (time to talk the question through), or lets it
     * run again with the time it had left. Moving on (next or end) also ends the hold.
     */
    hold(on: boolean, now: number) {
        if (this.phase !== 'reveal' && this.phase !== 'leaderboard') return;
        if (on && !this.held) {
            this.heldLeft = this.nextInMs(now);
            this.held = true;
        } else if (!on && this.held) {
            this.held = false;
            this.phaseAt = now - (AUTO_ADVANCE_MS - this.heldLeft);
        }
    }

    /** Ends the game early (after the current reveal, or straight away). */
    finish(now: number) {
        if (this.phase === 'question') this.reveal(now);
        this.phase = 'end';
        this.held = false;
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
            nextInMs: this.nextInMs(now),
            held: this.held,
            hostId: this.hostId,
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
                          questions: done.map(({ r, i }) => {
                              const q = this.questions[i];
                              const answers: Record<string, number> = {};
                              for (const p of this.players.values()) {
                                  const a = p.answers.get(i);
                                  if (a) answers[p.id] = a.choice;
                              }
                              return {
                                  prompt: q.prompt,
                                  topic: q.topic,
                                  options: q.options,
                                  correctIndex: q.correct,
                                  correct: q.options[q.correct],
                                  counts: r.counts,
                                  groupChoice: r.groupChoice,
                                  groupRight: r.groupChoice === q.correct,
                                  rightCount: r.rightCount,
                                  answeredCount: r.answeredCount,
                                  explanation: q.explanation,
                                  sayIt: q.sayIt,
                                  answers,
                              };
                          }),
                      }
                    : null,
        };
    }
}
