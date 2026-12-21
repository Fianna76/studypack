/**
 * Study packs: module question banks in the StudyPack format, and quiz sessions over them. Pure functions; the only import is
 * the diagram reader (diagram.ts), so `node tests/study.test.mjs` can load this file directly. Shared with studyreels
 * (app/src/local/study.ts there); keep the two in step.
 *
 * A study pack (`<CODE>-<slug>.studypack.json`, made by the study-pack-builder skill) holds a module's single-answer multiple
 * choice questions, grouped by topic, each with three distractors, an explanation, and optionally a model answer, a "say it"
 * line, a source, tags and a variant group. Text may hold LaTeX formulas ($…$ inline, $$…$$ on their own line).
 *
 * This file is a port of the StudyPack Android app's quiz engine:
 * - `parsePack` reads and validates a pack, collecting every problem (errors refuse the pack; warnings don't).
 * - `buildSession` picks a session: stratified across topics for fixed lengths, each variant group as one slot, weak spots
 *   (most missed) and marked for revision (skipped with "Don't know"). All randomness comes from a seeded generator.
 * - `scoreSession` scores it, counting "Don't know" apart from wrong answers.
 * - `recordAnswer` / `recordDontKnow` update a question's history (the weak-spot rule of the web quiz).
 * - `parseMath` / `mathToPlain` split text into text and formulas, and read formulas aloud as plain text.
 */

import { AGAIN, type Confidence, DUE_LIMIT, dueCount, dueQuestions, grade, interleave, isKnown, reviewed } from './recall.ts';
import { checkView, readDiagram, readView, type Diagram, type QuestionDiagrams } from './diagram.ts';
import {
    CALCULATION_TAG,
    DIAGRAM_TAG,
    MEMORISATION_TAG,
    memoriseQuestions,
    readMemorise,
    type MemoriseItem,
} from './memorise.ts';

// ---------------------------------------------------------------------------------------------
// The pack format (studypack-mcq, schema version 1)

export const PACK_FORMAT = 'studypack-mcq';
export const PACK_SCHEMA_VERSION = 1;
export const PACK_MAX_BYTES = 5 * 1024 * 1024;

export const PACK_LIMITS = {
    title: 80,
    description: 300,
    topicName: 40,
    prompt: 400,
    correct: 160,
    explanation: 1200,
};
export const DEMO_ASKED_TAG = 'demo-asked';
const DEFAULT_DIFFICULTY = 2;
const LENGTH_BIAS_MIN_QUESTIONS = 10;
const LENGTH_BIAS_THRESHOLD = 0.4;

export type PackInfo = {
    id: string;
    title: string;
    moduleCode: string;
    moduleName?: string;
    version: string;
    created: string;
    description?: string;
    /** File names of the companion overview PDFs. */
    notes: string[];
};

export type StudyTopic = { id: string; name: string; description?: string };

export type StudyQuestion = {
    packId: string;
    id: string;
    topicId: string;
    difficulty: number;
    prompt: string;
    correct: string;
    distractors: string[];
    explanation: string;
    modelAnswer?: string;
    sayIt?: string;
    /** Questions sharing a group are pre-computed variants of one calculation; one is used per session. */
    variantGroup?: string;
    source?: string;
    tags: string[];
    /** The question's diagrams, already resolved from the pack's `diagrams` and the question's views. */
    diagrams?: QuestionDiagrams;
    /** The memorisation item the question tests (generated questions always have one). */
    memoriseId?: string;
    /** Why each distractor is wrong, in the same order as `distractors` (shown after that option is chosen). */
    distractorWhy?: string[];
    /** What the question tests: 'recall', 'understand', 'apply' or 'process'. */
    level?: string;
};

export const LEVEL_RECALL = 'recall';
export const LEVELS = [LEVEL_RECALL, 'understand', 'apply', 'process'];

/** Asks for understanding, application or a process rather than a remembered fact. */
export function testsUnderstanding(q: StudyQuestion): boolean {
    return !!q.level && q.level !== LEVEL_RECALL;
}

/** Why the answer at `answerIndex` (into answersOf: 0 is right) is wrong, if the pack says. */
export function whyWrong(q: StudyQuestion, answerIndex: number): string | null {
    if (answerIndex <= 0) return null;
    return q.distractorWhy?.[answerIndex - 1] || null;
}

/** `diagrams` is the pack's diagram list (optional; packs from before diagrams have none). */
export type StudyPack = {
    info: PackInfo;
    topics: StudyTopic[];
    questions: StudyQuestion[];
    diagrams?: Diagram[];
    /** Items for the memorisation helper (optional), diagrams already applied. */
    memorise?: MemoriseItem[];
};

export type Severity = 'error' | 'warning' | 'info';
export type PackIssue = {
    severity: Severity;
    message: string;
    questionId?: string;
    field?: string;
};
export type PackParseResult = { pack: StudyPack | null; issues: PackIssue[] };

/** `packId/questionId`: unique across packs (question IDs are only unique within their pack). */
export function studyKey(q: { packId: string; id: string }): string {
    return `${q.packId}/${q.id}`;
}

/** The four answers in pack order: the correct one first, then the distractors. */
export function answersOf(q: StudyQuestion): string[] {
    return [q.correct, ...q.distractors];
}

export function isDemoAsked(q: StudyQuestion): boolean {
    return q.tags.includes(DEMO_ASKED_TAG);
}

/** Tests a memorisation item: linked to one, or tagged `memorisation`. */
export function isMemorisation(q: StudyQuestion): boolean {
    return !!q.memoriseId || q.tags.includes(MEMORISATION_TAG);
}

/** Tagged `calculation`, or one of a calculation's pre-computed variants. */
export function isCalculation(q: StudyQuestion): boolean {
    return q.tags.includes(CALCULATION_TAG) || (!!q.variantGroup && !isMemorisation(q));
}

/** Kinds of question that quiz setup can leave out. */
export type QuizCategory = 'memorisation' | 'calculation' | 'diagram';
export const QUIZ_CATEGORIES: QuizCategory[] = ['memorisation', 'calculation', 'diagram'];
export const QUIZ_CATEGORY_NAMES: Record<QuizCategory, string> = {
    memorisation: 'Memorisation',
    calculation: 'Calculations',
    diagram: 'Diagrams',
};

export function inCategory(q: StudyQuestion, c: QuizCategory): boolean {
    if (c === 'memorisation') return isMemorisation(q);
    if (c === 'calculation') return isCalculation(q);
    return !!q.diagrams || q.tags.includes(DIAGRAM_TAG);
}

