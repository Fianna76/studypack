import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import { DEFAULT_DURATION_MS, type GameQuestion } from '../game/engine.ts';
import { DURATIONS, HostSession, openExternal, tauriTransport, type GameTransport } from '../game/host.ts';
import { qrPath } from '../game/qr.ts';
import { normalizeRelay, RelayTransport } from '../game/relay.ts';
import { Confirm, Icon, MathText, plural, TopBar, useDbQuery, useKeys, useServices } from './common.tsx';
import { Setup } from './quiz.tsx';

declare const __RELAY_URL__: string;

/** The relay for online rooms: the one set in the lobby, else the one built in (game/relay.json), else none. */
export const RELAY_KEY = 'relayUrl';
export async function relayUrl(db: import('../data/db.ts').Db): Promise<string | null> {
    const saved = await db.getSetting<string>(RELAY_KEY);
    return normalizeRelay(saved ?? (typeof __RELAY_URL__ === 'string' ? __RELAY_URL__ : ''));
}

const SHAPES = ['▲', '◆', '●', '■'];
const LETTERS = 'ABCD';

export type GameSetup = { title: string; questions: GameQuestion[] };

async function playerAssets() {
    const [page, katex] = await Promise.all([fetch('player/index.html').then((r) => r.text()), fetch('player/katex.js').then((r) => r.text())]);
    return { page, katex };
}

/**
 * Hosting a group game ("Play together"): players join from their own phones or laptops on the same network, by the
 * QR code or the address, and vote on each question; this screen is the one everyone watches.
 */
export function GameHost({ setup, transport = tauriTransport() }: { setup: GameSetup; transport?: GameTransport | null }) {
    const s = useServices();
    // Read once: the relay address decides whether the game also gets an online room.
    const relay = useDbQuery((db) => relayUrl(db), []);
    const [session, setSession] = useState<HostSession | null>(null);
    useEffect(() => {
        if (relay === undefined || session) return;
        const online = relay ? new RelayTransport(relay) : null;
        if (transport || online) setSession(new HostSession(transport, setup.title, setup.questions, DEFAULT_DURATION_MS, online));
    }, [relay]);
    const [, setTick] = useState(0);
    const [ending, setEnding] = useState(false);
    // "Play another quiz": choosing a module or pack, then setting it up; the game (and everyone in it) stays open.
    const [picking, setPicking] = useState<null | { code?: string; packId?: string }>(null);
    useEffect(() => {
        if (!session) return;
        const off = session.subscribe(() => setTick((t) => t + 1));
        void playerAssets().then((a) => session.open(a));
        return () => {
            off();
            session.close();
        };
    }, [session]);

    const e = session?.engine;
    useKeys((ev) => {
        if (picking) return; // The next quiz's screens handle their own keys.
        if (!session || !e) {
            if (ev.key === 'Escape') s.back();
            return;
        }
        if (ev.key === 'Escape') setEnding(true);
        else if (ev.key === 'Enter' || ev.key === ' ' || ev.key === 'ArrowRight') {
            if (e.phase === 'lobby' && e.playerCount > 0) session.start();
            else if (e.phase === 'question') session.revealNow();
            else if (e.phase === 'reveal' || e.phase === 'leaderboard') session.next();
            else return;
        } else if ((ev.key === 'h' || ev.key === 'H') && (e.phase === 'reveal' || e.phase === 'leaderboard')) session.hold(!e.held);
        else return;
        ev.preventDefault();
    }, [session, picking]);

    if (!session || !e) {
        return (
            <div class="screen">
                <TopBar title="Play together" onBack={s.back} />
                {relay === undefined ? null : (
                    <div class="content narrow">
                        <p class="center dim">
                            Hosting a game needs the StudyPack desktop or Android app (it runs a small server for players on the same Wi-Fi), or an online
                            relay for players anywhere.
                        </p>
                        <RelaySetting />
                    </div>
                )}
            </div>
        );
    }
    const state = e.publicState(Date.now());
    const leave = () => (e.phase === 'lobby' || e.phase === 'end' ? s.back() : setEnding(true));
    const pickNext = () => setPicking({});

    if (picking?.code) {
        return (
            <Setup
                key={`${picking.code}:${picking.packId ?? ''}`}
                code={picking.code}
                packId={picking.packId}
                onBack={() => setPicking({})}
                onQueue={(next) => {
                    session.queue(next.title, next.questions);
                    setPicking(null);
                }}
            />
        );
    }
    if (picking) return <NextQuiz onBack={() => setPicking(null)} onPick={(code, packId) => setPicking({ code, packId })} />;

    return (
        <div class="screen game">
            <TopBar title={e.title} onBack={leave}>
                {e.phase !== 'lobby' && e.phase !== 'end' ? (
                    <>
                        <span class="dim">
                            {session.online && session.onlineStatus === 'online'
                                ? `Room ${session.online.code} · ${session.online.url.replace(/^https?:\/\//, '').replace(/\/r\/.*$/, '')}`
                                : session.localUrl
                                  ? `Join: ${session.localUrl.replace('http://', '')}`
                                  : ''}{' '}
                            · {e.playerCount} playing
                            {session.queued ? ` · Up next: ${session.queued.title}` : ''}
                        </span>
                        <button class="text-btn" onClick={pickNext} title="Queue the next quiz: its lobby opens when this one ends">
                            Queue next quiz
                        </button>
                        <button class="text-btn" onClick={() => setEnding(true)}>
                            End game
                        </button>
                    </>
                ) : null}
            </TopBar>
            <main class="content game-main">
                {e.phase === 'lobby' ? <Lobby session={session} onChange={pickNext} /> : null}
                {e.phase === 'question' && state.question ? <QuestionView session={session} /> : null}
                {e.phase === 'reveal' && state.reveal ? <RevealView session={session} /> : null}
                {e.phase === 'leaderboard' ? <Leaderboard session={session} /> : null}
                {e.phase === 'end' ? <Podium session={session} onDone={s.back} onAnother={pickNext} /> : null}
            </main>
            {ending ? (
                <Confirm
                    title="End the game?"
                    body="Players see the final scores. Questions not yet played are skipped."
                    confirm="End game"
                    onCancel={() => setEnding(false)}
                    onConfirm={() => {
                        setEnding(false);
                        session.finish();
                    }}
                />
            ) : null}
        </div>
    );
}

