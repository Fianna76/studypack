/**
 * Speed reading (RSVP): words flashed one at a time at a fixed point. A port of the Android app's core/rsvp module
 * (Tokenizer, TokenizedText, OptimalRecognitionPoint, Pacing). Pure functions with no imports or TypeScript-only syntax,
 * so node can load it directly for tests.
 */

/** The kind of boundary after a word, which sets how long the reader pauses on it. */
export type Pause = 'none' | 'clause' | 'sentence' | 'paragraph';

export type RsvpWord = {
    text: string;
    /** UTF-16 range [orpStart, orpEnd) of the optimal recognition point (the letter the eye fixates on). */
    orpStart: number;
    orpEnd: number;
    pause: Pause;
    letterCount: number;
    hasDigits: boolean;
};

export type TokenizedText = {
    words: RsvpWord[];
    /** Ascending word indexes where sentences start (contains 0 when not empty). */
    sentenceStarts: number[];
    /** Ascending word indexes where paragraphs start (contains 0 when not empty). */
    paragraphStarts: number[];
};

export const WPM = { min: 100, max: 1000, step: 25, default: 300 };

export function clampWpm(wpm: number): number {
    return Math.min(WPM.max, Math.max(WPM.min, Math.round(wpm)));
}

/** Snaps to the slider's 25 wpm steps. */
export function snapWpm(wpm: number): number {
    return clampWpm(Math.round(wpm / WPM.step) * WPM.step);
}

const EM_DASH = '—';
const EN_DASH = '–';
const WHITESPACE = /[\s​]+/u;
const LETTER_OR_DIGIT = /[\p{L}\p{N}]/u;
const DIGIT = /\p{Nd}/u;
const LOWER = /\p{Ll}/u;
const COMBINING = /\p{M}/u;
const INITIAL = /^\p{L}\.$/u;
const DOTTED_ABBREVIATION = /^(\p{L}\.){2,}$/u;
const SENTENCE_TERMINATORS = new Set(['.', '!', '?', '…', '‽', '。', '！', '？']);
const CLAUSE_TERMINATORS = new Set([',', ';', ':', EM_DASH, EN_DASH, '‒', '，', '、', '；', '：']);
const CLOSING = new Set(['"', "'", '”', '’', '»', '›', ')', ']', '}']);
const ABBREVIATIONS = new Set(
    (
        'mr mrs ms mx dr prof sr jr st mt ft vs cf approx vol vols fig figs p pp ch chap ed eds gen col capt lt sgt cpl maj rev ' +
        'hon gov sen rep pres esq dept jan feb mar apr jun jul aug sep sept oct nov dec'
    ).split(' '),
);

/** Whitespace-separated tokens; "--" becomes an em dash and "word—word" splits after the dash. */
export function splitWords(paragraph: string): string[] {
    const out: string[] = [];
    for (const raw of paragraph.split(WHITESPACE)) {
        if (!raw) continue;
        const token = raw.replace(/--/g, EM_DASH);
        let start = 0;
        for (let i = 0; i < token.length; i++) {
            const c = token[i];
            if ((c === EM_DASH || c === EN_DASH) && i > start && i + 1 < token.length) {
                out.push(token.slice(start, i + 1));
                start = i + 1;
            }
        }
        out.push(token.slice(start));
    }
    return out;
}

export function countWords(paragraph: string): number {
    return splitWords(paragraph).length;
}

/** Spritz-style: the fixation point moves right by one letter every four letters. */
export function orpOffsetForLength(length: number): number {
    if (length <= 1) return 0;
    if (length <= 5) return 1;
    if (length <= 9) return 2;
    if (length <= 13) return 3;
    return 4;
}

/** The [start, end) UTF-16 range of a word's optimal recognition point. Punctuation does not shift it. */
export function orpRange(word: string): [number, number] {
    if (!word) return [0, 0];
    const letters: number[] = [];
    const points: number[] = [];
    for (let i = 0; i < word.length; ) {
        const cp = word.codePointAt(i)!;
        const ch = String.fromCodePoint(cp);
        points.push(i);
        if (LETTER_OR_DIGIT.test(ch)) letters.push(i);
        i += ch.length;
    }
    const start = letters.length ? letters[orpOffsetForLength(letters.length)] : points[Math.floor(points.length / 2)];
    let end = start + String.fromCodePoint(word.codePointAt(start)!).length;
    while (end < word.length) {
        const ch = String.fromCodePoint(word.codePointAt(end)!);
        if (!COMBINING.test(ch)) break;
        end += ch.length;
    }
    return [start, end];
}

