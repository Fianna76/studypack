/**
 * PDFs with pdf.js, loaded on first use so the app starts without it: page count and title on import, the text of every
 * page (as lines and paragraphs) and the bookmarks for speed reading, and page rendering for the notes viewer. The legacy
 * build runs in every webview StudyPack targets (WebView2, WebKit) and in node for the tests.
 */
import {
    contentsLinks,
    pageFromItems,
    placeContentsLinks,
    placedLines,
    type ExtractedPdf,
    type OutlineMark,
    type PageText,
    type PdfLink,
    type PlacedItem,
    type PlacedLine,
    type TextItem,
} from '../engine/notes.ts';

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

type Viewport = { width: number; height: number; convertToViewportPoint(x: number, y: number): number[]; convertToViewportRectangle(r: number[]): number[] };

/**
 * What the notes viewer needs beyond the pictures of the pages:
 * - `links`: the places to click: the PDF's own internal links on every page, and, on a contents page with none of
 *   those, its entries leading to their sections (see contentsLinks);
 * - `text`: every page's text with where it is, for searching (Ctrl+F).
 */
export async function pdfLayout(doc: PdfDocument): Promise<{ links: PdfLink[]; text: PlacedItem[][] }> {
    const text: PlacedItem[][] = [];
    const links: PdfLink[] = [];
    const pages: PageText[] = [];
    const placed = new Map<number, PlacedLine[]>();
    const viewports: Viewport[] = [];
    for (let i = 1; i <= doc.numPages; i++) {
        const page = await doc.getPage(i);
        const viewport = page.getViewport({ scale: 1 }) as unknown as Viewport;
        viewports.push(viewport);
        const content = await page.getTextContent();
        const items: TextItem[] = [];
        const placedItems: PlacedItem[] = [];
        for (const it of content.items) {
            if (!('str' in it)) continue;
            const t = it.transform as number[];
            const height = it.height || Math.abs(t[3]) || 10;
            items.push({ str: it.str, x: t[4], y: t[5], height, hasEOL: !!it.hasEOL });
            const [x0, y0] = viewport.convertToViewportPoint(t[4], t[5]);
            const [x1] = viewport.convertToViewportPoint(t[4] + (it.width || 0), t[5]);
            placedItems.push({ str: it.str, left: Math.min(x0, x1) / viewport.width, right: Math.max(x0, x1) / viewport.width, baseline: y0 / viewport.height, height: height / viewport.height });
        }
        pages.push(pageFromItems(items));
        text.push(placedItems);
        placed.set(i - 1, placedLines(placedItems));
        for (const a of (await page.getAnnotations().catch(() => [])) as { subtype?: string; dest?: unknown; rect?: number[] }[]) {
            if (a.subtype !== 'Link' || !a.dest || !a.rect) continue;
            const target = await destination(doc, a.dest);
            if (!target) continue;
            const [x1, y1, x2, y2] = viewport.convertToViewportRectangle(a.rect);
            links.push({
                page: i - 1,
                left: Math.min(x1, x2) / viewport.width,
                right: Math.max(x1, x2) / viewport.width,
                top: Math.min(y1, y2) / viewport.height,
                bottom: Math.max(y1, y2) / viewport.height,
                targetPage: target.page,
                targetTop: target.top,
            });
        }
        page.cleanup();
    }
    for (const link of links) {
        // The PDF's own link names a point in PDF space: where it is on the target page.
        const v = viewports[link.targetPage];
        if (link.targetTop !== null && v) link.targetTop = Math.max(0, Math.min(1, v.convertToViewportPoint(0, link.targetTop)[1] / v.height));
    }
    const withLinks = new Set(links.map((l) => l.page));
    const entries = contentsLinks(pages).filter((e) => !withLinks.has(e.contentsPage));
    return {
        links: [...links, ...placeContentsLinks(entries, placed)].filter((l) => l.right > l.left && l.bottom > l.top && l.targetPage < doc.numPages),
        text,
    };
}

/** The page (and the y in PDF space, if any) an internal link's destination points to. */
async function destination(doc: PdfDocument, dest: unknown): Promise<{ page: number; top: number | null } | null> {
    try {
        if (typeof dest === 'string') dest = await doc.getDestination(dest);
        if (!Array.isArray(dest) || dest[0] === undefined || dest[0] === null) return null;
        const ref = dest[0];
        const page = typeof ref === 'number' ? ref : await doc.getPageIndex(ref);
        const kind = (dest[1] as { name?: string } | undefined)?.name;
        const top = kind === 'XYZ' ? dest[3] : kind === 'FitH' || kind === 'FitBH' ? dest[2] : kind === 'FitR' ? dest[5] : null;
        return { page, top: typeof top === 'number' ? top : null };
    } catch {
        return null;
    }
}