/** The relay address for online rooms (any network, eduroam included), saved on this computer. */
function RelaySetting() {
    const { db } = useServices();
    const current = useDbQuery((d) => relayUrl(d), []);
    const [value, setValue] = useState<string | null>(null);
    const [open, setOpen] = useState(false);
    const shown = value ?? current ?? '';
    const valid = shown.trim() === '' || normalizeRelay(shown) !== null;
    if (current && !open) {
        return (
            <p class="dim small">
                Online relay: {current.replace(/^https:\/\//, '')}{' '}
                <button class="text-btn small" onClick={() => setOpen(true)}>
                    Change
                </button>
            </p>
        );
    }
    return (
        <div class="relay-setting">
            <label class="field">
                <span>Online relay address (for players on other networks or eduroam)</span>
                <input type="url" placeholder="https://studypack-relay.your-name.workers.dev" value={shown} onInput={(ev) => setValue((ev.target as HTMLInputElement).value)} spellcheck={false} />
            </label>
            {!valid ? <p class="error small">That isn't a web address.</p> : null}
            <div class="row">
                <button
                    class="tonal-btn"
                    disabled={!valid || value === null}
                    onClick={async () => {
                        await db.setSetting(RELAY_KEY, normalizeRelay(shown) ?? '');
                        setOpen(false);
                        setValue(null);
                    }}>
                    Save
                </button>
                <span class="dim small">Takes effect for the next game. Set up once with relay/README.md in the StudyPack repository.</span>
            </div>
        </div>
    );
}

function Lobby({ session, onChange }: { session: HostSession; onChange: () => void }) {
    const e = session.engine;
    const url = session.joinUrl;
    const qr = useMemo(() => (url ? qrPath(url) : null), [url]);
    const st = e.publicState(Date.now());
    const players = st.players;
    const online = session.online;
    const isOnline = !!online && session.onlineStatus === 'online';
    return (
        <div class="lobby">
            <section class="join-card">
                <h2>{isOnline ? 'Join from any network' : 'Join on your phone'}</h2>
                <p class="dim">{isOnline ? 'Scan the code, or go to the address below and enter the room code:' : 'Same Wi-Fi as this computer, then scan or open:'}</p>
                {qr ? (
                    <svg class="qr" viewBox={`0 0 ${qr.size} ${qr.size}`} role="img" aria-label={`QR code for ${url}`}>
                        <rect width={qr.size} height={qr.size} fill="#fff" />
                        <path d={qr.d} fill="#000" />
                    </svg>
                ) : null}
                {isOnline ? (
                    <>
                        <p class="room-code" aria-label={`Room code ${online!.code}`}>
                            {online!.code}
                        </p>
                        <p class="join-url small-url">{online!.url.replace(/^https?:\/\//, '').replace(/\/r\/.*$/, '')}</p>
                    </>
                ) : url ? (
                    <p class="join-url">{url.replace('http://', '')}</p>
                ) : session.error ? null : (
                    <p class="dim">Starting…</p>
                )}
                {online && session.onlineStatus !== 'online' ? (
                    <p class="dim small">{session.onlineStatus === 'connecting' ? 'Connecting the online room…' : 'Online room unavailable (no internet?). Players on the same Wi-Fi can still join.'}</p>
                ) : null}
                {isOnline && session.localUrl ? <p class="dim small">Same Wi-Fi also works: {session.localUrl.replace('http://', '')}</p> : null}
                {!isOnline && session.info && session.info.addresses.length > 1 ? (
                    <p class="dim small">Other networks: {session.info.addresses.slice(1).map((a) => `${a}:${session.info!.port}`).join(' · ')}</p>
                ) : null}
                {session.error ? <p class="error">{session.error}</p> : null}
                {!online || session.onlineStatus === 'offline' ? <RelaySetting /> : null}
            </section>
            <section class="lobby-side">
                <h2>
                    {players.length} player{players.length === 1 ? '' : 's'}
                </h2>
                <div class="player-chips">
                    {players.length === 0 ? <p class="dim">Waiting for players…</p> : null}
                    {players.map((p) => (
                        <span class={`player-chip ${p.id === st.hostId ? 'is-host' : ''}`} key={p.id} title={p.id === st.hostId ? `${p.name} is the host` : undefined}>
                            {p.id === st.hostId ? <span aria-label="host">👑 </span> : null}
                            {p.name}
                            {p.id !== st.hostId ? (
                                <button class="chip-x" title={`Make ${p.name} the host`} aria-label={`Make ${p.name} the host`} onClick={() => session.makeHost(p.id)}>
                                    👑
                                </button>
                            ) : null}
                            <button class="chip-x" title={`Remove ${p.name}`} aria-label={`Remove ${p.name}`} onClick={() => session.remove(p.id)}>
                                <Icon name="close" size={14} />
                            </button>
                        </span>
                    ))}
                </div>
                <h3 class="section-title">Time per question</h3>
                <div class="chips">
                    {DURATIONS.map((ms) => (
                        <button key={ms} class={`chip ${e.durationMs === ms ? 'on' : ''}`} aria-pressed={e.durationMs === ms} onClick={() => session.setDuration(ms)}>
                            {ms / 1000} s
                        </button>
                    ))}
                </div>
                <p class="dim small">
                    {e.questions.length} questions. A right answer scores 500–1,000 points (faster is more), plus a bonus for answers in a row. After each
                    answer and leaderboard the game moves on by itself after 30 s.
                </p>
                <p class="dim small">
                    {st.hostId
                        ? `👑 ${players.find((p) => p.id === st.hostId)?.name} is the host: they can start and run the game from their phone (and hand it to someone else).`
                        : 'The first player to join becomes the host and can run the game from their phone.'}
                </p>
                <div class="row">
                    <button class="tonal-btn big" onClick={onChange} title="Pick another quiz: everyone stays in the lobby">
                        Change quiz
                    </button>
                    <button class="filled-btn big grow" disabled={players.length === 0} onClick={() => session.start()} title="Start (Enter)">
                        Start game
                    </button>
                </div>
            </section>
        </div>
    );
}

function Tiles({ options, correct, counts }: { options: string[]; correct?: number; counts?: number[] }) {
    const max = counts ? Math.max(1, ...counts) : 1;
    return (
        <div class="tiles">
            {options.map((o, i) => (
                <div key={i} class={`tile t${i} ${correct === undefined ? '' : i === correct ? 'is-right' : 'is-faded'}`}>
                    <span class="shape">{SHAPES[i]}</span>
                    <MathText class="grow" text={o} />
                    {counts ? (
                        <span class="votes" title={`${counts[i]} votes`}>
                            <span class="vote-bar" style={{ width: `${(counts[i] / max) * 100}%` }} />
                            {counts[i]}
                        </span>
                    ) : null}
                    {correct === i ? <Icon name="check" size={26} /> : null}
                </div>
            ))}
        </div>
    );
}

function QuestionView({ session }: { session: HostSession }) {
    const e = session.engine;
    const st = e.publicState(Date.now());
    const q = st.question!;
    const answered = st.players.filter((p) => p.answered).length;
    const seconds = Math.ceil(st.remainingMs / 1000);
    return (
        <div class="game-question">
            <div class="row">
                <span class="topic-label grow">
                    Question {st.q + 1} of {st.total} · {q.topic}
                </span>
                <span class={`countdown ${seconds <= 5 ? 'low' : ''}`}>{seconds}</span>
            </div>
            <div class="progress">
                <div style={{ width: `${(st.remainingMs / st.durationMs) * 100}%` }} />
            </div>
            <MathText block class="game-prompt" text={q.prompt} />
            <Tiles options={q.options} />
            <div class="row game-foot">
                <span class="grow">
                    <strong>{answered}</strong> of {st.players.length} answered
                    <span class="answered-dots">
                        {st.players.map((p) => (
                            <span key={p.id} class={`dot ${p.answered ? 'on' : ''}`} title={p.name} />
                        ))}
                    </span>
                </span>
                <button class="tonal-btn" onClick={() => session.revealNow()} title="Reveal now (Enter)">
                    Reveal now
                </button>
            </div>
        </div>
    );
}

function RevealView({ session }: { session: HostSession }) {
    const st = session.engine.publicState(Date.now());
    const q = st.question!;
    const r = st.reveal!;
    const group =
        r.groupChoice === null
            ? r.answeredCount
                ? 'The group was split.'
                : 'Nobody answered.'
            : `The group chose ${SHAPES[r.groupChoice]} ${LETTERS[r.groupChoice]}: ${r.groupRight ? 'right!' : 'not right.'}`;
    const last = st.q + 1 >= st.total;
    return (
        <div class="game-question">
            <span class="topic-label">
                Question {st.q + 1} of {st.total} · {q.topic}
            </span>
            <MathText block class="game-prompt" text={q.prompt} />
            <Tiles options={q.options} correct={r.correct} counts={r.counts} />
            <div class={`group-line ${r.groupRight ? 'right' : 'wrong'}`}>
                {group} {r.rightCount} of {st.players.length} right.
            </div>
            <div class="card game-why">
                <h4>Why</h4>
                <MathText block text={r.explanation} />
                {r.sayIt ? (
                    <div class="say-it">
                        <h4>Say it</h4>
                        <MathText block text={r.sayIt} />
                    </div>
                ) : null}
            </div>
            <div class="row game-foot">
                <span class="grow dim">
                    {st.held ? 'Held for discussion' : st.nextInMs > 0 ? `${last ? 'Final results' : 'Leaderboard'} in ${Math.ceil(st.nextInMs / 1000)} s` : ''}
                </span>
                <HoldButton session={session} held={st.held} />
                <button class="filled-btn big" onClick={() => session.next()} title="Next (Enter)">
                    {last ? 'Final results' : 'Leaderboard'}
                </button>
            </div>
        </div>
    );
}

/** Keeps the reveal or leaderboard up while the group talks it through, or lets it move on by itself again. */
function HoldButton({ session, held }: { session: HostSession; held: boolean }) {
    return (
        <button class="tonal-btn" onClick={() => session.hold(!held)} title={held ? 'Let it run on (H)' : 'Hold for discussion (H)'}>
            <Icon name={held ? 'play' : 'pause'} /> {held ? 'Let it run on' : 'Hold for discussion'}
        </button>
    );
}

function Leaderboard({ session }: { session: HostSession }) {
    const st = session.engine.publicState(Date.now());
    return (
        <div class="game-board">
            <h2>Leaderboard</h2>
            <ol class="board">
                {st.leaderboard.slice(0, 8).map((p) => (
                    <li key={p.id}>
                        <span class="board-rank">{p.rank}</span>
                        <span class="grow">{p.name}</span>
                        <span class="board-score">{p.score.toLocaleString()}</span>
                    </li>
                ))}
            </ol>
            <div class="row game-foot">
                <span class="grow dim">{st.held ? 'Held for discussion' : `Question ${st.q + 2} of ${st.total} in ${Math.ceil(st.nextInMs / 1000)} s`}</span>
                <HoldButton session={session} held={st.held} />
                <button class="filled-btn big" onClick={() => session.next()} title="Next question (Enter)">
                    Next question
                </button>
            </div>
        </div>
    );
}

function Podium({ session, onDone, onAnother }: { session: HostSession; onDone: () => void; onAnother: () => void }) {
    const st = session.engine.publicState(Date.now());
    const top = st.leaderboard.slice(0, 3);
    const order = [top[1], top[0], top[2]];
    const summary = st.summary;
    return (
        <div class="game-board">
            <h2>Final results</h2>
            <div class="podium">
                {order.map((p, i) =>
                    p ? (
                        <div key={p.id} class={`step step${[2, 1, 3][i]}`}>
                            <span class="podium-name">{p.name}</span>
                            <span class="podium-score">{p.score.toLocaleString()}</span>
                            <div class="block">{p.rank}</div>
                        </div>
                    ) : (
                        <div key={i} class="step empty" />
                    ),
                )}
            </div>
            {st.leaderboard.length > 3 ? (
                <ol class="board compact" start={4}>
                    {st.leaderboard.slice(3).map((p) => (
                        <li key={p.id}>
                            <span class="board-rank">{p.rank}</span>
                            <span class="grow">{p.name}</span>
                            <span class="board-score">{p.score.toLocaleString()}</span>
                        </li>
                    ))}
                </ol>
            ) : null}
            {summary ? (
                <>
                    <h3 class="section-title">
                        Review: the group's choice was right on {summary.groupRightCount} of {summary.questions.length} questions
                    </h3>
                    {summary.questions.map((q, i) => (
                        <details class="card game-review" key={i}>
                            <summary>
                                <span class={q.groupRight ? 'right-text' : 'wrong-text'}>{q.groupRight ? '✓' : '✗'}</span>
                                <span class="grow">
                                    {i + 1}. <MathText text={q.prompt} />
                                </span>
                                <span class="dim small">
                                    {q.rightCount}/{q.answeredCount} right
                                </span>
                            </summary>
                            <span class="topic-label">{q.topic}</span>
                            <Tiles options={q.options} correct={q.correctIndex} counts={q.counts} />
                            <p class={`group-line ${q.groupRight ? 'right' : 'wrong'}`}>
                                {q.groupChoice === null
                                    ? q.answeredCount
                                        ? 'The group was split.'
                                        : 'Nobody answered.'
                                    : `The group chose ${SHAPES[q.groupChoice]} ${LETTERS[q.groupChoice]}: ${q.groupRight ? 'right.' : 'not right.'}`}
                            </p>
                            <div class="game-why">
                                <h4>Why</h4>
                                <MathText block text={q.explanation} />
                                {q.sayIt ? (
                                    <div class="say-it">
                                        <h4>Say it</h4>
                                        <MathText block text={q.sayIt} />
                                    </div>
                                ) : null}
                            </div>
                        </details>
                    ))}
                </>
            ) : null}
            <div class="row game-foot">
                <span class="grow" />
                <button class="tonal-btn big" onClick={onDone}>
                    Done
                </button>
                {/* Another quiz in the same game: everyone stays, and its lobby opens on their screens. */}
                {session.queued ? (
                    <button class="filled-btn big" onClick={() => session.openQueued()}>
                        Open the lobby for {session.queued.title}
                    </button>
                ) : (
                    <button class="filled-btn big" onClick={onAnother}>
                        Play another quiz
                    </button>
                )}
            </div>
        </div>
    );
}

/** "Play another quiz": a module (all its packs) or one pack, for the next quiz of the game being hosted. */
function NextQuiz({ onBack, onPick }: { onBack: () => void; onPick: (code: string, packId?: string) => void }) {
    const modules = useDbQuery(async (db) => {
        const [mods, packs] = await Promise.all([db.modules(), db.packs()]);
        return mods
            .map((m) => ({ ...m, packs: packs.filter((p) => p.info.moduleCode === m.code).sort((a, b) => a.info.title.localeCompare(b.info.title)) }))
            .filter((m) => m.packs.length);
    }, []);
    useKeys((ev) => {
        if (ev.key !== 'Escape') return;
        ev.preventDefault();
        onBack();
    }, [onBack]);
    return (
        <div class="screen">
            <TopBar title="Next quiz" onBack={onBack} />
            <main class="content narrow">
                <p class="dim">Pick the next quiz for this game. Everyone stays in the lobby: nobody needs to join again.</p>
                {modules?.map((m) => (
                    <section key={m.code}>
                        <h3 class="section-title">{m.name ? `${m.code} · ${m.name}` : m.code}</h3>
                        <div>
                            {m.packs.length > 1 ? (
                                <button class="card list-item pick-row" onClick={() => onPick(m.code)}>
                                    <span class="grow">All packs</span>
                                    <span class="dim small">{plural(m.packs.reduce((a, p) => a + p.questions.length, 0), 'question', 'questions')}</span>
                                </button>
                            ) : null}
                            {m.packs.map((p) => (
                                <button class="card list-item pick-row" key={p.info.id} onClick={() => onPick(m.code, p.info.id)}>
                                    <span class="grow">{p.info.title}</span>
                                    <span class="dim small">{plural(p.questions.length, 'question', 'questions')}</span>
                                </button>
                            ))}
                        </div>
                    </section>
                ))}
            </main>
        </div>
    );
}

/**
 * Someone else's group game, played in the app: the host's player page (same Wi-Fi or online room) in a frame, rather
 * than in the browser. Leave takes the player out of the game (the page tells the host) and comes back, ready to join
 * the next one.
 */
export function PlayerScreen({ url }: { url: string }) {
    const s = useServices();
    const frame = useRef<HTMLIFrameElement>(null);
    const [leaving, setLeaving] = useState(false);
    const leave = () => {
        setLeaving(false);
        const target = frame.current?.contentWindow;
        if (!target) return s.back();
        let done = false;
        const finish = () => {
            if (done) return;
            done = true;
            window.removeEventListener('message', onMessage);
            s.back();
        };
        const onMessage = (e: MessageEvent) => e.source === target && e.data === 'studypack:left' && finish();
        window.addEventListener('message', onMessage);
        // The page answers once the host has taken the player out; after a second the app goes back regardless.
        target.postMessage('studypack:leave', '*');
        window.setTimeout(finish, 1000);
    };
    useKeys((ev) => {
        if (ev.key !== 'Escape') return;
        ev.preventDefault();
        setLeaving(true);
    }, []);
    return (
        <div class="screen">
            <TopBar title="Join a game" onBack={() => setLeaving(true)}>
                <span class="dim small">{url.replace(/^https?:\/\//, '')}</span>
                <button class="text-btn" onClick={() => openExternal(url)} title="If the game does not load here, play it in the browser">
                    Open in browser
                </button>
                <button class="text-btn" onClick={() => setLeaving(true)}>
                    Leave
                </button>
            </TopBar>
            <iframe ref={frame} class="player-frame" src={url} title="The group game" allow="clipboard-write" />
            {leaving ? (
                <Confirm
                    title="Leave the game?"
                    body="You leave the game and come back here, ready to join another one."
                    confirm="Leave"
                    onCancel={() => setLeaving(false)}
                    onConfirm={leave}
                />
            ) : null}
        </div>
    );
}
