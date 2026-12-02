import { useMemo, useState } from 'preact/hooks';
import type { Db, PackRecord } from '../data/db.ts';
import {
    buildRetry,
    buildSession,
    correctIndexOf,
    DONT_KNOW,
    filterPool,
    hasMarkedForRevision,
    hasWeakSpots,
    isDemoAsked,
    mathToPlain,
    optionsOf,
    recordAnswer,
    recordDontKnow,
    scoreSession,
    seededRandom,
    sessionSize,
    STUDY_LENGTHS,
    studyKey,
    type AskedQuestion,
    type StudyHistory,
    type StudyLength,
    type StudyQuestion,
} from '../engine/study.ts';
import { Confirm, Icon, MathText, plural, TopBar, useDbQuery, useKeys, useServices, type QuizSession } from './common.tsx';

const LENGTH_LABEL: Record<StudyLength, string> = {
    warmup: 'Warm-up',
    bench: 'Bench demo',
    mock: 'Full mock',
    everything: 'Everything',
    weak: 'My weak spots',
    revise: 'Marked for revision',
};
const LETTERS = 'ABCD';

type SetupData = { packs: PackRecord[]; history: Record<string, StudyHistory>; moduleName: string | null };

async function readSetup(db: Db, code: string, packId?: string): Promise<SetupData> {
    const [packs, history, modules] = await Promise.all([db.packs(), db.history(), db.modules()]);
    return {
        packs: packs.filter((p) => p.info.moduleCode === code && (!packId || p.info.id === packId)).sort((a, b) => a.info.title.localeCompare(b.info.title)),
        history,
        moduleName: modules.find((m) => m.code === code)?.name ?? null,
    };
}

/** Topic chips merge topics of the same name across packs (packs of one module often share them under different IDs). */
function topicsOf(packs: PackRecord[]) {
    const names: Record<string, string> = {};
    for (const p of packs) for (const t of p.topics) names[t.id] ??= t.name;
    const byName = new Map<string, string[]>();
    for (const p of packs) for (const t of p.topics) if (!(byName.get(t.name) ?? []).includes(t.id)) byName.set(t.name, [...(byName.get(t.name) ?? []), t.id]);
    return { names, chips: [...byName.entries()].map(([name, ids]) => ({ name, ids })) };
}

export function Setup({ code, packId }: { code: string; packId?: string }) {
    const s = useServices();
    const data = useDbQuery((db) => readSetup(db, code, packId), [code, packId]);
    const [topics, setTopics] = useState<Set<string> | null>(null);
    const [demoOnly, setDemoOnly] = useState(false);
    const [length, setLength] = useState<StudyLength>('warmup');
    const [examMode, setExamMode] = useState(false);
    useKeys((e) => {
        if (e.key === 'Escape') s.back();
        else if (e.key === 'Enter') start();
    }, [data, topics, demoOnly, length, examMode]);
    if (!data) return <div class="screen" />;
    const questions = data.packs.flatMap((p) => p.questions);
    const { names, chips } = topicsOf(data.packs);
    const allIds = chips.flatMap((c) => c.ids);
    const pool = filterPool(questions, topics, demoOnly);
    const lengths = STUDY_LENGTHS.filter((l) => (l === 'weak' ? hasWeakSpots(pool, data.history) : l === 'revise' ? hasMarkedForRevision(pool, data.history) : true));
    const chosen = lengths.includes(length) ? length : 'warmup';
    const count = sessionSize(pool, chosen, data.history);
    const topicCount = new Set(pool.map((q) => names[q.topicId])).size;
    const title = packId && data.packs[0] ? data.packs[0].info.title : data.moduleName ? `${code} · ${data.moduleName}` : code;

    const toggle = (ids: string[]) => {
        const next = new Set(topics ?? allIds);
        const on = ids.every((id) => next.has(id));
        for (const id of ids) on ? next.delete(id) : next.add(id);
        setTopics(next.size === allIds.length ? null : next);
    };
    function start() {
        if (!data || count === 0) return;
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        const asked = buildSession(pool, chosen, data.history, seededRandom(seed));
        if (!asked.length) return;
        s.go({ name: 'quiz', session: { moduleCode: code, title, packIds: data.packs.map((p) => p.info.id), asked, examMode, mode: chosen, seed, topicNames: names } });
    }
    /** A group game with the same questions: players join from their phones and vote. */
    function playTogether() {
        if (!data || count === 0) return;
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        const asked = buildSession(pool, chosen, data.history, seededRandom(seed));
        const questions = asked.map((a) => ({
            prompt: a.question.prompt,
            options: optionsOf(a),
            correct: correctIndexOf(a),
            explanation: a.question.explanation,
            sayIt: a.question.sayIt ?? null,
            topic: names[a.question.topicId] ?? a.question.topicId,
        }));
        s.go({ name: 'game', setup: { title, questions } });
    }

    return (
        <div class="screen">
            <TopBar title="New quiz" onBack={s.back} />
            <main class="content narrow">
                <h2 class="screen-heading">
                    <MathText text={title} />
                </h2>
                <h3 class="section-title">Length</h3>
                <div class="choice-list" role="radiogroup">
                    {lengths.map((l) => (
                        <label class={`choice ${chosen === l ? 'on' : ''}`} key={l}>
                            <input type="radio" name="length" checked={chosen === l} onChange={() => setLength(l)} />
                            <span class="grow">{LENGTH_LABEL[l]}</span>
                            <span class="dim">{sessionSize(pool, l, data.history)}</span>
                        </label>
                    ))}
                </div>
                <h3 class="section-title">
                    Topics
                    {topics !== null ? (
                        <button class="text-btn small" onClick={() => setTopics(null)}>
                            Select all
                        </button>
                    ) : null}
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
                <label class="switch-row">
                    <span class="grow">
                        <strong>Exam conditions</strong>
                        <span class="dim small block">
                            {examMode ? 'No feedback until the end; you can change an answer until Next.' : 'Tutor mode: the answer and explanation after each question.'}
                        </span>
                    </span>
                    <input type="checkbox" role="switch" checked={examMode} onChange={(e) => setExamMode((e.target as HTMLInputElement).checked)} />
                </label>
                <div class="start-row">
                    <span class="dim">{count ? `${plural(count, 'question', 'questions')} from ${plural(topicCount, 'topic', 'topics')}` : 'No questions match. Pick at least one topic.'}</span>
                    <span class="row">
                        <button class="tonal-btn big" disabled={count === 0} onClick={playTogether} title="Host a group game: others join from their phones and vote">
                            <Icon name="group" /> Play together
                        </button>
                        <button class="filled-btn big" disabled={count === 0} onClick={start} title="Start (Enter)">
                            Start
                        </button>
                    </span>
                </div>
            </main>
        </div>
    );
}