function trimEndClosing(s: string): string {
    let end = s.length;
    while (end > 0 && CLOSING.has(s[end - 1])) end--;
    return s.slice(0, end);
}

function isAbbreviation(coreWithPeriod: string): boolean {
    let i = 0;
    while (i < coreWithPeriod.length && !LETTER_OR_DIGIT.test(coreWithPeriod[i])) i++;
    const word = coreWithPeriod.slice(i);
    if (INITIAL.test(word) || DOTTED_ABBREVIATION.test(word)) return true;
    return ABBREVIATIONS.has(word.slice(0, -1).toLowerCase());
}

function boundaryAfter(token: string, next: string): Pause {
    const core = trimEndClosing(token);
    const last = core[core.length - 1];
    if (last === undefined) return 'none';
    if (SENTENCE_TERMINATORS.has(last)) {
        if (last === '.' && isAbbreviation(core)) return 'none';
        const firstLetter = [...next].find((c) => LETTER_OR_DIGIT.test(c));
        if (firstLetter && LOWER.test(firstLetter)) return 'clause';
        return 'sentence';
    }
    if (CLAUSE_TERMINATORS.has(last)) return 'clause';
    return 'none';
}

function makeWord(text: string, pause: Pause): RsvpWord {
    const [orpStart, orpEnd] = orpRange(text);
    let letterCount = 0;
    let hasDigits = false;
    for (const ch of text) {
        if (LETTER_OR_DIGIT.test(ch)) letterCount++;
        if (DIGIT.test(ch)) hasDigits = true;
    }
    return { text, orpStart, orpEnd, pause, letterCount, hasDigits };
}

export function tokenize(paragraphs: string[]): TokenizedText {
    const words: RsvpWord[] = [];
    const sentenceStarts: number[] = [];
    const paragraphStarts: number[] = [];
    for (const paragraph of paragraphs) {
        const tokens = splitWords(paragraph);
        if (!tokens.length) continue;
        paragraphStarts.push(words.length);
        sentenceStarts.push(words.length);
        tokens.forEach((token, i) => {
            const pause = i === tokens.length - 1 ? 'paragraph' : boundaryAfter(token, tokens[i + 1]);
            words.push(makeWord(token, pause));
            if (pause === 'sentence') sentenceStarts.push(words.length);
        });
    }
    return { words, sentenceStarts, paragraphStarts };
}

/** The largest start ≤ index (0 when none). */
function floorOf(starts: number[], index: number): number {
    let lo = 0;
    let hi = starts.length - 1;
    let found = starts.length ? starts[0] : 0;
    while (lo <= hi) {
        const mid = (lo + hi) >> 1;
        if (starts[mid] <= index) {
            found = starts[mid];
            lo = mid + 1;
        } else hi = mid - 1;
    }
    return found;
}

/** The smallest start > index, or null. */
function higherOf(starts: number[], index: number): number | null {
    for (const s of starts) if (s > index) return s;
    return null;
}

export function sentenceStartOf(text: TokenizedText, index: number): number {
    return floorOf(text.sentenceStarts, index);
}

export function nextSentenceStart(text: TokenizedText, index: number): number | null {
    return higherOf(text.sentenceStarts, index);
}

/** Word ranges [start, end) of the paragraphs, for showing the text. */
export function paragraphRanges(text: TokenizedText): [number, number][] {
    return text.paragraphStarts.map((s, i) => [s, text.paragraphStarts[i + 1] ?? text.words.length]);
}

const RAMP_UP = [2.0, 1.6, 1.3, 1.1];
const AVERAGE_SMART_MULTIPLIER = 1.2;

/** How much longer than the base interval a word stays on screen: pauses, long words, numbers. */
export function multiplier(word: RsvpWord): number {
    let m = word.pause === 'none' ? 1 : word.pause === 'clause' ? 1.5 : word.pause === 'sentence' ? 2.1 : 2.6;
    const extra = word.letterCount - 7;
    if (extra > 0) m += Math.min(extra * 0.08, 0.6);
    if (word.hasDigits) m += 0.3;
    return m;
}

/** Milliseconds `word` stays on screen at `wpm`; `shown` is how many words since playback (re)started. */
export function durationMs(word: RsvpWord, wpm: number, shown: number = Infinity): number {
    return Math.round((60_000 / Math.max(1, wpm)) * multiplier(word) * (RAMP_UP[shown] ?? 1));
}

/** Approximate time to read `words` words at `wpm`. */
export function estimateMs(words: number, wpm: number): number {
    return Math.round((words * 60_000 * AVERAGE_SMART_MULTIPLIER) / Math.max(1, wpm));
}