const PACK_ID = /^[a-z0-9-]{3,64}$/;
const SLUG = /^[a-z0-9][a-z0-9_-]*$/;
const VERSION =
    /^v?(\d{1,9})(?:\.(\d{1,9}))?(?:\.(\d{1,9}))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$/;
const ISO_DATE = /^\d{4}-\d{2}-\d{2}/;

const str = (x: unknown): string | undefined =>
    typeof x === 'string' && x.trim() ? x.trim() : undefined;
const strList = (x: unknown): string[] | undefined =>
    Array.isArray(x)
        ? x.map((v) => (typeof v === 'string' ? v.trim() : '')).filter((v) => v)
        : undefined;

/** Compares semantic versions: negative, zero or positive. Unparseable versions compare as equal. */
export function compareVersions(a: string, b: string): number {
    const pa = VERSION.exec(a.trim());
    const pb = VERSION.exec(b.trim());
    if (!pa || !pb) return 0;
    for (let i = 1; i <= 3; i++) {
        const d = Number(pa[i] ?? 0) - Number(pb[i] ?? 0);
        if (d !== 0) return d;
    }
    const xa = pa[4];
    const xb = pb[4];
    if (xa === xb) return 0;
    if (xa === undefined) return 1;
    if (xb === undefined) return -1;
    const la = xa.split('.');
    const lb = xb.split('.');
    for (let i = 0; i < Math.min(la.length, lb.length); i++) {
        const na = /^\d+$/.test(la[i]) ? Number(la[i]) : NaN;
        const nb = /^\d+$/.test(lb[i]) ? Number(lb[i]) : NaN;
        let d: number;
        if (!Number.isNaN(na) && !Number.isNaN(nb)) d = na - nb;
        else if (!Number.isNaN(na)) d = -1;
        else if (!Number.isNaN(nb)) d = 1;
        else d = la[i] < lb[i] ? -1 : la[i] > lb[i] ? 1 : 0;
        if (d !== 0) return d;
    }
    return la.length - lb.length;
}

/**
 * Reads a pack from its JSON text (or an already parsed object). Unknown fields are ignored, so packs from newer generators
 * still load. Missing or invalid required fields are errors and refuse the pack; over-long text, lone variant groups, broken
 * formulas and a guessable "the right answer is the longest" pattern are warnings. Messages name the field and question.
 */
