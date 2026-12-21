import { useEffect, useMemo, useState } from 'preact/hooks';
import type { Db, PackRecord } from '../data/db.ts';
import type { GameQuestion } from '../game/engine.ts';
import {
    buildRetry,
    buildSession,
    correctIndexOf,
    DONT_KNOW,
    filterPool,
    inCategory,
    QUIZ_CATEGORIES,
    QUIZ_CATEGORY_NAMES,
    type QuizCategory,
    hasMarkedForRevision,
    hasNotYetAnswered,
    hasWeakSpots,
    isDemoAsked,
    mathToPlain,
    optionsOf,
    recordAnswer,
    recordDontKnow,
    scoreSession,
    seededRandom,
    sessionSize,
    shuffleAnswers,
    whyWrong,
    DEFAULT_COUNT,
    SETUP_LENGTHS,
    slotsOf,
    studyKey,
    type AskedQuestion,
    type StudyHistory,
    type StudyLength,
    type StudyQuestion,
} from '../engine/study.ts';
import {
    Confirm,
    DEFAULT_QUIZ_OPTIONS,
    Icon,
    MathText,
    plural,
    QUIZ_OPTIONS_KEY,
    TopBar,
    useDbQuery,
    useKeys,
    useServices,
    type QuizOptions,
    type QuizSession,
} from './common.tsx';
import {
    calibrationOf,
    calibrationPercent,
    CONFIDENCE_NAMES,
    CONFIDENCES,
    isCalibrationEmpty,
    isOverconfident,
    type Calibration,
    type Confidence,
} from '../engine/recall.ts';
import { DiagramSvg, QuizDiagram } from './diagram.tsx';

const LENGTH_LABEL: Record<StudyLength, string> = {
    mixed: 'Mixed questions',
    warmup: 'Warm-up',
    bench: 'Bench demo',
    mock: 'Full mock',
    everything: 'Everything',
    weak: 'My weak spots',
    revise: 'Marked for revision',
    unanswered: 'Not answered yet',
    due: 'Due for review',
};
const LETTERS = 'ABCD';

/**
 * The topic filters a setup screen last had: the topic IDs switched off (so topics added to a pack later start on) and
 * "Demo-asked only". Kept per pack, or per module when quizzing all of its packs, so they survive a cancelled quiz and
 * closing the app.
 */
export type SavedFilters = { excluded: string[]; demoOnly: boolean; count?: number | null; categoriesOff?: QuizCategory[] };
export const filtersKey = (code: string, packId?: string) => `quizFilters:${packId ? `pack:${packId}` : `module:${code}`}`;

type SetupData = {
    packs: PackRecord[];
    history: Record<string, StudyHistory>;
    moduleName: string | null;
    saved: SavedFilters | null;
    options: QuizOptions;
};

async function readSetup(db: Db, code: string, packId?: string): Promise<SetupData> {
    const [packs, history, modules, saved, options] = await Promise.all([
        db.packs(),
        db.history(),
        db.modules(),
        db.getSetting<SavedFilters | null>(filtersKey(code, packId)),
        db.getSetting<Partial<QuizOptions>>(QUIZ_OPTIONS_KEY),
    ]);
    return {
        options: { ...DEFAULT_QUIZ_OPTIONS, ...(options ?? {}) },
        packs: packs.filter((p) => p.info.moduleCode === code && (!packId || p.info.id === packId)).sort((a, b) => a.info.title.localeCompare(b.info.title)),
        history,
        moduleName: modules.find((m) => m.code === code)?.name ?? null,
        saved: saved ?? null,
    };
}

/** The topic selection (null: all) from saved filters, as long as it leaves a topic to ask about. */
export function restoreTopics(allIds: string[], saved: SavedFilters | null): Set<string> | null {
    if (!saved?.excluded.length) return null;
    const on = allIds.filter((id) => !saved.excluded.includes(id));
    return on.length && on.length < allIds.length ? new Set(on) : null;
}

/** Topic chips merge topics of the same name across packs (packs of one module often share them under different IDs). */
function topicsOf(packs: PackRecord[]) {
    const names: Record<string, string> = {};
    for (const p of packs) for (const t of p.topics) names[t.id] ??= t.name;
    const byName = new Map<string, string[]>();
    for (const p of packs) for (const t of p.topics) if (!(byName.get(t.name) ?? []).includes(t.id)) byName.set(t.name, [...(byName.get(t.name) ?? []), t.id]);
    return { names, chips: [...byName.entries()].map(([name, ids]) => ({ name, ids })) };
}

