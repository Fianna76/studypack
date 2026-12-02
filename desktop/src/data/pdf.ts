/**
 * PDFs with pdf.js, loaded on first use so the app starts without it: page count and title on import, the text of every
 * page (as lines and paragraphs) and the bookmarks for speed reading, and page rendering for the notes viewer. The legacy
 * build runs in every webview StudyPack targets (WebView2, WebKit) and in node for the tests.
 */
import { pageFromItems, type ExtractedPdf, type OutlineMark, type TextItem } from '../engine/notes.ts';

type PdfJs = typeof import('pdfjs-dist/legacy/build/pdf.mjs');
export type PdfDocument = Awaited<ReturnType<PdfJs['getDocument']>['promise']>;

let pdfjs: Promise<PdfJs> | null = null;

/** Where the worker script is served from; the build copies it next to the app. Unset in node (it runs in-process). */
export let workerSrc: string | null = null;
export function setWorkerSrc(src: string) {
    workerSrc = src;
}

function lib(): Promise<PdfJs> {
    pdfjs ??= import('pdfjs-dist/legacy/build/pdf.mjs').then((m) => {
        if (workerSrc) m.GlobalWorkerOptions.workerSrc = workerSrc;
        return m;
    });
    return pdfjs;
}

/** Opens a PDF. pdf.js takes over the bytes it is given, so callers pass a copy they no longer need. */
export async function openPdf(bytes: ArrayBuffer): Promise<PdfDocument> {
    const m = await lib();
    return m.getDocument({ data: new Uint8Array(bytes), isEvalSupported: false, useSystemFonts: true }).promise;
}

export async function inspectPdf(bytes: ArrayBuffer): Promise<{ pageCount: number; title: string | null }> {
    const doc = await openPdf(bytes);
    try {
        const meta = await doc.getMetadata().catch(() => null);
        const title = (meta?.info as { Title?: unknown } | undefined)?.Title;
        return { pageCount: doc.numPages, title: typeof title === 'string' && title.trim() ? title.trim() : null };
    } finally {
        void doc.destroy();
    }
}

/** The text of every page and the top-level bookmarks. */
export async function extractPdf(bytes: ArrayBuffer): Promise<ExtractedPdf> {
    const doc = await openPdf(bytes);
    try {
        const pages = [];
        for (let i = 1; i <= doc.numPages; i++) {
            const page = await doc.getPage(i);
            const content = await page.getTextContent();
            const items: TextItem[] = [];
            for (const it of content.items) {
                if (!('str' in it)) continue;
                const t = it.transform as number[];
                items.push({ str: it.str, x: t[4], y: t[5], height: it.height || Math.abs(t[3]) || 10, hasEOL: !!it.hasEOL });
            }
            pages.push(pageFromItems(items));
            page.cleanup();
        }
        return { pages, outline: await outline(doc) };
    } finally {
        void doc.destroy();
    }
}

async function outline(doc: PdfDocument): Promise<OutlineMark[]> {
    try {
        const items = (await doc.getOutline()) ?? [];
        const marks: OutlineMark[] = [];
        for (const item of items) {
            const title = item.title?.trim();
            if (!title) continue;
            let dest = item.dest as unknown;
            if (typeof dest === 'string') dest = await doc.getDestination(dest);
            if (!Array.isArray(dest) || !dest[0]) continue;
            const ref = dest[0];
            const page = typeof ref === 'number' ? ref : await doc.getPageIndex(ref);
            marks.push({ page, title });
        }
        return marks.sort((a, b) => a.page - b.page);
    } catch {
        return [];
    }
}
