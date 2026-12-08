import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import { openPdf, pdfLayout, type PdfDocument } from '../data/pdf.ts';
import { searchPages, type PdfLink, type PlacedItem, type SearchHit } from '../engine/notes.ts';
import { Icon, TopBar, useKeys, useServices } from './common.tsx';

/** Reads a note's PDF bytes (a copy, which pdf.js may take over). */
export async function noteBytes(db: import('../data/db.ts').Db, id: number): Promise<ArrayBuffer | null> {
    const stored = await db.noteFile(id);
    if (!stored) return null;
    return stored instanceof Blob ? await stored.arrayBuffer() : stored.slice(0);
}

/**
 * The notes viewer: every page in one scrolling column, drawn by pdf.js as it comes into view, at the window's width
 * times the zoom. The page you are on is remembered, and speed reading can start from it.
 */
export function NotesViewer({ noteId, page: startPage }: { noteId: number; page?: number }) {
    const s = useServices();
    const [doc, setDoc] = useState<PdfDocument | null>(null);
    const [title, setTitle] = useState('');
    const [error, setError] = useState<string | null>(null);
    const [sizes, setSizes] = useState<{ w: number; h: number }[]>([]);
    const [zoom, setZoom] = useState(1);
    const [current, setCurrent] = useState(0);
    const [jump, setJump] = useState(false);
    /** Contents entries and the PDF's own links, by page: click one to go to its section. */
    const [links, setLinks] = useState<Map<number, PdfLink[]>>(new Map());
    /** Every page's text with where it is (for search); null until read. */
    const [text, setText] = useState<PlacedItem[][] | null>(null);
    /** Search (Ctrl+F): the box is open while `query` is not null. */
    const [query, setQuery] = useState<string | null>(null);
    const [hitIndex, setHitIndex] = useState(0);
    const searchInput = useRef<HTMLInputElement>(null);
    const scroller = useRef<HTMLDivElement>(null);
    const [width, setWidth] = useState(800);

    useEffect(() => {
        let live = true;
        let opened: PdfDocument | null = null;
        (async () => {
            const note = await s.db.note(noteId);
            const bytes = await noteBytes(s.db, noteId);
            if (!note || !bytes) throw new Error('missing');
            setTitle(note.title);
            opened = await openPdf(bytes);
            const list = [];
            for (let i = 1; i <= opened.numPages; i++) {
                const v = (await opened.getPage(i)).getViewport({ scale: 1 });
                list.push({ w: v.width, h: v.height });
            }
            if (!live) return;
            setSizes(list);
            setDoc(opened);
            const first = Math.min(startPage ?? note.lastPage ?? 0, opened.numPages - 1);
            setCurrent(first);
            requestAnimationFrame(() => document.getElementById(`page-${first}`)?.scrollIntoView());
            // The pages show first; contents entries become clickable, and the text searchable, once read.
            const layout = await pdfLayout(opened).catch(() => ({ links: [] as PdfLink[], text: [] as PlacedItem[][] }));
            if (!live) return;
            const byPage = new Map<number, PdfLink[]>();
            for (const l of layout.links) byPage.set(l.page, [...(byPage.get(l.page) ?? []), l]);
            setLinks(byPage);
            setText(layout.text);
        })().catch(() => live && setError("This PDF can't be shown here."));
        return () => {
            live = false;
            void opened?.destroy();
        };
    }, [noteId]);

    useEffect(() => {
        const el = scroller.current;
        if (!el) return;
        const ro = new ResizeObserver(() => setWidth(Math.min(el.clientWidth - 32, 1100)));
        ro.observe(el);
        return () => ro.disconnect();
    }, [doc]);

    // The page at the top third of the view is the current one; remember it (debounced).
    useEffect(() => {
        const el = scroller.current;
        if (!el || !sizes.length) return;
        let timer = 0;
        const onScroll = () => {
            const mark = el.scrollTop + el.clientHeight / 3;
            let page = 0;
            for (let i = 0; i < sizes.length; i++) {
                const p = document.getElementById(`page-${i}`);
                if (p && p.offsetTop <= mark) page = i;
            }
            setCurrent(page);
            clearTimeout(timer);
            timer = window.setTimeout(() => void s.db.setReadingPosition(noteId, page), 400);
        };
        el.addEventListener('scroll', onScroll, { passive: true });
        return () => el.removeEventListener('scroll', onScroll);
    }, [sizes, noteId]);

    const hits = useMemo(() => (text && query ? searchPages(text, query) : []), [text, query]);
    const hit: SearchHit | undefined = hits[Math.min(hitIndex, hits.length - 1)];
    const hitsByPage = useMemo(() => {
        const m = new Map<number, { boxes: SearchHit['boxes']; active: boolean }[]>();
        hits.forEach((h) => m.set(h.page, [...(m.get(h.page) ?? []), { boxes: h.boxes, active: h === hit }]));
        return m;
    }, [hits, hit]);
    /** Brings the current match into view, a third of the way down. */
    useEffect(() => {
        const el = scroller.current;
        const page = hit && document.getElementById(`page-${hit.page}`);
        if (!el || !page || !hit) return;
        const top = page.offsetTop - el.offsetTop + Math.min(...hit.boxes.map((b) => b.top)) * page.offsetHeight;
        el.scrollTo({ top: Math.max(0, top - el.clientHeight / 3), behavior: 'smooth' });
    }, [hit]);
    const openSearch = () => {
        setQuery((q) => q ?? '');
        requestAnimationFrame(() => {
            searchInput.current?.focus();
            searchInput.current?.select();
        });
    };
    const step = (by: number) => hits.length && setHitIndex((i) => (Math.min(i, hits.length - 1) + by + hits.length) % hits.length);
    // Ctrl+F (⌘F on a Mac) searches the notes; the webview's own find can't see text drawn on a canvas.
    useEffect(() => {
        const onKey = (e: KeyboardEvent) => {
            if ((e.ctrlKey || e.metaKey) && !e.altKey && (e.key === 'f' || e.key === 'F')) {
                e.preventDefault();
                openSearch();
            } else if ((e.ctrlKey || e.metaKey) && (e.key === 'g' || e.key === 'G') && query !== null) {
                e.preventDefault();
                step(e.shiftKey ? -1 : 1);
            } else if (e.key === 'F3' && query !== null) {
                e.preventDefault();
                step(e.shiftKey ? -1 : 1);
            }
        };
        window.addEventListener('keydown', onKey, true);
        return () => window.removeEventListener('keydown', onKey, true);
    }, [query, hits]);

    const goTo = (p: number) => document.getElementById(`page-${Math.max(0, Math.min(sizes.length - 1, p))}`)?.scrollIntoView({ behavior: 'smooth' });
    /** To a link's section: its heading (a little above it) when known, else the top of its page. */
    const follow = (link: PdfLink) => {
        const el = scroller.current;
        const page = document.getElementById(`page-${link.targetPage}`);
        if (!el || !page) return;
        const top = page.offsetTop - el.offsetTop + (link.targetTop ?? 0) * page.offsetHeight - (link.targetTop === null ? 8 : 24);
        el.scrollTo({ top: Math.max(0, top), behavior: 'smooth' });
    };
    useKeys((e) => {
        if (e.key === 'Escape') {
            if (query !== null) setQuery(null);
            else s.back();
        } else if (e.key === 'ArrowRight' || e.key === 'PageDown' || e.key === 'j') goTo(current + 1);
        else if (e.key === 'ArrowLeft' || e.key === 'PageUp' || e.key === 'k') goTo(current - 1);
        else if (e.key === 'Home') goTo(0);
        else if (e.key === 'End') goTo(sizes.length - 1);
        else if (e.key === '+' || e.key === '=') setZoom((z) => Math.min(3, z + 0.25));
        else if (e.key === '-') setZoom((z) => Math.max(0.5, z - 0.25));
        else if (e.key === '0') setZoom(1);
        else if (e.key === 'g') setJump(true);
        else if (e.key === 's') s.go({ name: 'reader', noteId, page: current });
        else if (e.key === '/') openSearch();
        else return;
        e.preventDefault();
    }, [current, sizes, query, hits]);

    return (
        <div class="screen">
            <TopBar title={title} onBack={s.back}>
                {sizes.length ? (
                    <>
                        <button class="icon-btn" onClick={openSearch} aria-label="Search the notes" title="Search (Ctrl+F)">
                            <Icon name="search" />
                        </button>
                        <button class="text-btn" onClick={() => setJump(true)} title="Go to page (G)">
                            {current + 1} / {sizes.length}
                        </button>
                        <button class="icon-btn" onClick={() => setZoom((z) => Math.max(0.5, z - 0.25))} aria-label="Zoom out" title="Zoom out (−)">
                            <Icon name="minus" />
                        </button>
                        <button class="text-btn" onClick={() => setZoom(1)} title="Fit width (0)">
                            {Math.round(zoom * 100)}%
                        </button>
                        <button class="icon-btn" onClick={() => setZoom((z) => Math.min(3, z + 0.25))} aria-label="Zoom in" title="Zoom in (+)">
                            <Icon name="plus" />
                        </button>
                        <button class="filled-btn" onClick={() => s.go({ name: 'reader', noteId, page: current })} title="Speed read from this page (S)">
                            <Icon name="bolt" /> Speed read
                        </button>
                    </>
                ) : null}
            </TopBar>
            {query !== null ? (
                <div class="pdf-search" role="search">
                    <Icon name="search" size={18} />
                    <input
                        ref={searchInput}
                        type="search"
                        aria-label="Search the notes"
                        placeholder={text ? 'Search the notes' : 'Reading the text…'}
                        value={query}
                        spellcheck={false}
                        onInput={(e) => {
                            setQuery((e.target as HTMLInputElement).value);
                            setHitIndex(0);
                        }}
                        onKeyDown={(e) => {
                            if (e.key === 'Enter') {
                                e.preventDefault();
                                step(e.shiftKey ? -1 : 1);
                            } else if (e.key === 'Escape') {
                                e.preventDefault();
                                e.stopPropagation();
                                setQuery(null);
                            }
                        }}
                    />
                    <span class="dim small pdf-search-count" aria-live="polite">
                        {query.trim() && text ? (hits.length ? `${Math.min(hitIndex, hits.length - 1) + 1} of ${hits.length}` : 'No matches') : ''}
                    </span>
                    <button class="icon-btn" disabled={!hits.length} onClick={() => step(-1)} aria-label="Previous match" title="Previous (Shift+Enter)">
                        <Icon name="up" />
                    </button>
                    <button class="icon-btn" disabled={!hits.length} onClick={() => step(1)} aria-label="Next match" title="Next (Enter)">
                        <Icon name="down" />
                    </button>
                    <button class="icon-btn" onClick={() => setQuery(null)} aria-label="Close search" title="Close (Esc)">
                        <Icon name="close" />
                    </button>
                </div>
            ) : null}
            <div class="pdf-scroller" ref={scroller}>
                {error ? <p class="error center">{error}</p> : null}
                {doc
                    ? sizes.map((size, i) => {
                          const w = width * zoom;
                          return <PdfPage key={i} doc={doc} index={i} width={w} height={(w * size.h) / size.w} links={links.get(i)} onLink={follow} hits={hitsByPage.get(i)} />;
                      })
                    : !error
                      ? <p class="dim center">Opening…</p>
                      : null}
            </div>
            {jump ? (
                <JumpDialog
                    count={sizes.length}
                    onClose={() => setJump(false)}
                    onJump={(p) => {
                        setJump(false);
                        goTo(p);
                    }}
                />
            ) : null}
        </div>
    );
}