export function parsePack(input: string | unknown): PackParseResult {
    let root: any = input;
    if (typeof input === 'string') {
        if (input.length > PACK_MAX_BYTES)
            return fail(
                `The file is over ${PACK_MAX_BYTES / 1024 / 1024} MB. Split it into smaller packs.`,
            );
        try {
            root = JSON.parse(input.replace(/^﻿/, ''));
        } catch (e) {
            return fail(`This is not valid JSON: ${(e as Error).message}`);
        }
    }
    if (!root || typeof root !== 'object' || Array.isArray(root))
        return fail('This is not a study pack: the top level must be a JSON object.');
    if (root.format !== PACK_FORMAT) {
        const found = typeof root.format === 'string' ? `found "${root.format}"` : 'it is missing';
        return fail(
            `This is not a study pack: "format" must be "${PACK_FORMAT}" (${found}).`,
            'format',
        );
    }
    const schema = root.schemaVersion;
    if (typeof schema !== 'number' || !Number.isInteger(schema))
        return fail(
            `"schemaVersion" is missing or not a whole number. Set it to ${PACK_SCHEMA_VERSION}.`,
            'schemaVersion',
        );
    if (schema > PACK_SCHEMA_VERSION)
        return fail(
            `This pack uses schema version ${schema}, but this app reads version ${PACK_SCHEMA_VERSION}. Update the app.`,
            'schemaVersion',
        );
    if (schema < 1)
        return fail(
            `"schemaVersion" must be ${PACK_SCHEMA_VERSION} (found ${schema}).`,
            'schemaVersion',
        );

    const issues: PackIssue[] = [];
    const error = (message: string, field?: string, questionId?: string) =>
        issues.push({ severity: 'error', message, field, questionId });
    const warning = (message: string, field?: string, questionId?: string) =>
        issues.push({ severity: 'warning', message, field, questionId });

    // pack
    let info: PackInfo | null = null;
    const p = root.pack;
    if (!p || typeof p !== 'object') {
        error(
            'The "pack" block is missing. Add it with id, title, moduleCode, version and created.',
            'pack',
        );
    } else {
        const id = typeof p.id === 'string' ? p.id.trim() : '';
        if (!id)
            error(
                'pack.id is missing. Give the pack a lowercase ID such as "ee5105-ecg-amp".',
                'pack.id',
            );
        else if (!PACK_ID.test(id))
            error(
                `pack.id "${id}" must be 3 to 64 lowercase letters, digits or hyphens (for example "ee5105-ecg-amp").`,
                'pack.id',
            );
        const title = str(p.title);
        if (!title) error('pack.title is missing. Add a short title for the pack.', 'pack.title');
        else if (title.length > PACK_LIMITS.title)
            warning(
                `pack.title is ${title.length} characters; keep it to ${PACK_LIMITS.title}.`,
                'pack.title',
            );
        const moduleCode = str(p.moduleCode);
        if (!moduleCode)
            error(
                'pack.moduleCode is missing. Add the module code, for example "EE5105".',
                'pack.moduleCode',
            );
        const version = str(p.version);
        if (!version)
            error('pack.version is missing. Use a version such as "1.0.0".', 'pack.version');
        else if (!VERSION.test(version))
            error(
                `pack.version "${version}" is not a version number. Use MAJOR.MINOR.PATCH, for example "1.0.0".`,
                'pack.version',
            );
        const created = str(p.created);
        if (!created)
            error(
                'pack.created is missing. Add the date the pack was made, for example "2026-11-18".',
                'pack.created',
            );
        else if (!ISO_DATE.test(created))
            warning(`pack.created "${created}" is not an ISO date (YYYY-MM-DD).`, 'pack.created');
        const description = str(p.description);
        if (description && description.length > PACK_LIMITS.description) {
            warning(
                `pack.description is ${description.length} characters; keep it to ${PACK_LIMITS.description}.`,
                'pack.description',
            );
        }
        if (
            id &&
            PACK_ID.test(id) &&
            title &&
            moduleCode &&
            version &&
            VERSION.test(version) &&
            created
        ) {
            info = {
                id,
                title,
                moduleCode,
                moduleName: str(p.moduleName),
                version,
                created,
                description,
                notes: [...new Set(strList(p.notes) ?? [])],
            };
        }
    }

    // topics
    const topics: StudyTopic[] = [];
    if (!Array.isArray(root.topics) || root.topics.length === 0) {
        error(
            '"topics" is missing or empty. Add at least one topic with an id and a name.',
            'topics',
        );
    } else {
        const seen = new Set<string>();
        root.topics.forEach((t: any, i: number) => {
            const id = typeof t?.id === 'string' ? t.id.trim() : '';
            const name = str(t?.name);
            const label = id ? `Topic "${id}"` : `Topic #${i + 1}`;
            if (!id)
                error(
                    `${label} has no id. Give it a lowercase slug such as "cmrr".`,
                    'topics[].id',
                );
            else if (!SLUG.test(id))
                error(
                    `${label}: the id must be lowercase letters, digits, hyphens or underscores.`,
                    'topics[].id',
                );
            else if (seen.has(id))
                error(`${label} appears more than once. Topic IDs must be unique.`, 'topics[].id');
            if (!name)
                error(
                    `${label} has no name. Add a short name to show on its chip.`,
                    'topics[].name',
                );
            else if (name.length > PACK_LIMITS.topicName)
                warning(
                    `${label}'s name is ${name.length} characters; keep it to ${PACK_LIMITS.topicName}.`,
                    'topics[].name',
                );
            if (id && name && !seen.has(id))
                topics.push({ id, name, description: str(t.description) });
            if (id) seen.add(id);
        });
    }
    const topicIds = new Set(topics.map((t) => t.id));

    // diagrams: every problem is a warning; a diagram that can't be drawn is left out, never the pack.
    const diagrams: Diagram[] = [];
    if (root.diagrams !== undefined && root.diagrams !== null) {
        if (!Array.isArray(root.diagrams)) warning('"diagrams" must be a list; the diagrams are left out.', 'diagrams');
        else {
            const seenDiagrams = new Set<string>();
            for (const raw of root.diagrams) {
                const problems: string[] = [];
                const d = readDiagram(raw, problems);
                for (const m of problems) warning(m.charAt(0).toUpperCase() + m.slice(1), 'diagrams');
                if (!d) continue;
                if (seenDiagrams.has(d.id)) {
                    warning(`Diagram "${d.id}" appears more than once; only the first is used.`, 'diagrams[].id');
                    continue;
                }
                seenDiagrams.add(d.id);
                diagrams.push(d);
            }
        }
    }
    const diagramById = new Map(diagrams.map((d) => [d.id, d]));

    // memorisation items: problems are warnings; a bad item is left out, never the pack.
    const memoriseProblems: string[] = [];
    const memorise = readMemorise(root.memorise, topics.map((t) => t.id), diagramById, memoriseProblems, mathProblems);
    for (const m of memoriseProblems) warning(m.charAt(0).toUpperCase() + m.slice(1), 'memorise');
    const memoriseIds = new Set(memorise.map((m) => m.id));

    // questions
    const questions: StudyQuestion[] = [];
    if (!Array.isArray(root.questions) || root.questions.length === 0) {
        // A pack of only memorisation items is fine: its questions are generated.
        if (!memorise.length) error('"questions" is missing or empty. A pack needs at least one question.', 'questions');
    } else {
        const ids = new Set<string>();
        root.questions.forEach((q: any, i: number) => {
            if (!q || typeof q !== 'object') {
                error(`Question #${i + 1} is not an object.`, 'questions');
                return;
            }
            const id = typeof q.id === 'string' && q.id.trim() ? q.id.trim() : undefined;
            const name = id ? `Question ${id}` : `Question #${i + 1}`;
            const before = issues.filter((x) => x.severity === 'error').length;
            const err = (message: string, field: string) => error(`${name}: ${message}`, field, id);
            const warn = (message: string, field: string) =>
                warning(`${name}: ${message}`, field, id);

            if (!id)
                err(
                    'the id is missing. Give every question a unique ID that stays the same between versions.',
                    'questions[].id',
                );
            else if (ids.has(id))
                err(
                    'the ID is used by more than one question. Question IDs must be unique.',
                    'questions[].id',
                );
            else ids.add(id);

            const topic = str(q.topic);
            if (!topic)
                err('the topic is missing. Set it to one of the topic IDs.', 'questions[].topic');
            else if (!topicIds.has(topic))
                err(
                    `the topic "${topic}" is not in "topics". Add it there or fix the spelling.`,
                    'questions[].topic',
                );

            const type = str(q.type);
            if (!type) err('the type is missing. Set it to "single".', 'questions[].type');
            else if (type !== 'single')
                err(
                    `the type "${type}" is not supported. Only "single" (one correct answer) is.`,
                    'questions[].type',
                );

            let difficulty = DEFAULT_DIFFICULTY;
            if (q.difficulty !== undefined && q.difficulty !== null) {
                if (typeof q.difficulty !== 'number' || !Number.isInteger(q.difficulty))
                    err('difficulty must be a whole number from 1 to 3.', 'questions[].difficulty');
                else if (q.difficulty < 1 || q.difficulty > 3)
                    warn(
                        `difficulty ${q.difficulty} is outside 1 to 3; using ${DEFAULT_DIFFICULTY}.`,
                        'questions[].difficulty',
                    );
                else difficulty = q.difficulty;
            }

            const prompt = str(q.prompt);
            if (!prompt) err('the prompt is empty.', 'questions[].prompt');
            else if (prompt.length > PACK_LIMITS.prompt)
                warn(
                    `the prompt is ${prompt.length} characters; keep it to ${PACK_LIMITS.prompt}.`,
                    'questions[].prompt',
                );

            const correct = str(q.correct);
            if (!correct) err('the correct answer is empty.', 'questions[].correct');
            else if (correct.length > PACK_LIMITS.correct)
                warn(
                    `the correct answer is ${correct.length} characters; keep it to ${PACK_LIMITS.correct}.`,
                    'questions[].correct',
                );

            const distractors = Array.isArray(q.distractors)
                ? q.distractors.map((d: unknown) => (typeof d === 'string' ? d.trim() : ''))
                : [];
            if (!Array.isArray(q.distractors))
                err(
                    'distractors are missing. Add exactly 3 wrong answers.',
                    'questions[].distractors',
                );
            else if (distractors.length !== 3)
                err(
                    `there must be exactly 3 distractors (found ${distractors.length}).`,
                    'questions[].distractors',
                );
            else if (distractors.some((d: string) => !d))
                err('a distractor is empty.', 'questions[].distractors');
            else if (new Set(distractors.map((d: string) => d.toLowerCase())).size !== 3)
                err(
                    'two distractors are the same. All 3 must be different.',
                    'questions[].distractors',
                );
            else if (
                correct &&
                distractors.some((d: string) => d.toLowerCase() === correct.toLowerCase())
            )
                err('a distractor is the same as the correct answer.', 'questions[].distractors');
            for (const d of distractors) {
                if (d.length > PACK_LIMITS.correct)
                    warn(
                        `a distractor is ${d.length} characters; keep answers to ${PACK_LIMITS.correct}.`,
                        'questions[].distractors',
                    );
            }

            const explanation = str(q.explanation);
            if (!explanation)
                err(
                    'the explanation is empty. Explain why the answer is right.',
                    'questions[].explanation',
                );
            else if (explanation.length > PACK_LIMITS.explanation) {
                warn(
                    `the explanation is ${explanation.length} characters; keep it to ${PACK_LIMITS.explanation}.`,
                    'questions[].explanation',
                );
            }

            const texts: [string, string | undefined][] = [
                ['prompt', prompt],
                ['correct answer', correct],
                ['explanation', explanation],
                ['model answer', str(q.modelAnswer)],
                ['say-it line', str(q.sayIt)],
                ...distractors.map((d: string): [string, string] => ['distractor', d]),
            ];
            for (const [label, text] of texts)
                for (const problem of mathProblems(text ?? ''))
                    warn(`in the ${label}, ${problem}.`, 'questions[].math');

            const failed = issues.filter((x) => x.severity === 'error').length > before;
            if (failed || !id || !topic || !prompt || !correct || !explanation || !info) return;
            const qDiagrams = questionDiagrams(q, diagramById, warn);
            const memoriseId = str(q.memorise);
            if (memoriseId && !memoriseIds.has(memoriseId))
                warn(`"memorise" names "${memoriseId}", which is not in the "memorise" list; the link is ignored.`, 'questions[].memorise');
            let distractorWhy: string[] | undefined;
            if (q.distractorWhy !== undefined) {
                const why = Array.isArray(q.distractorWhy)
                    ? q.distractorWhy.map((d: unknown) => (typeof d === 'string' ? d.trim() : ''))
                    : [];
                if (why.length === 3 && why.every((d: string) => !!d)) distractorWhy = why;
                else warn('"distractorWhy" needs 3 non-empty entries, one per distractor; it is ignored.', 'questions[].distractorWhy');
            }
            let level: string | undefined = str(q.level)?.toLowerCase();
            if (level && !LEVELS.includes(level)) {
                warn(`"level" should be one of ${LEVELS.join(', ')}; "${level}" is ignored.`, 'questions[].level');
                level = undefined;
            }
            questions.push({
                packId: info.id,
                id,
                topicId: topic,
                difficulty,
                prompt,
                correct,
                distractors,
                explanation,
                modelAnswer: str(q.modelAnswer),
                sayIt: str(q.sayIt),
                variantGroup: str(q.variantGroup),
                source: str(q.source),
                tags: [...new Set(strList(q.tags) ?? [])],
                ...(qDiagrams ? { diagrams: qDiagrams } : {}),
                ...(memoriseId && memoriseIds.has(memoriseId) ? { memoriseId } : {}),
                ...(distractorWhy ? { distractorWhy } : {}),
                ...(level ? { level } : {}),
            });
        });
    }

    // Cross checks over the valid questions.
    const groups = new Map<string, StudyQuestion[]>();
    for (const q of questions)
        if (q.variantGroup) groups.set(q.variantGroup, [...(groups.get(q.variantGroup) ?? []), q]);
    for (const [group, members] of groups) {
        if (members.length === 1) {
            warning(
                `Variant group "${group}" has only one question (${members[0].id}). Add more variants or remove the group.`,
                'questions[].variantGroup',
                members[0].id,
            );
        }
    }
    const used = new Set(questions.map((q) => q.topicId));
    for (const t of topics)
        if (!used.has(t.id))
            issues.push({
                severity: 'info',
                message: `Topic "${t.name}" has no questions yet.`,
                field: 'topics',
            });
    if (questions.length >= LENGTH_BIAS_MIN_QUESTIONS) {
        const shown = (s: string) => mathToPlain(s).length;
        const longest = questions.filter((q) =>
            q.distractors.every((d) => shown(q.correct) > shown(d)),
        ).length;
        const share = longest / questions.length;
        if (share > LENGTH_BIAS_THRESHOLD) {
            warning(
                `The correct answer is the longest option in ${Math.floor(share * 100)} % of questions, which makes them easy to guess. Balance the answer lengths.`,
                'questions[].correct',
            );
        }
    }

    // Generated after the checks, so they don't count towards the answer-length warning.
    if (info) questions.push(...memoriseQuestions(info.id, memorise, new Set(questions.map((q) => q.id))));

    const hasErrors = issues.some((x) => x.severity === 'error');
    const pack: StudyPack | null = hasErrors || !info ? null : { info, topics, questions };
    if (pack && diagrams.length) pack.diagrams = diagrams;
    if (pack && memorise.length) pack.memorise = memorise;
    return { pack, issues };
}

