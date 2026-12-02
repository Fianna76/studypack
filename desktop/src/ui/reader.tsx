import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import { extractPdf } from '../data/pdf.ts';
import { absolute, buildBook, locate, nextChapterAfter, pageOfWord, positionForPage, type NotesBook, type NotesChapter } from '../engine/notes.ts';
import {
    clampWpm,
    countWords,
    durationMs,
    estimateMs,
    nextSentenceStart,
    paragraphRanges,
    sentenceStartOf,
    snapWpm,
    tokenize,
    WPM,
    type TokenizedText,
} from '../engine/rsvp.ts';
import { Icon, plural, TopBar, useKeys, useServices } from './common.tsx';
import { noteBytes } from './notes.tsx';

const WPM_KEY = 'rsvp_wpm';

function chapterLabel(c: NotesChapter): string {
    if (c.title) return c.title;
    if (c.kind === 'front') return 'Title page and contents';
    const last = c.firstPage + c.pageStarts.length - 1;
    return last > c.firstPage ? `Pages ${c.firstPage + 1}–${last + 1}` : `Page ${c.firstPage + 1}`;
}

function minutes(ms: number): string {
    const m = Math.round(ms / 60000);
    return m < 1 ? 'under a minute' : m === 1 ? '1 min' : `${m} min`;
}

/**
 * Speed reading a notes PDF: words flash at a fixed point, aligned on their optimal recognition point (the red letter).
 * The notes are split into sections; reading starts at section 1 (past the title page and contents) and stops before
 * the sources. The exact word is remembered.
 */