function PdfPage({
    doc,
    index,
    width,
    height,
    links,
    onLink,
    hits,
}: {
    doc: PdfDocument;
    index: number;
    width: number;
    height: number;
    links?: PdfLink[];
    onLink: (link: PdfLink) => void;
    hits?: { boxes: SearchHit['boxes']; active: boolean }[];
}) {
    const box = useRef<HTMLDivElement>(null);
    const canvas = useRef<HTMLCanvasElement>(null);
    const [visible, setVisible] = useState(false);
    useEffect(() => {
        const io = new IntersectionObserver(([e]) => setVisible(e.isIntersecting), { rootMargin: '600px 0px' });
        io.observe(box.current!);
        return () => io.disconnect();
    }, []);
    useEffect(() => {
        if (!visible) return;
        let task: { cancel(): void; promise: Promise<void> } | null = null;
        let live = true;
        (async () => {
            const page = await doc.getPage(index + 1);
            if (!live) return;
            const scale = (width / page.getViewport({ scale: 1 }).width) * (window.devicePixelRatio || 1);
            const viewport = page.getViewport({ scale });
            const c = canvas.current!;
            c.width = Math.floor(viewport.width);
            c.height = Math.floor(viewport.height);
            task = page.render({ canvasContext: c.getContext('2d')!, viewport });
            await task.promise.catch(() => {});
        })();
        return () => {
            live = false;
            task?.cancel();
        };
    }, [visible, width, doc, index]);
    return (
        <div class="pdf-page" id={`page-${index}`} ref={box} style={{ width: `${width}px`, height: `${height}px` }} aria-label={`Page ${index + 1}`}>
            <canvas ref={canvas} style={{ width: '100%', height: '100%' }} />
            {hits?.flatMap((h, k) =>
                h.boxes.map((b, j) => (
                    <span
                        key={`h${k}-${j}`}
                        class={`pdf-hit ${h.active ? 'active' : ''}`}
                        style={{ left: `${b.left * 100}%`, top: `${b.top * 100}%`, width: `${(b.right - b.left) * 100}%`, height: `${(b.bottom - b.top) * 100}%` }}
                    />
                )),
            )}
            {links?.map((l, k) => (
                <button
                    key={k}
                    class="pdf-link"
                    style={{ left: `${l.left * 100}%`, top: `${l.top * 100}%`, width: `${(l.right - l.left) * 100}%`, height: `${(l.bottom - l.top) * 100}%` }}
                    aria-label={`Go to page ${l.targetPage + 1}`}
                    title={`Go to page ${l.targetPage + 1}`}
                    onClick={() => onLink(l)}
                />
            ))}
        </div>
    );
}

export function JumpDialog({ count, onJump, onClose }: { count: number; onJump: (page: number) => void; onClose: () => void }) {
    const [value, setValue] = useState('');
    const n = Number(value);
    const ok = Number.isInteger(n) && n >= 1 && n <= count;
    const ref = useRef<HTMLDialogElement>(null);
    useEffect(() => {
        ref.current?.showModal();
    }, []);
    return (
        <dialog ref={ref} onCancel={(e) => (e.preventDefault(), onClose())}>
            <form
                method="dialog"
                onSubmit={(e) => {
                    e.preventDefault();
                    if (ok) onJump(n - 1);
                }}>
                <h2>Go to page</h2>
                <div class="dialog-body">
                    <label class="field">
                        <span>Page (1 to {count})</span>
                        <input type="number" min={1} max={count} value={value} onInput={(e) => setValue((e.target as HTMLInputElement).value)} autoFocus />
                    </label>
                </div>
                <div class="dialog-actions">
                    <button type="button" class="text-btn" onClick={onClose}>
                        Cancel
                    </button>
                    <button type="submit" class="filled-btn" disabled={!ok}>
                        Go
                    </button>
                </div>
            </form>
        </dialog>
    );
}