const OPTION_COUNT = 4;

/**
 * A question's `diagram`, `diagramView`, `optionDiagrams` and `optionCaptions`, resolved against the pack's diagrams.
 * Problems are warnings: the question is still asked, with its text, without the diagram that failed.
 */
function questionDiagrams(
    q: any,
    byId: Map<string, Diagram>,
    warn: (message: string, field: string) => void,
): QuestionDiagrams | undefined {
    let promptId: string | undefined;
    if (q.diagram !== undefined && q.diagram !== null) {
        if (typeof q.diagram === 'string') promptId = q.diagram.trim() || undefined;
        else warn('"diagram" must be a diagram id.', 'questions[].diagram');
    }
    const view = (raw: unknown, fallback: string | undefined, field: string): Diagram | null => {
        const problems: string[] = [];
        const v = readView(raw, fallback, problems);
        const d = v ? byId.get(v.diagram) : undefined;
        if (v && !d) problems.push(`diagram "${v.diagram}" is not in "diagrams".`);
        const shown = v && d ? checkView(d, v, problems) : null;
        for (const m of problems) warn(m, field);
        return shown;
    };
    let prompt: Diagram | undefined;
    if (promptId || (q.diagramView !== undefined && q.diagramView !== null)) {
        prompt = view(q.diagramView, promptId, 'questions[].diagram') ?? undefined;
        if (!prompt) warn('its diagram is not shown; make sure the prompt makes sense without it.', 'questions[].diagram');
    }
    let options: Diagram[] | undefined;
    const o = q.optionDiagrams;
    if (o !== undefined && o !== null) {
        if (!Array.isArray(o))
            warn(`"optionDiagrams" must be a list of ${OPTION_COUNT} diagram views.`, 'questions[].optionDiagrams');
        else if (o.length !== OPTION_COUNT)
            warn(
                `"optionDiagrams" needs ${OPTION_COUNT} entries (correct answer first, then the distractors); found ${o.length}. The answers are shown as text.`,
                'questions[].optionDiagrams',
            );
        else {
            const views = o.map((x: unknown) => view(x, undefined, 'questions[].optionDiagrams'));
            if (views.some((x: Diagram | null) => !x))
                warn('an answer diagram can\'t be drawn, so the answers are shown as text.', 'questions[].optionDiagrams');
            else options = views as Diagram[];
        }
    }
    if (!prompt && !options) return undefined;
    return { ...(prompt ? { prompt } : {}), ...(options ? { options } : {}), optionCaptions: typeof q.optionCaptions === 'boolean' ? q.optionCaptions : true };
}

