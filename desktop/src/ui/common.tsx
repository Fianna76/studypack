import katex from 'katex';
import type { ComponentChildren } from 'preact';
import { createContext } from 'preact';
import { useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'preact/hooks';
import type { Db } from '../data/db.ts';
import type { Importer } from '../data/importer.ts';
import type { SyncEngine } from '../data/sync.ts';
import { hasMath, latexToPlain, parseMath } from '../engine/study.ts';

// ---------------------------------------------------------------------------------------------
// Services and navigation

export type Route =
    | { name: 'library' }
    | { name: 'module'; code: string }
    | { name: 'setup'; code: string; packId?: string }
    | { name: 'memorise'; code: string; packId?: string }
    | { name: 'quiz'; session: QuizSession }
    | { name: 'notes'; noteId: number; page?: number }
    | { name: 'reader'; noteId: number; page?: number }
    | { name: 'sync' }
    | { name: 'game'; setup: import('./game.tsx').GameSetup }
    | { name: 'player'; url: string }
    | { name: 'progress'; code: string }
    | { name: 'focus' }
    | { name: 'focusDashboard' };

export type QuizSession = {
    moduleCode: string;
    title: string;
    packIds: string[];
    asked: import('../engine/study.ts').AskedQuestion[];
    examMode: boolean;
    mode: string;
    seed: number;
    topicNames: Record<string, string>;
    /** How questions are asked (missing: the defaults). */
    options?: QuizOptions;
};

/** How questions are asked; kept in settings under "quizOptions". */
export type QuizOptions = {
    /** Options hidden until "Show the options": recall the answer first. */
    recallFirst: boolean;
    /** Tutor mode: "How sure are you?" before the answer shows. */
    askConfidence: boolean;
    /** Tutor mode: a missed or skipped question comes back later in the same quiz. */
    relearn: boolean;
    /** Topics take turns. */
    mixTopics: boolean;
};
export const DEFAULT_QUIZ_OPTIONS: QuizOptions = { recallFirst: false, askConfidence: true, relearn: true, mixTopics: true };
export const QUIZ_OPTIONS_KEY = 'quizOptions';

export type Services = {
    db: Db;
    importer: Importer;
    sync: SyncEngine;
    /** Opens the file picker and imports what is chosen (a PDF that matches no module goes to `defaultModule`). */
    pickFiles(defaultModule?: string): void;
    importSample(): void;
    /** Syncs now if sync is on (after a quiz, on "Sync now"). */
    requestSync(): void;
    go(route: Route): void;
    replace(route: Route): void;
    back(): void;
    appVersion: string;
};

export const ServicesContext = createContext<Services>(null as unknown as Services);
export const useServices = () => useContext(ServicesContext);

/** Runs `read` and re-runs it whenever the database changes (or `deps` change). Undefined until the first result. */
export function useDbQuery<T>(read: (db: Db) => Promise<T>, deps: unknown[] = []): T | undefined {
    const { db } = useServices();
    const [value, setValue] = useState<T | undefined>(undefined);
    const [version, setVersion] = useState(0);
    useEffect(() => db.subscribe(() => setVersion((v) => v + 1)), [db]);
    useEffect(() => {
        let live = true;
        read(db).then((v) => live && setValue(v));
        return () => {
            live = false;
        };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [db, version, ...deps]);
    return value;
}

/** Calls `handler` for keydown events while mounted, unless focus is in a text field. */
export function useKeys(handler: (e: KeyboardEvent) => void, deps: unknown[]) {
    const ref = useRef(handler);
    ref.current = handler;
    // Attached as the screen mounts, so a key pressed as soon as it appears is not lost.
    useLayoutEffect(() => {
        const listener = (e: KeyboardEvent) => {
            const t = e.target as HTMLElement | null;
            if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable)) return;
            if (e.ctrlKey || e.metaKey || e.altKey) return;
            if (document.querySelector('dialog[open]')) return;
            ref.current(e);
        };
        window.addEventListener('keydown', listener);
        return () => window.removeEventListener('keydown', listener);
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, deps);
}

// ---------------------------------------------------------------------------------------------
// Text with LaTeX

/**
 * Text that may hold LaTeX ($…$ inline, $$…$$ display), drawn with KaTeX as MathML, which the webview lays out
 * natively (no fonts or stylesheet). A formula KaTeX cannot read shows as plain text. Screen readers get each formula
 * as plain text.
 */
export function MathText({ text, class: cls, block }: { text: string; class?: string; block?: boolean }) {
    const parts = useMemo(() => (hasMath(text) ? parseMath(text) : null), [text]);
    const Tag = block ? 'div' : 'span';
    if (!parts) return <Tag class={cls}>{text}</Tag>;
    return (
        <Tag class={cls}>
            {parts.map((p, i) => {
                if (p.kind === 'text') return p.text;
                let html: string | null = null;
                try {
                    html = katex.renderToString(p.latex, { output: 'mathml', throwOnError: true, displayMode: p.display });
                } catch {
                    html = null;
                }
                if (!html) return <span key={i}>{latexToPlain(p.latex)}</span>;
                return <span key={i} class={p.display ? 'math-display' : 'math'} aria-label={latexToPlain(p.latex)} dangerouslySetInnerHTML={{ __html: html }} />;
            })}
        </Tag>
    );
}

// ---------------------------------------------------------------------------------------------
// Icons (Material Symbols paths, 24×24)

const PATHS = {
    hourglass: 'M6 2v6h.01L6 8.01 10 12l-4 4 .01.01H6V22h12v-5.99h-.01L18 16l-4-4 4-3.99-.01-.01H18V2H6zm10 14.5V20H8v-3.5l4-4 4 4zm-4-5l-4-4V4h8v3.5l-4 4z',
    chart: 'M5 9.2h3V19H5zM10.6 5h2.8v14h-2.8zm5.6 8H19v6h-2.8z',
    back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z',
    upload: 'M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm4 18H6V4h7v5h5v11zM8 15.01l1.41 1.41L11 14.84V19h2v-4.16l1.59 1.59L16 15.01 12.01 11 8 15.01z',
    sync: 'M12 4V1L8 5l4 4V6c3.31 0 6 2.69 6 6 0 1.01-.25 1.97-.7 2.8l1.46 1.46C19.54 15.03 20 13.57 20 12c0-4.42-3.58-8-8-8zm0 14c-3.31 0-6-2.69-6-6 0-1.01.25-1.97.7-2.8L5.24 7.74C4.46 8.97 4 10.43 4 12c0 4.42 3.58 8 8 8v3l4-4-4-4v3z',
    delete: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM8 9h8v10H8V9zm7.5-5l-1-1h-5l-1 1H5v2h14V4z',
    quiz: 'M4 6H2v14c0 1.1.9 2 2 2h14v-2H4V6zm16-4H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-5.99 13c-.59 0-1.05-.47-1.05-1.05 0-.59.47-1.04 1.05-1.04.59 0 1.04.45 1.04 1.04-.01.58-.45 1.05-1.04 1.05zm2.5-6.17c-.63.93-1.23 1.21-1.56 1.81-.13.24-.18.4-.18 1.18h-1.52c0-.41-.06-1.08.26-1.65.41-.73 1.18-1.16 1.63-1.8.48-.68.21-1.94-1.14-1.94-.88 0-1.32.67-1.5 1.23l-1.37-.57C11.51 5.96 12.52 5 13.99 5c1.23 0 2.08.56 2.51 1.26.37.61.59 1.73.01 2.57z',
    book: 'M21 5c-1.11-.35-2.33-.5-3.5-.5-1.95 0-4.05.4-5.5 1.5-1.45-1.1-3.55-1.5-5.5-1.5S2.45 4.9 1 6v14.65c0 .25.25.5.5.5.1 0 .15-.05.25-.05C3.1 20.45 5.05 20 6.5 20c1.95 0 4.05.4 5.5 1.5 1.35-.85 3.8-1.5 5.5-1.5 1.65 0 3.35.3 4.75 1.05.1.05.15.05.25.05.25 0 .5-.25.5-.5V6c-.6-.45-1.25-.75-2-1zm0 13.5c-1.1-.35-2.3-.5-3.5-.5-1.7 0-4.15.65-5.5 1.5V8c1.35-.85 3.8-1.5 5.5-1.5 1.2 0 2.4.15 3.5.5v11.5z',
    bolt: 'M11 21h-1l1-7H7.5c-.58 0-.57-.32-.38-.66.19-.34.05-.08.07-.12C8.48 10.94 10.42 7.54 13 3h1l-1 7h3.5c.49 0 .56.33.47.51l-.07.15C12.96 17.55 11 21 11 21z',
    play: 'M8 5v14l11-7z',
    pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
    prev: 'M6 6h2v12H6zm3.5 6l8.5 6V6z',
    shuffle: 'M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z',
    next: 'M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z',
    tune: 'M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z',
    rewind: 'M11 18V6l-8.5 6 8.5 6zm.5-6l8.5 6V6l-8.5 6z',
    forward: 'M4 18l8.5-6L4 6v12zm9-12v12l8.5-6L13 6z',
    toc: 'M3 9h14V7H3v2zm0 4h14v-2H3v2zm0 4h14v-2H3v2zm16 0h2v-2h-2v2zm0-10v2h2V7h-2zm0 6h2v-2h-2v2z',
    text: 'M14 17H4v2h10v-2zm6-8H4v2h16V9zM4 15h16v-2H4v2zM4 5v2h16V5H4z',
    check: 'M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
    close: 'M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
    help: 'M11 18h2v-2h-2v2zm1-16C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8zm0-14c-2.21 0-4 1.79-4 4h2c0-1.1.9-2 2-2s2 .9 2 2c0 2-3 1.75-3 5h2c0-2.25 3-2.5 3-5 0-2.21-1.79-4-4-4z',
    plus: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
    minus: 'M19 13H5v-2h14v2z',
    search: 'M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
    up: 'M7.41 15.41L12 10.83l4.59 4.58L18 14l-6-6-6 6z',
    down: 'M7.41 8.59L12 13.17l4.59-4.58L18 10l-6 6-6-6z',
    flag: 'M14.4 6L14 4H5v17h2v-7h5.6l.4 2h7V6z',
    group: 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z',
    enlarge: 'M21 11V3h-8l3.29 3.29-10 10L3 13v8h8l-3.29-3.29 10-10z',
    more: 'M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z',
};
export type IconName = keyof typeof PATHS;

export function Icon({ name, size = 20 }: { name: IconName; size?: number }) {
    return (
        <svg class="icon" width={size} height={size} viewBox="0 0 24 24" aria-hidden="true">
            <path d={PATHS[name]} fill="currentColor" />
        </svg>
    );
}

// ---------------------------------------------------------------------------------------------
// Layout and dialogs

export function TopBar({ title, onBack, children }: { title: ComponentChildren; onBack?: () => void; children?: ComponentChildren }) {
    return (
        <header class="topbar">
            {onBack ? (
                <button class="icon-btn" onClick={onBack} aria-label="Back" title="Back (Esc)">
                    <Icon name="back" />
                </button>
            ) : null}
            <h1>{title}</h1>
            <div class="topbar-actions">{children}</div>
        </header>
    );
}

/** A modal dialog (the native <dialog>, so Esc and focus work). `onClose` runs on Esc or a backdrop click. */
export function Dialog({ title, children, actions, onClose, wide }: { title: ComponentChildren; children?: ComponentChildren; actions: ComponentChildren; onClose: () => void; wide?: boolean }) {
    const ref = useRef<HTMLDialogElement>(null);
    useEffect(() => {
        const d = ref.current!;
        if (!d.open) d.showModal();
        const cancel = (e: Event) => {
            e.preventDefault();
            onClose();
        };
        d.addEventListener('cancel', cancel);
        return () => d.removeEventListener('cancel', cancel);
    }, [onClose]);
    return (
        <dialog ref={ref} class={wide ? 'wide' : ''} onClick={(e) => e.target === ref.current && onClose()}>
            <h2>{title}</h2>
            <div class="dialog-body">{children}</div>
            <div class="dialog-actions">{actions}</div>
        </dialog>
    );
}

export function Confirm({ title, body, confirm, onConfirm, onCancel, danger }: { title: string; body: ComponentChildren; confirm: string; onConfirm: () => void; onCancel: () => void; danger?: boolean }) {
    return (
        <Dialog
            title={title}
            onClose={onCancel}
            actions={
                <>
                    <button class="text-btn" onClick={onCancel}>
                        Cancel
                    </button>
                    <button class={danger ? 'filled-btn danger' : 'filled-btn'} onClick={onConfirm} autoFocus>
                        {confirm}
                    </button>
                </>
            }>
            {body}
        </Dialog>
    );
}

export function plural(n: number, one: string, many: string) {
    return `${n.toLocaleString()} ${n === 1 ? one : many}`;
}

export function EmptyState({ title, body, children }: { title: string; body: string; children?: ComponentChildren }) {
    return (
        <div class="empty">
            <Icon name="quiz" size={56} />
            <h2>{title}</h2>
            <p>{body}</p>
            {children}
        </div>
    );
}