export function Reader({ noteId, page }: { noteId: number; page?: number }) {
    const s = useServices();
    const [book, setBook] = useState<NotesBook | null>(null);
    const [title, setTitle] = useState('');
    const [status, setStatus] = useState<'loading' | 'ready' | 'empty' | 'failed'>('loading');
    const [chapter, setChapter] = useState(0);
    const [index, setIndex] = useState(0);
    const [playing, setPlaying] = useState(false);
    const [finished, setFinished] = useState(false);
    const [wpm, setWpm] = useState(WPM.default);
    const [textView, setTextView] = useState(false);
    const [sections, setSections] = useState(false);
    const shown = useRef(0);

    // Load (text cached after the first time).
    useEffect(() => {
        let live = true;
        (async () => {
            const note = await s.db.note(noteId);
            if (!note) throw new Error('missing');
            setTitle(note.title);
            const saved = await s.db.getSetting<number>(WPM_KEY);
            if (saved) setWpm(clampWpm(saved));
            let text = await s.db.noteText(noteId);
            if (!text) {
                const bytes = await noteBytes(s.db, noteId);
                if (!bytes) throw new Error('missing');
                text = await extractPdf(bytes);
                await s.db.cacheNoteText(noteId, text);
            }
            const b = buildBook(text, countWords);
            if (!live) return;
            if (!b.totalWords) return setStatus('empty');
            const start = page !== undefined ? positionForPage(b, page) : (note.rsvpWord >= 0 && locate(b, note.rsvpWord)) || { chapter: b.firstBody, index: 0 };
            setBook(b);
            setChapter(start.chapter);
            setIndex(start.index);
            setStatus('ready');
        })().catch(() => live && setStatus('failed'));
        return () => {
            live = false;
        };
    }, [noteId]);

    const tokens = useMemo(() => {
        const cache = new Map<number, TokenizedText>();
        return (c: number) => {
            if (!book) return null;
            if (!cache.has(c)) cache.set(c, tokenize(book.chapters[c].paragraphs));
            return cache.get(c)!;
        };
    }, [book]);
    const text = tokens(chapter);
    const word = text?.words[index];

    // Remember the position (debounced, and on leaving).
    const save = () => {
        if (!book || !book.chapters[chapter]) return;
        void s.db.setReadingPosition(noteId, pageOfWord(book.chapters[chapter], index), absolute(book, { chapter, index }));
    };
    const saveRef = useRef(save);
    saveRef.current = save;
    useEffect(() => {
        const t = setTimeout(() => saveRef.current(), 1500);
        return () => clearTimeout(t);
    }, [chapter, index]);
    useEffect(() => () => saveRef.current(), []);

    // Playback.
    useEffect(() => {
        if (!playing || !text || !word || !book) return;
        const t = setTimeout(() => {
            shown.current++;
            if (index + 1 < text.words.length) setIndex(index + 1);
            else {
                const next = nextChapterAfter(book, chapter);
                if (next === null) {
                    setPlaying(false);
                    setFinished(true);
                } else {
                    setChapter(next);
                    setIndex(0);
                }
            }
        }, durationMs(word, wpm, shown.current));
        return () => clearTimeout(t);
    }, [playing, index, chapter, wpm, text, word, book]);

    const play = (on: boolean) => {
        if (on) {
            shown.current = 0;
            setFinished(false);
            setTextView(false);
        }
        setPlaying(on);
        if (!on) save();
    };
    const seek = (c: number, i: number) => {
        setChapter(c);
        setIndex(i);
        setFinished(false);
        shown.current = 0;
    };
    const prevSentence = () => {
        if (!text || !book) return;
        const start = sentenceStartOf(text, index);
        // In the first words of a sentence, go to the one before; at the start of a section, into the previous one.
        const target = index - start > 1 ? start : sentenceStartOf(text, Math.max(0, start - 1));
        if (start === 0 && index <= 1 && chapter > 0) {
            const prev = tokens(chapter - 1)!;
            return seek(chapter - 1, sentenceStartOf(prev, prev.words.length - 1));
        }
        seek(chapter, target);
    };
    const nextSentence = () => {
        if (!text || !book) return;
        const n = nextSentenceStart(text, index);
        if (n !== null) seek(chapter, n);
        else if (chapter + 1 < book.chapters.length) seek(chapter + 1, 0);
    };
    const section = (delta: number) => {
        if (!book) return;
        if (delta < 0 && index > 20) return seek(chapter, 0);
        const c = Math.max(0, Math.min(book.chapters.length - 1, chapter + delta));
        seek(c, 0);
    };
    const changeWpm = (value: number, persist = true) => {
        const v = snapWpm(value);
        setWpm(v);
        if (persist) void s.db.setSetting(WPM_KEY, v, false);
    };

    useKeys((e) => {
        if (status !== 'ready') {
            if (e.key === 'Escape') s.back();
            return;
        }
        if (e.key === ' ' || e.key === 'k') play(!playing);
        else if (e.key === 'ArrowLeft' && e.shiftKey) section(-1);
        else if (e.key === 'ArrowRight' && e.shiftKey) section(1);
        else if (e.key === 'ArrowLeft') prevSentence();
        else if (e.key === 'ArrowRight') nextSentence();
        else if (e.key === '[') section(-1);
        else if (e.key === ']') section(1);
        else if (e.key === 'ArrowUp') changeWpm(wpm + WPM.step);
        else if (e.key === 'ArrowDown') changeWpm(wpm - WPM.step);
        else if (e.key === 't') (setPlaying(false), setTextView(!textView));
        else if (e.key === 'l') setSections(!sections);
        else if (e.key === 'Escape') {
            if (sections) setSections(false);
            else if (textView) setTextView(false);
            else s.back();
        } else return;
        e.preventDefault();
    }, [status, playing, index, chapter, wpm, textView, sections, text, book]);

    if (status !== 'ready' || !book || !text) {
        return (
            <div class="screen">
                <TopBar title={title || 'Speed reading'} onBack={s.back} />
                <p class="center dim">
                    {status === 'loading'
                        ? "Reading the PDF's text…"
                        : status === 'empty'
                          ? 'This PDF has no text to speed-read (it may be scanned images).'
                          : 'The text of this PDF could not be read.'}
                </p>
            </div>
        );
    }

    const c = book.chapters[chapter];
    const remaining = text.words.length - index;
    const percent = Math.round((index / Math.max(1, text.words.length - 1)) * 100);
    const [pre, orp, post] = word ? [word.text.slice(0, word.orpStart), word.text.slice(word.orpStart, word.orpEnd), word.text.slice(word.orpEnd)] : ['', '', ''];
    const bodyWords = book.chapters.filter((x) => x.kind === 'body').reduce((a, x) => a + x.wordCount, 0);

    return (
        <div class="screen reader">
            <TopBar title={title} onBack={s.back}>
                <button class={`text-btn ${sections ? 'on' : ''}`} onClick={() => setSections(!sections)} title="Sections (L)">
                    <Icon name="toc" /> Sections
                </button>
                <button
                    class={`text-btn ${textView ? 'on' : ''}`}
                    onClick={() => {
                        setPlaying(false);
                        setTextView(!textView);
                    }}
                    title="Show as text (T)">
                    <Icon name="text" /> {textView ? 'Back to speed reading' : 'Show as text'}
                </button>
            </TopBar>
            <div class="reader-body">
                {sections ? (
                    <aside class="sections" aria-label="Sections">
                        {book.chapters.map((ch, i) => (
                            <button
                                key={i}
                                class={`section-item ${i === chapter ? 'on' : ''} ${ch.kind !== 'body' ? 'skipped' : ''}`}
                                onClick={() => {
                                    seek(i, 0);
                                    setSections(false);
                                }}>
                                <span class="grow">{chapterLabel(ch)}</span>
                                <span class="dim small">
                                    p. {ch.firstPage + 1} · {plural(ch.wordCount, 'word', 'words')}
                                    {ch.kind !== 'body' ? ' · skipped when reading' : ''}
                                </span>
                            </button>
                        ))}
                    </aside>
                ) : null}
                <main class="reader-main">
                    <p class="section-name">
                        {chapterLabel(c)} <span class="dim">· Section {chapter + 1} of {book.chapters.length}</span>
                    </p>
                    {textView ? (
                        <TextView text={text} index={index} onPick={(i) => (seek(chapter, i), setTextView(false))} />
                    ) : finished ? (
                        <div class="finished">
                            <h2>End of the notes</h2>
                            <p class="dim">{bodyWords.toLocaleString()} words read. Read them again, or pick a section.</p>
                            <div class="row">
                                <button class="filled-btn" onClick={() => (seek(book.firstBody, 0), play(true))}>
                                    Read again
                                </button>
                                <button class="tonal-btn" onClick={() => setSections(true)}>
                                    Sections
                                </button>
                            </div>
                        </div>
                    ) : (
                        <div class="word-stage" onClick={() => play(!playing)} role="button" aria-label={playing ? 'Pause' : 'Play'}>
                            <div class="guide top" />
                            <div class="rsvp-word" aria-live="off">
                                <span class="pre">{pre}</span>
                                <span class="orp">{orp}</span>
                                <span class="post">{post}</span>
                            </div>
                            <div class="guide bottom" />
                            {!playing ? <p class="dim small hint">Space to play · ← → sentence · ↑ ↓ speed · [ ] section · T text</p> : null}
                        </div>
                    )}
                    <div class="reader-controls">
                        <input
                            class="position"
                            type="range"
                            min={0}
                            max={Math.max(0, text.words.length - 1)}
                            value={index}
                            aria-label="Position in section"
                            onInput={(e) => seek(chapter, Number((e.target as HTMLInputElement).value))}
                        />
                        <p class="dim small">
                            {percent}% · {minutes(estimateMs(remaining, wpm))} left · page {pageOfWord(c, index) + 1}
                        </p>
                        <div class="transport">
                            <button class="icon-btn" onClick={() => section(-1)} title="Previous section ([)" aria-label="Previous section">
                                <Icon name="prev" />
                            </button>
                            <button class="icon-btn" onClick={prevSentence} title="Previous sentence (←)" aria-label="Previous sentence">
                                <Icon name="rewind" />
                            </button>
                            <button class="play-btn" onClick={() => play(!playing)} title="Play or pause (Space)" aria-label={playing ? 'Pause' : 'Play'}>
                                <Icon name={playing ? 'pause' : 'play'} size={32} />
                            </button>
                            <button class="icon-btn" onClick={nextSentence} title="Next sentence (→)" aria-label="Next sentence">
                                <Icon name="forward" />
                            </button>
                            <button class="icon-btn" onClick={() => section(1)} title="Next section (])" aria-label="Next section">
                                <Icon name="next" />
                            </button>
                        </div>
                        <div class="wpm">
                            <button class="icon-btn" onClick={() => changeWpm(wpm - WPM.step)} aria-label="Slower" title="Slower (↓)">
                                <Icon name="minus" />
                            </button>
                            <input
                                type="range"
                                min={WPM.min}
                                max={WPM.max}
                                step={WPM.step}
                                value={wpm}
                                aria-label="Reading speed"
                                onInput={(e) => changeWpm(Number((e.target as HTMLInputElement).value), false)}
                                onChange={(e) => changeWpm(Number((e.target as HTMLInputElement).value))}
                            />
                            <button class="icon-btn" onClick={() => changeWpm(wpm + WPM.step)} aria-label="Faster" title="Faster (↑)">
                                <Icon name="plus" />
                            </button>
                            <span class="wpm-value">{wpm} wpm</span>
                        </div>
                    </div>
                </main>
            </div>
        </div>
    );
}

/** The section as ordinary text; click a word to carry on speed reading from it. */
function TextView({ text, index, onPick }: { text: TokenizedText; index: number; onPick: (i: number) => void }) {
    const ref = useRef<HTMLDivElement>(null);
    useEffect(() => {
        ref.current?.querySelector('.current')?.scrollIntoView({ block: 'center' });
    }, []);
    return (
        <div class="text-view" ref={ref}>
            {paragraphRanges(text).map(([from, to]) => (
                <p key={from}>
                    {text.words.slice(from, to).map((w, k) => {
                        const i = from + k;
                        return (
                            <span key={i} class={i === index ? 'word current' : 'word'} onClick={() => onPick(i)}>
                                {w.text}{' '}
                            </span>
                        );
                    })}
                </p>
            ))}
            <p class="dim small">Click a word to carry on speed reading from it.</p>
        </div>
    );
}