function fail(message: string, field?: string): PackParseResult {
    return { pack: null, issues: [{ severity: 'error', message, field }] };
}

// ---------------------------------------------------------------------------------------------
// History: what the device remembers about one question

export type StudyHistory = {
    seen: number;
    wrong: number;
    lastAt: number;
    lastCorrect: boolean | null;
    /** Times answered "Don't know" since last answered right: above 0 means marked for revision. */
    dontKnow: number;
    /** Days until predicted recall falls to 90 % (see recall.ts); 0 or missing before the first review. */
    stability?: number;
    /** 1 (easy) to 10 (hard); 0 or missing before the first review. */
    difficulty?: number;
};

export function emptyHistory(): StudyHistory {
    return { seen: 0, wrong: 0, lastAt: 0, lastCorrect: null, dontKnow: 0, stability: 0, difficulty: 0 };
}

/** Marked for revision: answered "Don't know" and not answered right since. Separate from `wrong` (weak spots). */
export function isMarkedForRevision(h: StudyHistory | undefined): boolean {
    return !!h && h.dontKnow > 0;
}

/**
 * Records an answer with the web quiz's weak-spot rule: a wrong answer adds 1 to `wrong`; in tutor mode a right answer takes
 * 1 off (never below 0); `seen` always goes up. A right answer also clears a "Don't know" mark.
 */
export function recordAnswer(
    h: StudyHistory | undefined,
    correct: boolean,
    tutorMode: boolean,
    now: number,
    /** How sure the user said they were, if asked: guesses come back sooner, sure answers later. */
    confidence?: Confidence | null,
): StudyHistory {
    const cur = h ?? emptyHistory();
    return {
        ...reviewed(cur, grade(correct, confidence, isKnown(cur)), now),
        seen: cur.seen + 1,
        wrong: !correct ? cur.wrong + 1 : tutorMode ? Math.max(0, cur.wrong - 1) : cur.wrong,
        lastAt: now,
        lastCorrect: correct,
        dontKnow: correct ? 0 : cur.dontKnow,
    };
}

/** Records a "Don't know": marks the question for revision without counting it as wrong. */
export function recordDontKnow(h: StudyHistory | undefined, now: number): StudyHistory {
    const cur = h ?? emptyHistory();
    return {
        ...cur,
        ...reviewed(cur, AGAIN, now),
        seen: cur.seen + 1,
        dontKnow: cur.dontKnow + 1,
        lastAt: now,
        lastCorrect: false,
    };
}

export type HistoryMap = Record<string, StudyHistory | undefined>;

// ---------------------------------------------------------------------------------------------
// Sessions

/**
 * What a session asks. Setup offers 'mixed' (a number of questions chosen with a slider, spread across topics), 'weak'
 * and 'revise'; the fixed lengths remain for sessions saved before the slider.
 */
export type StudyLength =
    | 'mixed'
    | 'warmup'
    | 'bench'
    | 'mock'
    | 'everything'
    | 'weak'
    | 'revise'
    | 'unanswered'
    | 'due';
/** The choices on the setup screen. 'due': questions whose predicted recall has dropped below 90 %. */
export const SETUP_LENGTHS: StudyLength[] = ['due', 'mixed', 'weak', 'revise', 'unanswered'];
/** Where the slider starts: 20 questions, or all of them if there are fewer. */
export const DEFAULT_COUNT = 20;
export const STUDY_LENGTHS: StudyLength[] = [
    'mixed',
    'warmup',
    'bench',
    'mock',
    'everything',
    'weak',
    'revise',
    'unanswered',
    'due',
];
export const LENGTH_COUNT: Record<StudyLength, number | null> = {
    mixed: null,
    warmup: 12,
    bench: 25,
    mock: 45,
    everything: null,
    weak: 25,
    revise: 45,
    unanswered: null,
    due: 30, // DUE_LIMIT in recall.ts (a literal: the modules import each other)
};

/** "Don't know": the question was skipped, not answered. */
export const DONT_KNOW = -1;

/** A question as asked: `order` lists the answers in display order as indexes into `answersOf(question)` (0 is right). */
export type AskedQuestion = { question: StudyQuestion; order: number[] };

export function optionsOf(a: AskedQuestion): string[] {
    const answers = answersOf(a.question);
    return a.order.map((i) => answers[i]);
}

export function correctIndexOf(a: AskedQuestion): number {
    return a.order.indexOf(0);
}