/**
 * Setting up a quiz. With [onQueue] it sets up the next quiz of the group game being hosted instead: its one button
 * hands the questions to that game, whose lobby opens with everyone still in it.
 */
export function Setup({
    code,
    packId,
    onQueue,
    onBack,
}: {
    code: string;
    packId?: string;
    onQueue?: (setup: { title: string; questions: GameQuestion[] }) => void;
    onBack?: () => void;
}) {
    const s = useServices();
    const back = onBack ?? s.back;
    const data = useDbQuery((db) => readSetup(db, code, packId), [code, packId]);
    const [topics, setTopicsState] = useState<Set<string> | null>(null);
    const [demoOnly, setDemoOnlyState] = useState(false);
    const [restored, setRestored] = useState(false);
    const [length, setLength] = useState<StudyLength>('mixed');
    const [count, setCountState] = useState<number | null>(null);
    const [examMode, setExamMode] = useState(false);
    /** Kinds of question left out: memorisation, calculation, diagram. */
    const [categoriesOff, setCategoriesOffState] = useState<Set<QuizCategory>>(new Set());
    // The filters this setup had last time.
    useEffect(() => {
        if (!data || restored) return;
        setRestored(true);
        setTopicsState(restoreTopics(topicsOf(data.packs).chips.flatMap((c) => c.ids), data.saved));
        setDemoOnlyState(!!data.saved?.demoOnly);
        setCountState(data.saved?.count ?? null);
        setCategoriesOffState(new Set((data.saved?.categoriesOff ?? []).filter((c) => QUIZ_CATEGORIES.includes(c))));
    }, [data]);
    /** Saved as soon as they change, whether or not a quiz starts. */
    const saveFilters = (t: Set<string> | null, demo: boolean, n: number | null = count, off: Set<QuizCategory> = categoriesOff) => {
        if (!data) return;
        const all = topicsOf(data.packs).chips.flatMap((c) => c.ids);
        const excluded = t === null ? [] : all.filter((id) => !t.has(id));
        const keep = excluded.length || demo || n !== null || off.size;
        void s.db.setSetting(filtersKey(code, packId), keep ? { excluded, demoOnly: demo, count: n, categoriesOff: [...off] } : null, false);
    };
    const toggleCategory = (c: QuizCategory) => {
        const next = new Set(categoriesOff);
        if (next.has(c)) next.delete(c);
        else next.add(c);
        setCategoriesOffState(next);
        saveFilters(topics, demoOnly, count, next);
    };
    const setTopics = (t: Set<string> | null) => {
        setTopicsState(t);
        saveFilters(t, demoOnly);
    };
    const setDemoOnly = (on: boolean) => {
        setDemoOnlyState(on);
        saveFilters(topics, on);
    };
    useKeys((e) => {
        if (e.key === 'Escape') back();
        else if (e.key === 'Enter') (onQueue ? playTogether : start)();
        else return;
        e.preventDefault();
    }, [data, topics, demoOnly, length, count, examMode, categoriesOff]);
    // Nothing to touch until the saved filters are back, so they never overwrite a choice just made.
    if (!data || !restored) return <div class="screen" />;
    const questions = data.packs.flatMap((p) => p.questions);
    const { names, chips } = topicsOf(data.packs);
    const allIds = chips.flatMap((c) => c.ids);
    const categories = QUIZ_CATEGORIES.filter((c) => questions.some((q) => inCategory(q, c)));
    const off = new Set(categories.filter((c) => categoriesOff.has(c)));
    const pool = filterPool(questions, topics, demoOnly, off);
    const topicPool = filterPool(questions, topics, demoOnly);
    const now = Date.now();
    const lengths = SETUP_LENGTHS.filter((l) =>
        l === 'weak'
            ? hasWeakSpots(pool, data.history)
            : l === 'revise'
              ? hasMarkedForRevision(pool, data.history)
              : l === 'unanswered'
                ? hasNotYetAnswered(pool, data.history)
                : l === 'due'
                  ? sessionSize(pool, 'due', data.history, undefined, now) > 0
                  : true,
    );
    const options = data.options;
    const setOption = (change: Partial<QuizOptions>) => void s.db.setSetting(QUIZ_OPTIONS_KEY, { ...options, ...change });
    const chosen = lengths.includes(length) ? length : 'mixed';
    // The slider: 1 to every question the filters leave (variant groups count once).
    const maxCount = slotsOf(pool).length;
    const sliderCount = Math.max(Math.min(1, maxCount), Math.min(maxCount, count ?? DEFAULT_COUNT));
    const total = sessionSize(pool, chosen, data.history, sliderCount);
    const topicCount = new Set(pool.map((q) => names[q.topicId])).size;
    const title = packId && data.packs[0] ? data.packs[0].info.title : data.moduleName ? `${code} · ${data.moduleName}` : code;

    const toggle = (ids: string[]) => {
        const next = new Set(topics ?? allIds);
        const on = ids.every((id) => next.has(id));
        for (const id of ids) on ? next.delete(id) : next.add(id);
        setTopics(next.size === allIds.length ? null : next);
    };
    function start() {
        if (!data || total === 0) return;
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        const asked = buildSession(pool, chosen, data.history, seededRandom(seed), sliderCount, Date.now(), options.mixTopics);
        if (!asked.length) return;
        s.go({
            name: 'quiz',
            session: { moduleCode: code, title, packIds: data.packs.map((p) => p.info.id), asked, examMode, mode: chosen, seed, topicNames: names, options },
        });
    }
    /** A group game with the same questions: players join from their phones and vote. Diagram questions are left out (phones show text only). */
    function playTogether() {
        if (!data || total === 0) return;
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        // The game plays a due review as that many mixed questions.
        const gameLength = chosen === 'due' ? 'mixed' : chosen;
        const gameCount = chosen === 'due' ? total : sliderCount;
        const asked = buildSession(pool.filter((q) => !q.diagrams), gameLength, data.history, seededRandom(seed), gameCount);
        if (!asked.length) return;
        const questions = asked.map((a) => ({
            prompt: a.question.prompt,
            options: optionsOf(a),
            correct: correctIndexOf(a),
            explanation: a.question.explanation,
            sayIt: a.question.sayIt ?? null,
            topic: names[a.question.topicId] ?? a.question.topicId,
        }));
        if (onQueue) onQueue({ title, questions });
        else s.go({ name: 'game', setup: { title, questions } });
    }

    return (
        <div class="screen">
            <TopBar title={onQueue ? 'Next quiz' : 'New quiz'} onBack={back} />
            <main class="content narrow">
                <h2 class="screen-heading">
                    <MathText text={title} />
                </h2>
                <h3 class="section-title">Length</h3>
                <div class="choice-list" role="radiogroup">
                    {lengths.map((l) => (
                        <div key={l}>
                            <label class={`choice ${chosen === l ? 'on' : ''}`}>
                                <input type="radio" name="length" checked={chosen === l} onChange={() => setLength(l)} />
                                <span class="grow">{LENGTH_LABEL[l]}</span>
                                <span class="dim">
                                    {l === 'mixed' ? (sliderCount >= maxCount ? `All ${maxCount}` : `${sliderCount} of ${maxCount}`) : sessionSize(pool, l, data.history)}
                                </span>
                            </label>
                            {l === 'mixed' && maxCount > 1 ? (
                                <input
                                    type="range"
                                    class="count-slider"
                                    aria-label="Number of questions"
                                    min={1}
                                    max={maxCount}
                                    step={1}
                                    value={sliderCount}
                                    onInput={(e) => {
                                        setLength('mixed');
                                        setCountState(Number((e.target as HTMLInputElement).value));
                                    }}
                                    onChange={(e) => saveFilters(topics, demoOnly, Number((e.target as HTMLInputElement).value))}
                                />
                            ) : null}
                        </div>
                    ))}
                </div>
                <h3 class="section-title">
                    Topics
                    <span class="row">
                        <button class="text-btn small" disabled={topics !== null && topics.size === 0} onClick={() => setTopics(new Set())}>
                            Deselect all
                        </button>
                        <button
                            class="text-btn small"
                            disabled={topics === null && !demoOnly && off.size === 0}
                            onClick={() => {
                                setTopicsState(null);
                                setDemoOnlyState(false);
                                setCategoriesOffState(new Set());
                                saveFilters(null, false, count, new Set());
                            }}
                            title="Every topic and kind of question, and not only demo-asked questions">
                            Clear filters
                        </button>
                    </span>
                </h3>
                <div class="chips">
                    {chips.map((c) => {
                        const on = topics === null || c.ids.every((id) => topics.has(id));
                        const n = questions.filter((q) => c.ids.includes(q.topicId)).length;
                        return (
                            <button class={`chip ${on ? 'on' : ''}`} aria-pressed={on} key={c.name} onClick={() => toggle(c.ids)}>
                                {on ? <Icon name="check" size={16} /> : null}
                                {c.name} ({n})
                            </button>
                        );
                    })}
                    {questions.some(isDemoAsked) ? (
                        <button class={`chip ${demoOnly ? 'on' : ''}`} aria-pressed={demoOnly} onClick={() => setDemoOnly(!demoOnly)}>
                            {demoOnly ? <Icon name="check" size={16} /> : null}
                            Demo-asked only
                        </button>
                    ) : null}
                </div>
                {categories.length ? (
                    <>
                        <h3 class="section-title">Kinds of question</h3>
                        <div class="chips">
                            {categories.map((c) => {
                                const on = !off.has(c);
                                const n = slotsOf(topicPool.filter((q) => inCategory(q, c))).length;
                                return (
                                    <button class={`chip ${on ? 'on' : ''}`} aria-pressed={on} key={c} onClick={() => toggleCategory(c)}>
                                        {on ? <Icon name="check" size={16} /> : null}
                                        {QUIZ_CATEGORY_NAMES[c]} ({n})
                                    </button>
                                );
                            })}
                        </div>
                    </>
                ) : null}
                {!onQueue ? (
                    <>
                        <h3 class="section-title">How questions are asked</h3>
                        <OptionSwitch
                            title="Answer in your head first"
                            hint="The options stay hidden until you have thought of the answer. Recalling it yourself makes it stick better."
                            on={options.recallFirst}
                            onChange={(v) => setOption({ recallFirst: v })}
                        />
                        <OptionSwitch
                            title="Say how sure you are"
                            hint="Tutor mode: tap Sure, Unsure or Guess before the answer shows. Lucky guesses come back sooner."
                            on={options.askConfidence}
                            onChange={(v) => setOption({ askConfidence: v })}
                        />
                        <OptionSwitch
                            title="Bring missed questions back"
                            hint="Tutor mode: a question you miss or skip comes back later in the same quiz until you get it."
                            on={options.relearn}
                            onChange={(v) => setOption({ relearn: v })}
                        />
                        <OptionSwitch
                            title="Mix topics"
                            hint="Questions from different topics take turns, so you have to work out which idea each one needs."
                            on={options.mixTopics}
                            onChange={(v) => setOption({ mixTopics: v })}
                        />
                    </>
                ) : null}
                <label class="switch-row" hidden={!!onQueue}>
                    <span class="grow">
                        <strong>Exam conditions</strong>
                        <span class="dim small block">
                            {examMode ? 'No feedback until the end; you can change an answer until Next.' : 'Tutor mode: the answer and explanation after each question.'}
                        </span>
                    </span>
                    <input type="checkbox" role="switch" checked={examMode} onChange={(e) => setExamMode((e.target as HTMLInputElement).checked)} />
                </label>
                <div class="start-row">
                    <span class="dim">{total ? `${plural(total, 'question', 'questions')} from ${plural(topicCount, 'topic', 'topics')}` : 'No questions match. Pick at least one topic.'}</span>
                    {onQueue ? (
                        <button class="filled-btn big" disabled={total === 0} onClick={playTogether} title="Use in the lobby (Enter)">
                            <Icon name="group" /> Use in the lobby
                        </button>
                    ) : (
                    <span class="row">
                        <button class="tonal-btn big" disabled={total === 0} onClick={playTogether} title="Host a group game: others join from their phones and vote">
                            <Icon name="group" /> Play together
                        </button>
                        <button class="filled-btn big" disabled={total === 0} onClick={start} title="Start (Enter)">
                            Start
                        </button>
                    </span>
                    )}
                </div>
            </main>
        </div>
    );
}

