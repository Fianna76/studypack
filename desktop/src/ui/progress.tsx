import type { Db } from '../data/db.ts';
import {
    calibrationOf,
    dueCount,
    MASTERY_LEVELS,
    MASTERY_NAMES,
    masteryCounts,
    type Confidence,
    type Mastery,
    type MasteryCounts,
} from '../engine/recall.ts';
import { buildSession, seededRandom } from '../engine/study.ts';
import { DEFAULT_QUIZ_OPTIONS, plural, QUIZ_OPTIONS_KEY, TopBar, useDbQuery, useKeys, useServices, type QuizOptions } from './common.tsx';
import { CalibrationTable } from './quiz.tsx';

async function readProgress(db: Db, code: string) {
    const [packs, history, answers, modules, options] = await Promise.all([
        db.packs(),
        db.history(),
        db.answers(),
        db.modules(),
        db.getSetting<Partial<QuizOptions>>(QUIZ_OPTIONS_KEY),
    ]);
    const mine = packs.filter((p) => p.info.moduleCode === code);
    const ids = new Set(mine.map((p) => p.info.id));
    return {
        packs: mine,
        history,
        moduleName: modules.find((m) => m.code === code)?.name ?? null,
        answers: answers.filter((a) => ids.has(a.packId) && a.confidence),
        options: { ...DEFAULT_QUIZ_OPTIONS, ...(options ?? {}) },
    };
}

/** A bar split by how many questions are at each mastery level, weakest on the left. */
function MasteryBar({ counts }: { counts: MasteryCounts }) {
    return (
        <div class="mastery-bar" role="img" aria-label={MASTERY_LEVELS.map((m) => `${MASTERY_NAMES[m]} ${counts.counts[m]}`).join(', ')}>
            {MASTERY_LEVELS.map((m) => (counts.counts[m] ? <span key={m} class={`m-${m}`} style={{ flexGrow: counts.counts[m] }} /> : null))}
        </div>
    );
}

/** A module's progress: how well each topic is known, what is due for review, and how sure answers were. */
export function Progress({ code }: { code: string }) {
    const s = useServices();
    const data = useDbQuery((db) => readProgress(db, code), [code]);
    useKeys((e) => {
        if (e.key === 'Escape') s.back();
    }, []);
    if (!data) return <div class="screen" />;
    const now = Date.now();
    const questions = data.packs.flatMap((p) => p.questions);
    const overall = masteryCounts(questions, data.history);
    const due = dueCount(questions, data.history, now);
    const names: Record<string, string> = {};
    for (const p of data.packs) for (const t of p.topics) names[t.id] ??= t.name;
    const byName = new Map<string, typeof questions>();
    for (const q of questions) {
        const n = names[q.topicId] ?? q.topicId;
        byName.set(n, [...(byName.get(n) ?? []), q]);
    }
    const topics = [...byName.entries()]
        .map(([name, qs]) => ({ name, counts: masteryCounts(qs, data.history), due: dueCount(qs, data.history, now) }))
        .sort((a, b) => a.counts.percent - b.counts.percent);
    const calibration = calibrationOf(data.answers.map((a) => ({ confidence: a.confidence as Confidence, correct: a.correct })));
    const review = () => {
        const seed = (Date.now() ^ Math.floor(Math.random() * 1e9)) >>> 0;
        const asked = buildSession(questions, 'due', data.history, seededRandom(seed), undefined, Date.now(), true);
        if (!asked.length) return;
        const title = `${code}: review`;
        s.go({
            name: 'quiz',
            session: {
                moduleCode: code,
                title,
                packIds: data.packs.map((p) => p.info.id),
                asked,
                examMode: false,
                mode: 'due',
                seed,
                topicNames: names,
                options: { ...data.options, relearn: true, mixTopics: true },
            },
        });
    };
    return (
        <div class="screen">
            <TopBar title={`Progress · ${code}`} onBack={s.back} />
            <main class="content narrow progress-screen">
                <h2 class="screen-heading">{overall.percent}% proficient or better</h2>
                <MasteryBar counts={overall} />
                <p class="mastery-legend">
                    {MASTERY_LEVELS.map((m: Mastery) => (
                        <span key={m}>
                            <span class={`swatch m-${m}`} /> {MASTERY_NAMES[m]} {overall.counts[m]}
                        </span>
                    ))}
                </p>
                <p class="dim small">A question's level goes up as you keep remembering it over longer gaps, and drops when you miss it.</p>
                <div class="start-row">
                    <span>{due ? `${plural(due, 'question', 'questions')} due for review` : 'Nothing due for review'}</span>
                    {due ? (
                        <button class="filled-btn big" onClick={review}>
                            Review now
                        </button>
                    ) : null}
                </div>
                <h3 class="section-title">By topic, weakest first</h3>
                <div class="card topic-table">
                    {topics.map((t) => (
                        <div class="topic-progress" key={t.name}>
                            <div class="row">
                                <span class="grow">{t.name}</span>
                                <span class="dim num">
                                    {MASTERY_NAMES[t.counts.level]} · {t.counts.percent}%{t.due ? ` · ${t.due} due` : ''}
                                </span>
                            </div>
                            <MasteryBar counts={t.counts} />
                        </div>
                    ))}
                </div>
                {data.answers.length ? (
                    <CalibrationTable calibration={calibration} />
                ) : (
                    <>
                        <h3 class="section-title">How sure you were</h3>
                        <p class="dim">Say how sure you are when you answer, and this shows how often you are right at each level.</p>
                    </>
                )}
            </main>
        </div>
    );
}