/** A seeded generator in [0, 1) (mulberry32), so a session is reproducible from its seed. */
export function seededRandom(seed: number): () => number {
    let a = seed >>> 0;
    return () => {
        a = (a + 0x6d2b79f5) >>> 0;
        let t = a;
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

function shuffled<T>(arr: T[], rand: () => number): T[] {
    const a = [...arr];
    for (let i = a.length - 1; i > 0; i--) {
        const k = Math.floor(rand() * (i + 1));
        [a[i], a[k]] = [a[k], a[i]];
    }
    return a;
}

function pick<T>(arr: T[], rand: () => number): T {
    return arr[Math.floor(rand() * arr.length)];
}

/** Questions matching the topic filter (null = all topics) and the demo-asked filter, leaving out excluded kinds. */
export function filterPool(
    questions: StudyQuestion[],
    topicIds: Set<string> | null,
    demoAskedOnly: boolean,
    excluded: ReadonlySet<QuizCategory> = new Set(),
): StudyQuestion[] {
    return questions.filter(
        (q) =>
            (topicIds === null || topicIds.has(q.topicId)) &&
            (!demoAskedOnly || isDemoAsked(q)) &&
            ![...excluded].some((c) => inCategory(q, c)),
    );
}

/** Names a memorisation item across packs (item IDs are only unique within their pack). */
export function memoriseKey(packId: string, itemId: string): string {
    return `${packId}/${itemId}`;
}

/** The questions testing the items `keys` (see memoriseKey): the quiz after a memorisation run. */
export function memorisationPool(questions: StudyQuestion[], keys: ReadonlySet<string>): StudyQuestion[] {
    return questions.filter((q) => !!q.memoriseId && keys.has(memoriseKey(q.packId, q.memoriseId)));
}

/** The pool in slots, in pool order: each question alone, or all instances of a variant group (within its pack) together. */
export function slotsOf(pool: StudyQuestion[]): StudyQuestion[][] {
    const slots = new Map<string, StudyQuestion[]>();
    for (const q of pool) {
        const key = q.variantGroup ? `group:${q.packId}/${q.variantGroup}` : `q:${studyKey(q)}`;
        const slot = slots.get(key);
        if (slot) slot.push(q);
        else slots.set(key, [q]);
    }
    return [...slots.values()];
}

const wrongOf = (h: HistoryMap, q: StudyQuestion) => h[studyKey(q)]?.wrong ?? 0;

export function hasWeakSpots(pool: StudyQuestion[], history: HistoryMap): boolean {
    return pool.some((q) => wrongOf(history, q) > 0);
}

/** No question of the slot has been answered or skipped (answered "Don't know") yet. */
function untouched(slot: StudyQuestion[], history: HistoryMap): boolean {
    return slot.every((q) => {
        const h = history[studyKey(q)];
        return !h || (h.seen === 0 && h.dontKnow === 0);
    });
}

/** True if any question in the pool has never been answered or skipped. */
export function hasNotYetAnswered(pool: StudyQuestion[], history: HistoryMap): boolean {
    return slotsOf(pool).some((s) => untouched(s, history));
}

export function hasMarkedForRevision(pool: StudyQuestion[], history: HistoryMap): boolean {
    return pool.some((q) => isMarkedForRevision(history[studyKey(q)]));
}

/** How many questions a session of `length` would have (variant groups count once). */
export function sessionSize(
    pool: StudyQuestion[],
    length: StudyLength,
    history: HistoryMap,
    /** The number of questions for 'mixed' (the slider); all when omitted. */
    count?: number,
    now: number = Date.now(),
): number {
    const slots = slotsOf(pool);
    if (length === 'due') return Math.min(DUE_LIMIT, dueCount(pool, history, now));
    const limit = (length === 'mixed' ? count : LENGTH_COUNT[length]) ?? slots.length;
    if (length === 'weak')
        return Math.min(limit, slots.filter((s) => s.some((q) => wrongOf(history, q) > 0)).length);
    if (length === 'revise')
        return Math.min(
            limit,
            slots.filter((s) => s.some((q) => isMarkedForRevision(history[studyKey(q)]))).length,
        );
    if (length === 'unanswered') return slots.filter((s) => untouched(s, history)).length;
    return Math.min(limit, slots.length);
}

/**
 * Builds a session:
 * - fixed lengths: a stratified round-robin. Group by topic, shuffle each group and the topic order, take one per topic in
 *   turn until the length, then shuffle, so a short session still covers every topic;
 * - everything: the whole pool, shuffled;
 * - weak: missed slots ranked by `wrong / seen` (ties by `wrong`), top 25;
 * - revise: slots marked "Don't know", most-marked first (ties: longest ago first), up to 45, asking the variant that was skipped;
 * - unanswered: every slot not yet answered or skipped, spread across topics.
 * Each variant group fills one slot with one instance. Answers are shuffled (Fisher–Yates) per question.
 */
export function buildSession(
    pool: StudyQuestion[],
    length: StudyLength,
    history: HistoryMap,
    rand: () => number,
    /** The number of questions for 'mixed' (the slider); all when omitted. */
    count?: number,
    now: number = Date.now(),
    /** Interleave topics so the same one never comes twice in a row (always for 'due'). */
    mixTopics = false,
): AskedQuestion[] {
    const slots = slotsOf(pool);
    let chosen: StudyQuestion[];
    if (length === 'due') {
        chosen = dueQuestions(pool, history, now, rand);
    } else if (length === 'everything') {
        chosen = shuffled(
            slots.map((s) => pick(s, rand)),
            rand,
        );
    } else if (length === 'weak') {
        chosen = slots
            .map((slot) => {
                const wrong = slot.reduce((a, q) => a + wrongOf(history, q), 0);
                const seen = slot.reduce((a, q) => a + (history[studyKey(q)]?.seen ?? 0), 0);
                return { slot, wrong, ratio: wrong / Math.max(seen, wrong, 1) };
            })
            .filter((x) => x.wrong > 0)
            .sort((a, b) => b.ratio - a.ratio || b.wrong - a.wrong)
            .slice(0, LENGTH_COUNT.weak!)
            .map((x) => pick(x.slot, rand));
        chosen = shuffled(chosen, rand);
    } else if (length === 'revise') {
        chosen = slots
            .map((slot) => {
                const marked = slot.filter((q) => isMarkedForRevision(history[studyKey(q)]));
                if (marked.length === 0) return null;
                const q = pick(marked, rand);
                const count = marked.reduce((a, m) => a + (history[studyKey(m)]?.dontKnow ?? 0), 0);
                return { q, count, at: history[studyKey(q)]?.lastAt ?? 0 };
            })
            .filter((x): x is { q: StudyQuestion; count: number; at: number } => x !== null)
            .sort((a, b) => b.count - a.count || a.at - b.at)
            .slice(0, LENGTH_COUNT.revise!)
            .map((x) => x.q);
        chosen = shuffled(chosen, rand);
    } else if (length === 'unanswered') {
        const fresh = slots.filter((s) => untouched(s, history)).map((s) => pick(s, rand));
        chosen = stratified(fresh, fresh.length, rand);
    } else {
        chosen = stratified(
            slots.map((s) => pick(s, rand)),
            Math.max(0, Math.min(slots.length, (length === 'mixed' ? count : LENGTH_COUNT[length]) ?? slots.length)),
            rand,
        );
    }
    const asked = chosen.map((q) => shuffleAnswers(q, rand));
    return mixTopics || length === 'due' ? interleave(asked) : asked;
}

/** A session over exactly `questions` (retry missed / retry skipped): new order, new answer order, no variant swapping. */
export function buildRetry(questions: StudyQuestion[], rand: () => number): AskedQuestion[] {
    const seen = new Set<string>();
    const unique = questions.filter((q) =>
        seen.has(studyKey(q)) ? false : (seen.add(studyKey(q)), true),
    );
    return shuffled(unique, rand).map((q) => shuffleAnswers(q, rand));
}

export function shuffleAnswers(question: StudyQuestion, rand: () => number): AskedQuestion {
    return {
        question,
        order: shuffled(
            answersOf(question).map((_, i) => i),
            rand,
        ),
    };
}

function stratified(
    questions: StudyQuestion[],
    count: number,
    rand: () => number,
): StudyQuestion[] {
    const byTopic = new Map<string, StudyQuestion[]>();
    for (const q of questions) byTopic.set(q.topicId, [...(byTopic.get(q.topicId) ?? []), q]);
    const groups = shuffled(
        [...byTopic.values()].map((g) => shuffled(g, rand)),
        rand,
    );
    const picked: StudyQuestion[] = [];
    while (picked.length < count && groups.some((g) => g.length > 0)) {
        for (const g of groups) {
            if (picked.length >= count) break;
            const next = g.shift();
            if (next) picked.push(next);
        }
    }
    return shuffled(picked, rand);
}

// ---------------------------------------------------------------------------------------------
// Scoring

export type TopicScore = { topicId: string; topicName: string; correct: number; answered: number };
export type SessionScore = {
    total: number;
    /** Answered or skipped with "Don't know". */
    answered: number;
    correct: number;
    /** "Don't know" answers: in `answered` (they score nothing) but not wrong. */
    dontKnow: number;
    wrong: number;
    percent: number;
    verdict: 'ready' | 'nearly' | 'revise';
    /** Topics with answered questions, worst first. */
    perTopic: TopicScore[];
};

export const VERDICT_PERCENT = { ready: 85, nearly: 65 };

export function percentOf(correct: number, answered: number): number {
    return answered <= 0 ? 0 : Math.round((correct * 100) / answered);
}

/** `answers[i]` is the display index chosen, `DONT_KNOW`, or null when not reached. Only reached questions count. */
export function scoreSession(
    questions: AskedQuestion[],
    answers: (number | null)[],
    topicNames: Record<string, string>,
): SessionScore {
    const answered = questions
        .map((_, i) => i)
        .filter((i) => answers[i] !== null && answers[i] !== undefined);
    const isRight = (i: number) => answers[i] === correctIndexOf(questions[i]);
    const correct = answered.filter(isRight).length;
    const dontKnow = answered.filter((i) => answers[i] === DONT_KNOW).length;
    const byTopic = new Map<string, number[]>();
    for (const i of answered)
        byTopic.set(questions[i].question.topicId, [
            ...(byTopic.get(questions[i].question.topicId) ?? []),
            i,
        ]);
    const perTopic = [...byTopic.entries()]
        .map(([topicId, list]) => ({
            topicId,
            topicName: topicNames[topicId] ?? topicId,
            correct: list.filter(isRight).length,
            answered: list.length,
        }))
        .sort(
            (a, b) =>
                a.correct / a.answered - b.correct / b.answered ||
                b.answered - a.answered ||
                a.topicName.localeCompare(b.topicName),
        );
    const percent = percentOf(correct, answered.length);
    const verdict =
        percent >= VERDICT_PERCENT.ready
            ? 'ready'
            : percent >= VERDICT_PERCENT.nearly
              ? 'nearly'
              : 'revise';
    return {
        total: questions.length,
        answered: answered.length,
        correct,
        dontKnow,
        wrong: answered.length - correct - dontKnow,
        percent,
        verdict,
        perTopic,
    };
}

// ---------------------------------------------------------------------------------------------
// Formulas: $…$ inline, $$…$$ display, \(…\) and \[…\], \$ for a dollar sign

export type MathSegment =
    | { kind: 'text'; text: string }
    | { kind: 'math'; latex: string; display: boolean };

/**
 * Splits text into plain text and LaTeX formulas. To keep prices as text ("costs $5 or $10"), an inline $ opens a formula only
 * before a non-space and closes one only after a non-space and not before a digit (Pandoc's rule). An unclosed delimiter is text.
 */
export function parseMath(text: string): MathSegment[] {
    if (!/[$\\]/.test(text)) return [{ kind: 'text', text }];
    const out: MathSegment[] = [];
    let plain = '';
    const flush = () => {
        if (plain) out.push({ kind: 'text', text: plain });
        plain = '';
    };
    let i = 0;
    while (i < text.length) {
        const c = text[i];
        if (c === '\\' && i + 1 < text.length) {
            const n1 = text[i + 1];
            if (n1 === '$') {
                plain += '$';
                i += 2;
                continue;
            }
            if (n1 === '(' || n1 === '[') {
                const display = n1 === '[';
                const end = text.indexOf(display ? '\\]' : '\\)', i + 2);
                if (end > i + 2) {
                    flush();
                    out.push({ kind: 'math', latex: text.slice(i + 2, end).trim(), display });
                    i = end + 2;
                    continue;
                }
            }
        }
        if (c === '$') {
            if (text.startsWith('$$', i)) {
                let end = text.indexOf('$$', i + 2);
                while (end > 0 && text[end - 1] === '\\') end = text.indexOf('$$', end + 1);
                if (end > i + 2 && text.slice(i + 2, end).trim()) {
                    flush();
                    out.push({ kind: 'math', latex: text.slice(i + 2, end).trim(), display: true });
                    i = end + 2;
                    continue;
                }
            } else {
                const end = inlineEnd(text, i);
                if (end > 0) {
                    flush();
                    out.push({ kind: 'math', latex: text.slice(i + 1, end), display: false });
                    i = end + 1;
                    continue;
                }
            }
        }
        plain += c;
        i++;
    }
    flush();
    return out;
}

function inlineEnd(text: string, open: number): number {
    const first = text[open + 1];
    if (first === undefined || /\s/.test(first) || first === '$') return -1;
    let j = open + 1;
    while (j < text.length) {
        const ch = text[j];
        if (ch === '\\') {
            j += 2;
            continue;
        }
        if (ch === '\n' && text[j + 1] === '\n') return -1;
        if (ch === '$') {
            const before = text[j - 1];
            const after = text[j + 1];
            if (!/\s/.test(before) && (after === undefined || !/\d/.test(after))) return j;
        }
        j++;
    }
    return -1;
}

export function hasMath(text: string): boolean {
    return parseMath(text).some((s) => s.kind === 'math');
}

/** Problems a renderer would trip over: unbalanced braces, or a $$, \( or \[ that is never closed. */
export function mathProblems(text: string): string[] {
    const segments = parseMath(text);
    const problems: string[] = [];
    for (const s of segments)
        if (s.kind === 'math' && !bracesBalanced(s.latex))
            problems.push(`the formula "${s.latex.slice(0, 40)}" has unbalanced { }`);
    const leftover = segments.map((s) => (s.kind === 'text' ? s.text : '')).join('');
    if (leftover.includes('$$')) problems.push('a $$ formula is not closed');
    else if (leftover.includes('\\(')) problems.push('a \\( formula is not closed with \\)');
    else if (leftover.includes('\\[')) problems.push('a \\[ formula is not closed with \\]');
    return problems;
}

function bracesBalanced(latex: string): boolean {
    let depth = 0;
    for (let i = 0; i < latex.length; i++) {
        const c = latex[i];
        if (c === '\\') i++;
        else if (c === '{') depth++;
        else if (c === '}' && --depth < 0) return false;
    }
    return depth === 0;
}

const SUP: Record<string, string> = {
    '0': '⁰',
    '1': '¹',
    '2': '²',
    '3': '³',
    '4': '⁴',
    '5': '⁵',
    '6': '⁶',
    '7': '⁷',
    '8': '⁸',
    '9': '⁹',
    '+': '⁺',
    '-': '⁻',
    '=': '⁼',
    '(': '⁽',
    ')': '⁾',
    n: 'ⁿ',
    i: 'ⁱ',
};
const SUB: Record<string, string> = {
    '0': '₀',
    '1': '₁',
    '2': '₂',
    '3': '₃',
    '4': '₄',
    '5': '₅',
    '6': '₆',
    '7': '₇',
    '8': '₈',
    '9': '₉',
    '+': '₊',
    '-': '₋',
    '=': '₌',
    '(': '₍',
    ')': '₎',
};
const SYMBOLS: Record<string, string> = {
    alpha: 'α',
    beta: 'β',
    gamma: 'γ',
    delta: 'δ',
    epsilon: 'ε',
    varepsilon: 'ε',
    zeta: 'ζ',
    eta: 'η',
    theta: 'θ',
    kappa: 'κ',
    lambda: 'λ',
    mu: 'µ',
    nu: 'ν',
    xi: 'ξ',
    pi: 'π',
    rho: 'ρ',
    sigma: 'σ',
    tau: 'τ',
    phi: 'φ',
    varphi: 'φ',
    chi: 'χ',
    psi: 'ψ',
    omega: 'ω',
    Gamma: 'Γ',
    Delta: 'Δ',
    Theta: 'Θ',
    Lambda: 'Λ',
    Pi: 'Π',
    Sigma: 'Σ',
    Phi: 'Φ',
    Psi: 'Ψ',
    Omega: 'Ω',
    times: '×',
    cdot: '·',
    div: '÷',
    pm: '±',
    mp: '∓',
    approx: '≈',
    sim: '~',
    neq: '≠',
    ne: '≠',
    le: '≤',
    leq: '≤',
    ge: '≥',
    geq: '≥',
    ll: '≪',
    gg: '≫',
    infty: '∞',
    propto: '∝',
    to: '→',
    rightarrow: '→',
    leftarrow: '←',
    Rightarrow: '⇒',
    circ: '°',
    angle: '∠',
    parallel: '∥',
    partial: '∂',
    nabla: '∇',
    sum: 'Σ',
    prod: 'Π',
    int: '∫',
    log: 'log',
    ln: 'ln',
    exp: 'exp',
    sin: 'sin',
    cos: 'cos',
    tan: 'tan',
    arctan: 'arctan',
    max: 'max',
    min: 'min',
    lim: 'lim',
    dots: '…',
    ldots: '…',
    cdots: '⋯',
    hat: '',
    bar: '',
};
const DROPPED = new Set([
    'left',
    'right',
    'big',
    'Big',
    'bigg',
    'Bigg',
    'displaystyle',
    'textstyle',
    'quad',
    'qquad',
    'limits',
]);

const mapChars = (value: string, table: Record<string, string>): string | null => {
    let out = '';
    for (const ch of value) {
        const m = table[ch];
        if (m === undefined) return null;
        out += m;
    }
    return out;
};

/** A formula as readable plain text: `\frac{V_{in} R_2}{R_1 + R_2}` becomes `(V_in R₂)/(R₁ + R₂)`. */
export function latexToPlain(latex: string): string {
    let s = latex;
    const B = '\\{([^{}]*)\\}';
    for (let k = 0; k < 6; k++) {
        const before = s;
        s = s.replace(new RegExp(`\\\\(?:d|t)?frac\\s*${B}\\s*${B}`, 'g'), '($1)/($2)');
        s = s.replace(new RegExp(`\\\\sqrt\\s*\\[([^\\]]*)\\]\\s*${B}`, 'g'), '$1√($2)');
        s = s.replace(new RegExp(`\\\\sqrt\\s*${B}`, 'g'), '√($1)');
        s = s.replace(
            new RegExp(
                `\\\\(?:text|mathrm|mathit|mathbf|operatorname|textrm|mbox|hat|bar|tilde|vec)\\s*${B}`,
                'g',
            ),
            '$1',
        );
        s = s.replace(
            new RegExp(`\\^\\s*${B}`, 'g'),
            (_m, v: string) => mapChars(v, SUP) ?? `^(${v})`,
        );
        s = s.replace(new RegExp(`_\\s*${B}`, 'g'), (_m, v: string) => mapChars(v, SUB) ?? `_${v}`);
        if (s === before) break;
    }
    s = s.replace(/\^\s*([A-Za-z0-9+-])/g, (_m, v: string) => mapChars(v, SUP) ?? `^(${v})`);
    s = s.replace(/_\s*([A-Za-z0-9])/g, (_m, v: string) => mapChars(v, SUB) ?? `_${v}`);
    s = s.replace(
        /\\([A-Za-z]+)/g,
        (_m, name: string) => SYMBOLS[name] ?? (DROPPED.has(name) ? '' : name),
    );
    s = s
        .replace(/\\[,;: ]/g, ' ')
        .replace(/\\!/g, '')
        .replace(/\\([{}%$])/g, '$1')
        .replace(/\\\\/g, ' ')
        .replace(/[{}]/g, '')
        .replace(/~/g, ' ');
    return s.replace(/ {2,}/g, ' ').trim();
}

/** Text with every formula replaced by its plain reading, for screen readers, search and length checks. */
export function mathToPlain(text: string): string {
    return parseMath(text)
        .map((s) => (s.kind === 'text' ? s.text : latexToPlain(s.latex)))
        .join('');
}