function OptionSwitch({ title, hint, on, onChange }: { title: string; hint: string; on: boolean; onChange: (on: boolean) => void }) {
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

// ---------------------------------------------------------------------------------------------

export function Quiz({ session }: { session: QuizSession }) {
    const s = useServices();
    const { examMode } = session;
    const options_ = { ...DEFAULT_QUIZ_OPTIONS, ...(session.options ?? {}) };
    const askConfidence = options_.askConfidence && !examMode;
    const relearn = options_.relearn && !examMode;
    const [startedAt] = useState(Date.now);
    const [index, setIndex] = useState(0);
    /** The questions as asked so far: the session's, then any repeats of missed ones (relearning). */
    const [asked, setAsked] = useState(() => session.asked);
    const [repeat, setRepeat] = useState<boolean[]>(() => session.asked.map(() => false));
    const [answers, setAnswers] = useState<(number | null)[]>(() => session.asked.map(() => null));
    const [confidences, setConfidences] = useState<(Confidence | null)[]>(() => session.asked.map(() => null));
    /** Chosen, waiting for "How sure are you?". */
    const [pending, setPending] = useState<number | null>(null);
    const [optionsShown, setOptionsShown] = useState(!options_.recallFirst);
    const [locked, setLocked] = useState(false);
    const [ending, setEnding] = useState(false);
    const [finished, setFinished] = useState<(number | null)[] | null>(null);
    const [finishedAsked, setFinishedAsked] = useState<AskedQuestion[]>([]);
    const [finishedConfidences, setFinishedConfidences] = useState<(Confidence | null)[]>([]);
    const a = asked[index];
    const options = useMemo(() => optionsOf(a), [a]);
    const optionDiagrams = a.question.diagrams?.options;
    const captions = a.question.diagrams?.optionCaptions ?? true;
    const right = correctIndexOf(a);
    const chosen = answers[index];
    const revealed = !examMode && locked;

    const record = (choice: number, confidence: Confidence | null = null) => {
        const now = Date.now();
        return s.db.recordAnswer(
            studyKey(a.question),
            (h) => (choice === DONT_KNOW ? recordDontKnow(h, now) : recordAnswer(h, choice === right, !examMode, now, confidence)),
            { packId: a.question.packId, questionId: a.question.id, answeredAt: now, correct: choice === right, confidence },
        );
    };
    const setAnswer = (choice: number) => {
        const next = answers.map((x, i) => (i === index ? choice : x));
        setAnswers(next);
        return next;
    };
    /** Tutor mode with relearning: a missed or skipped question goes to the back of the quiz, answers reshuffled. */
    const requeue = (choice: number) => {
        if (!relearn || choice === right) return;
        const rand = seededRandom((session.seed + asked.length * 7919) >>> 0);
        setAsked([...asked, shuffleAnswers(a.question, rand)]);
        setRepeat([...repeat, true]);
        setAnswers((xs) => [...xs, null]);
        setConfidences((xs) => [...xs, null]);
    };
    const finish = (finalAll: (number | null)[]) => {
        // Only first tries count towards the score.
        const first = asked.map((_, i) => i).filter((i) => !repeat[i]);
        const final = first.map((i) => finalAll[i] ?? null);
        const firstAsked = first.map((i) => asked[i]);
        const score = scoreSession(firstAsked, final, session.topicNames);
        if (score.answered > 0) {
            void s.db
                .saveSession({
                    moduleCode: session.moduleCode,
                    startedAt,
                    endedAt: Date.now(),
                    mode: session.mode,
                    examMode,
                    packIds: session.packIds,
                    total: score.total,
                    answered: score.answered,
                    correct: score.correct,
                    dontKnow: score.dontKnow,
                    perTopic: score.perTopic.map((t) => ({ topicId: t.topicId, correct: t.correct, answered: t.answered })),
                    seed: session.seed,
                })
                .then(() => s.requestSync());
        }
        setFinished(final);
        setFinishedAsked(firstAsked);
        setFinishedConfidences(first.map((i) => confidences[i]));
    };
    const advance = (final = answers) => {
        if (index + 1 >= asked.length) finish(final);
        else {
            setIndex(index + 1);
            setLocked(false);
            setPending(null);
            setOptionsShown(!options_.recallFirst);
        }
    };
    const submit = (i: number, confidence: Confidence | null) => {
        setAnswer(i);
        setConfidences((xs) => xs.map((x, k) => (k === index ? confidence : x)));
        setPending(null);
        void record(i, confidence);
        setLocked(true);
        requeue(i);
    };
    const choose = (i: number) => {
        if (locked || i >= options.length || !optionsShown) return;
        if (examMode) setAnswer(i);
        else if (askConfidence) setPending(i);
        else submit(i, null);
    };
    const confirm = (c: Confidence) => {
        if (pending !== null && !locked) submit(pending, c);
    };
    const dontKnow = () => {
        if (locked) return;
        const next = setAnswer(DONT_KNOW);
        setPending(null);
        void record(DONT_KNOW);
        if (examMode) advance(next);
        else {
            setLocked(true);
            requeue(DONT_KNOW);
        }
    };
    const next = () => {
        if (!optionsShown && !locked) setOptionsShown(true);
        else if (revealed) advance();
        else if (examMode && chosen !== null) {
            void record(chosen);
            advance();
        }
    };

    useKeys((e) => {
        if (finished || ending) return;
        const k = e.key.toLowerCase();
        const n = '1234'.indexOf(k) >= 0 ? '1234'.indexOf(k) : 'abcd'.indexOf(k);
        const c = pending !== null ? ({ s: 'sure', u: 'unsure', g: 'guess' } as Record<string, Confidence>)[k] : undefined;
        if (c) confirm(c);
        else if (n >= 0 && k.length === 1) choose(n);
        else if (k === ' ' && !optionsShown) setOptionsShown(true);
        else if (k === 'enter' || k === 'arrowright' || k === 'n') next();
        else if (k === '?' || k === 'k' || k === 'x') dontKnow();
        else if (k === 'escape') setEnding(true);
        else return;
        e.preventDefault();
    }, [index, answers, locked, finished, ending, pending, optionsShown, asked]);

    if (finished) {
        return (
            <Results
                session={{ ...session, asked: finishedAsked }}
                answers={finished}
                confidences={finishedConfidences}
                onRetry={(questions, label) => {
                    const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
                    s.replace({ name: 'quiz', session: { ...session, title: label, asked: buildRetry(questions, seededRandom(seed)), mode: 'retry', seed } });
                }}
            />
        );
    }

    const answered = answers.filter((x) => x !== null).length;
    const correct = answers.filter((x, i) => x !== null && x === correctIndexOf(asked[i])).length;
    const stateOf = (i: number) => {
        if (!revealed) return chosen === i || pending === i ? 'picked' : '';
        if (i === right) return 'right';
        return chosen === i ? 'wrong' : 'dim';
    };
    return (
        <div class="screen">
            <TopBar title={`Question ${index + 1} / ${asked.length}`} onBack={() => setEnding(true)}>
                {!examMode && answered ? <span class="dim">Score {correct} / {answered}</span> : null}
                <button class="text-btn" onClick={() => setEnding(true)}>
                    End early
                </button>
            </TopBar>
            <div class="progress">
                <div style={{ width: `${((index + (locked ? 1 : 0)) / asked.length) * 100}%` }} />
            </div>
            <main class="content narrow quiz" key={index}>
                <p class="topic-label">
                    {(session.topicNames[a.question.topicId] ?? a.question.topicId).toUpperCase()}
                    {a.question.variantGroup ? ' · CALCULATION' : ''}
                    {repeat[index] ? ' · AGAIN' : ''}
                </p>
                <MathText block class="prompt" text={a.question.prompt} />
                {a.question.diagrams?.prompt ? <QuizDiagram diagram={a.question.diagrams.prompt} /> : null}
                {!optionsShown ? (
                    <div class="recall-first card">
                        <p>Think of the answer before you look at the options.</p>
                        <button class="filled-btn" onClick={() => setOptionsShown(true)} title="Show the options (Space)">
                            Show the options
                        </button>
                    </div>
                ) : null}
                <div class={optionDiagrams ? 'options diagram-options' : 'options'} role="group" aria-label="Answers" hidden={!optionsShown}>
                    {options.map((o, i) => {
                        const d = optionDiagrams?.[a.order[i]];
                        return (
                            <button
                                key={i}
                                class={`option ${stateOf(i)}${d ? ' with-diagram' : ''}`}
                                onClick={() => choose(i)}
                                disabled={locked}
                                aria-pressed={chosen === i}
                                aria-label={`Option ${LETTERS[i]}: ${mathToPlain(o)}`}>
                                {d ? (
                                    <>
                                        <span class="option-head">
                                            <span class="letter">{LETTERS[i]}</span>
                                            {captions ? <MathText class="grow" text={o} /> : <span class="grow" />}
                                            {stateOf(i) === 'right' ? <Icon name="check" /> : stateOf(i) === 'wrong' ? <Icon name="close" /> : null}
                                        </span>
                                        <DiagramSvg diagram={d} label={mathToPlain(o)} />
                                    </>
                                ) : (
                                    <>
                                        <span class="letter">{LETTERS[i]}</span>
                                        <MathText class="grow" text={o} />
                                        {stateOf(i) === 'right' ? <Icon name="check" /> : stateOf(i) === 'wrong' ? <Icon name="close" /> : null}
                                    </>
                                )}
                            </button>
                        );
                    })}
                </div>
                {pending !== null && !locked ? (
                    <div class="confidence-row" role="group" aria-label="How sure are you?">
                        <span class="grow">How sure are you?</span>
                        {CONFIDENCES.map((c) => (
                            <button key={c} class="tonal-btn" onClick={() => confirm(c)} title={`${CONFIDENCE_NAMES[c]} (${c[0].toUpperCase()})`}>
                                {CONFIDENCE_NAMES[c]}
                            </button>
                        ))}
                    </div>
                ) : null}
                {revealed ? (
                    <section class={`feedback ${chosen === right ? 'right' : chosen === DONT_KNOW ? 'skipped' : 'wrong'}`} aria-live="polite">
                        <p class="feedback-title">
                            {chosen === right ? (
                                'Right'
                            ) : chosen === DONT_KNOW ? (
                                <>
                                    Skipped and marked for revision. The answer is <MathText text={a.question.correct} />.
                                </>
                            ) : (
                                <>
                                    Not quite. The answer is <MathText text={a.question.correct} />.
                                </>
                            )}
                        </p>
                        {chosen !== null && chosen !== right && chosen !== DONT_KNOW && whyWrong(a.question, a.order[chosen]) ? (
                            <div>
                                <h4>Why not {LETTERS[chosen]}</h4>
                                <MathText block text={whyWrong(a.question, a.order[chosen])!} />
                            </div>
                        ) : null}
                        {relearn && chosen !== right ? <p class="dim small">This question comes back later in the quiz.</p> : null}
                        {a.question.modelAnswer ? (
                            <div>
                                <h4>Model answer</h4>
                                <MathText block text={a.question.modelAnswer} />
                            </div>
                        ) : null}
                        <div>
                            <h4>Why</h4>
                            <MathText block text={a.question.explanation} />
                        </div>
                        {a.question.sayIt ? (
                            <div class="say-it">
                                <h4>Say it</h4>
                                <MathText block text={a.question.sayIt} />
                            </div>
                        ) : null}
                        {a.question.source ? <p class="dim small">Source: {a.question.source}</p> : null}
                    </section>
                ) : null}
                <div class="quiz-actions">
                    {!locked ? (
                        <button class="tonal-btn" onClick={dontKnow} title="Don't know: skip and mark for revision (?)">
                            <Icon name="help" /> Don't know
                        </button>
                    ) : (
                        <span />
                    )}
                    <button class="filled-btn big" disabled={!(revealed || (examMode && chosen !== null))} onClick={next} title="Next (Enter)">
                        {index + 1 >= asked.length ? 'See results' : 'Next'}
                    </button>
                </div>
                <p class="keys-hint">
                    1–4 or A–D to answer{askConfidence ? ' · S, U or G for how sure' : ''}
                    {options_.recallFirst ? ' · Space to show the options' : ''} · Enter for next · ? for Don't know · Esc to end
                </p>
            </main>
            {ending ? (
                <Confirm
                    title="End quiz?"
                    body="You will see results for the questions answered so far. Only those count towards your history."
                    confirm="End quiz"
                    onCancel={() => setEnding(false)}
                    onConfirm={() => {
                        setEnding(false);
                        if (answered === 0) s.back();
                        else finish(answers);
                    }}
                />
            ) : null}
        </div>
    );
}

// ---------------------------------------------------------------------------------------------

const VERDICT = { ready: 'Demo-ready', nearly: 'Nearly there', revise: 'Revise and retry' };

function Results({
    session,
    answers,
    confidences = [],
    onRetry,
}: {
    session: QuizSession;
    answers: (number | null)[];
    confidences?: (Confidence | null)[];
    onRetry: (questions: StudyQuestion[], label: string) => void;
}) {
    const calibration = calibrationOf(
        session.asked
            .map((a, i) => ({ confidence: confidences[i] ?? null, correct: answers[i] === correctIndexOf(a) }))
            .filter((x): x is { confidence: Confidence; correct: boolean } => x.confidence !== null),
    );
    const s = useServices();
    const score = scoreSession(session.asked, answers, session.topicNames);
    const missed = session.asked.map((a, i) => ({ a, i })).filter(({ a, i }) => answers[i] !== null && answers[i] !== DONT_KNOW && answers[i] !== correctIndexOf(a));
    const skipped = session.asked.filter((_, i) => answers[i] === DONT_KNOW);
    const topicRows = [
        ...score.perTopic
            .reduce((m, t) => {
                const cur = m.get(t.topicName) ?? { name: t.topicName, correct: 0, answered: 0 };
                m.set(t.topicName, { name: t.topicName, correct: cur.correct + t.correct, answered: cur.answered + t.answered });
                return m;
            }, new Map<string, { name: string; correct: number; answered: number }>())
            .values(),
    ].sort((x, y) => x.correct / x.answered - y.correct / y.answered || y.answered - x.answered);
    useKeys((e) => {
        if (e.key === 'Escape' || e.key === 'Enter') s.back();
    }, []);
    const reviewItem = (a: AskedQuestion, yours?: number) => (
        <div class="card review" key={studyKey(a.question)}>
            <MathText block class="review-prompt" text={a.question.prompt} />
            {a.question.diagrams?.prompt ? <DiagramSvg diagram={a.question.diagrams.prompt} class="review-diagram" /> : null}
            {yours !== undefined ? (
                <p class="wrong-text">
                    Your answer: <MathText text={optionsOf(a)[yours]} />
                </p>
            ) : (
                <p class="amber">You skipped this (don't know)</p>
            )}
            {yours !== undefined && whyWrong(a.question, a.order[yours]) ? (
                <p class="dim small">
                    Why not: <MathText text={whyWrong(a.question, a.order[yours])!} />
                </p>
            ) : null}
            <p class="right-text">
                Answer: <MathText text={a.question.correct} />
            </p>
            <MathText block class="dim small" text={a.question.explanation} />
        </div>
    );
    return (
        <div class="screen">
            <TopBar title="Results" onBack={s.back} />
            <main class="content narrow results">
                <div class="score-head">
                    <div class={`big-score ${score.verdict}`}>{score.answered ? `${score.percent}%` : '–'}</div>
                    <div>
                        <h2>{score.answered ? VERDICT[score.verdict] : 'Nothing answered'}</h2>
                        <p>
                            {score.correct} of {score.answered} right
                            {score.answered < score.total ? ` · answered ${score.answered} of ${score.total}` : ''}
                        </p>
                        <p class="dim">
                            {score.wrong} wrong · {score.dontKnow} skipped
                        </p>
                    </div>
                </div>
                <div class="row wrap">
                    {missed.length ? (
                        <button class="filled-btn" onClick={() => onRetry(missed.map((m) => m.a.question), `${session.title}: missed`)}>
                            Retry missed ({missed.length})
                        </button>
                    ) : null}
                    {skipped.length ? (
                        <button class="filled-btn amber-btn" onClick={() => onRetry(skipped.map((a) => a.question), `${session.title}: skipped`)}>
                            Retry skipped ({skipped.length})
                        </button>
                    ) : null}
                    <button class="tonal-btn" onClick={s.back}>
                        New quiz
                    </button>
                </div>
                {topicRows.length ? (
                    <>
                        <h3 class="section-title">By topic</h3>
                        <div class="card topic-table">
                            {topicRows.map((t) => (
                                <div class="topic-row" key={t.name}>
                                    <span class="grow">{t.name}</span>
                                    <span class="bar">
                                        <span style={{ width: `${(t.correct / t.answered) * 100}%` }} />
                                    </span>
                                    <span class="num">
                                        {t.correct} / {t.answered}
                                    </span>
                                </div>
                            ))}
                        </div>
                    </>
                ) : null}
                {!isCalibrationEmpty(calibration) ? <CalibrationTable calibration={calibration} /> : null}
                <h3 class="section-title">Missed</h3>
                {missed.length ? missed.map(({ a, i }) => reviewItem(a, answers[i]!)) : <p class="dim">Nothing missed. Well done.</p>}
                {skipped.length ? (
                    <>
                        <h3 class="section-title">Skipped, marked for revision ({skipped.length})</h3>
                        {skipped.map((a) => reviewItem(a))}
                    </>
                ) : null}
            </main>
        </div>
    );
}

/** How often answers at each confidence level were right. */
export function CalibrationTable({ calibration }: { calibration: Calibration }) {
    return (
        <>
            <h3 class="section-title">How sure you were</h3>
            <div class="card topic-table">
                {CONFIDENCES.filter((c) => calibration[c].total > 0).map((c) => (
                    <div class="topic-row" key={c}>
                        <span class="grow">{CONFIDENCE_NAMES[c]}</span>
                        <span class="bar">
                            <span style={{ width: `${calibrationPercent(calibration, c)}%` }} />
                        </span>
                        <span class="num wide">
                            {calibration[c].right} / {calibration[c].total} · {calibrationPercent(calibration, c)}%
                        </span>
                    </div>
                ))}
            </div>
            {isOverconfident(calibration) ? (
                <p class="amber small">You got fewer right than you were sure of. Slow down on questions that feel easy.</p>
            ) : null}
        </>
    );
}