// ---------------------------------------------------------------------------------------------

export function Quiz({ session }: { session: QuizSession }) {
    const s = useServices();
    const { asked, examMode } = session;
    const [startedAt] = useState(Date.now);
    const [index, setIndex] = useState(0);
    const [answers, setAnswers] = useState<(number | null)[]>(() => asked.map(() => null));
    const [locked, setLocked] = useState(false);
    const [ending, setEnding] = useState(false);
    const [finished, setFinished] = useState<(number | null)[] | null>(null);
    const a = asked[index];
    const options = useMemo(() => optionsOf(a), [a]);
    const right = correctIndexOf(a);
    const chosen = answers[index];
    const revealed = !examMode && locked;

    const record = (choice: number) =>
        s.db.updateHistory(studyKey(a.question), (h) => (choice === DONT_KNOW ? recordDontKnow(h, Date.now()) : recordAnswer(h, choice === right, !examMode, Date.now())));
    const setAnswer = (choice: number) => {
        const next = answers.map((x, i) => (i === index ? choice : x));
        setAnswers(next);
        return next;
    };
    const finish = (final: (number | null)[]) => {
        const score = scoreSession(asked, final, session.topicNames);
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
    };
    const advance = (final = answers) => {
        if (index + 1 >= asked.length) finish(final);
        else {
            setIndex(index + 1);
            setLocked(false);
        }
    };
    const choose = (i: number) => {
        if (locked || i >= options.length) return;
        setAnswer(i);
        if (!examMode) {
            void record(i);
            setLocked(true);
        }
    };
    const dontKnow = () => {
        if (locked) return;
        const next = setAnswer(DONT_KNOW);
        void record(DONT_KNOW);
        if (examMode) advance(next);
        else setLocked(true);
    };
    const next = () => {
        if (revealed) advance();
        else if (examMode && chosen !== null) {
            void record(chosen);
            advance();
        }
    };

    useKeys((e) => {
        if (finished || ending) return;
        const k = e.key.toLowerCase();
        const n = '1234'.indexOf(k) >= 0 ? '1234'.indexOf(k) : 'abcd'.indexOf(k);
        if (n >= 0 && k.length === 1) choose(n);
        else if (k === 'enter' || k === 'arrowright' || k === 'n') next();
        else if (k === '?' || k === 'k' || k === 'x') dontKnow();
        else if (k === 'escape') setEnding(true);
        else return;
        e.preventDefault();
    }, [index, answers, locked, finished, ending]);

    if (finished) {
        return (
            <Results
                session={session}
                answers={finished}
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
        if (!revealed) return chosen === i ? 'picked' : '';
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
                </p>
                <MathText block class="prompt" text={a.question.prompt} />
                <div class="options" role="group" aria-label="Answers">
                    {options.map((o, i) => (
                        <button
                            key={i}
                            class={`option ${stateOf(i)}`}
                            onClick={() => choose(i)}
                            disabled={locked}
                            aria-pressed={chosen === i}
                            aria-label={`Option ${LETTERS[i]}: ${mathToPlain(o)}`}>
                            <span class="letter">{LETTERS[i]}</span>
                            <MathText class="grow" text={o} />
                            {stateOf(i) === 'right' ? <Icon name="check" /> : stateOf(i) === 'wrong' ? <Icon name="close" /> : null}
                        </button>
                    ))}
                </div>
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
                <p class="keys-hint">1–4 or A–D to answer · Enter for next · ? for Don't know · Esc to end</p>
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

function Results({ session, answers, onRetry }: { session: QuizSession; answers: (number | null)[]; onRetry: (questions: StudyQuestion[], label: string) => void }) {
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
            {yours !== undefined ? (
                <p class="wrong-text">
                    Your answer: <MathText text={optionsOf(a)[yours]} />
                </p>
            ) : (
                <p class="amber">You skipped this (don't know)</p>
            )}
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
