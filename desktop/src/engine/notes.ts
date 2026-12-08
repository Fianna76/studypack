/**
 * Notes PDFs: their text as lines and paragraphs, their sections (to read them chapter by chapter and skip the title
 * page, contents and sources), display titles, and which module a PDF belongs to. A port of the Android app's
 * PdfTextCleaner, NotesStructure, NotesBook, NoteTitles and NoteLinking. Pure functions, no imports of code, no
 * TypeScript-only syntax.
 */

export type PageText = { lines: string[]; paragraphs: string[] };
export type OutlineMark = { page: number; title: string };
export type ExtractedPdf = { pages: PageText[]; outline: OutlineMark[] };

export type SectionKind = 'front' | 'body' | 'back';
export type NotesSection = { title: string | null; kind: SectionKind; startPage: number; startParagraph: number };

// ---------------------------------------------------------------------------------------------
// Text extraction (from pdf.js text items) and cleaning

export const PARAGRAPH_MARK = '\u2029';
const PAGE_NUMBER = /^(page\s*)?\d{1,4}(\s*(of|\/)\s*\d{1,4})?$/i;
const WS_RUN = /[\s​]+/gu;

/** A pdf.js text item, reduced to what is needed. */
export type TextItem = { str: string; x: number; y: number; height: number; hasEOL: boolean };

/**
 * Rebuilds a page's text from positioned items: lines end at `hasEOL` or a change of baseline, and a paragraph break is
 * a vertical gap clearly larger than the page's usual line spacing, or a change of font size (a heading).
 */
export function pageFromItems(items: TextItem[]): PageText {
    type Line = { text: string; y: number; height: number };
    const lines: Line[] = [];
    let cur: Line | null = null;
    for (const it of items) {
        if (cur && Math.abs(it.y - cur.y) > Math.max(2, cur.height * 0.5) && it.str.trim()) {
            lines.push(cur);
            cur = null;
        }
        if (!cur) cur = { text: '', y: it.y, height: it.height || 10 };
        cur.text += it.str;
        cur.height = Math.max(cur.height, it.height || 0);
        if (it.hasEOL) {
            lines.push(cur);
            cur = null;
        }
    }
    if (cur) lines.push(cur);
    const kept = lines.filter((l) => l.text.trim());
    const gaps = kept.slice(1).map((l, i) => kept[i].y - l.y).filter((g) => g > 0).sort((a, b) => a - b);
    // The usual line spacing: the median gap, but never more than 1.5 × the text height (a page of few lines can have
    // as many paragraph gaps as line gaps).
    const heights = kept.map((l) => l.height).sort((a, b) => a - b);
    const textHeight = heights.length ? heights[Math.floor(heights.length / 2)] : 10;
    const usual = Math.min(gaps.length ? gaps[Math.floor(gaps.length / 2)] : textHeight * 1.2, textHeight * 1.5);
    let raw = '';
    kept.forEach((l, i) => {
        if (i > 0) {
            const prev = kept[i - 1];
            const gap = prev.y - l.y;
            const sizeChange = Math.abs(l.height - prev.height) > 0.15 * Math.max(l.height, prev.height);
            raw += gap > usual * 1.35 || gap < 0 || sizeChange ? PARAGRAPH_MARK : '\n';
        }
        raw += l.text;
    });
    return pageFromRaw(raw);
}

/** Lines and cleaned paragraphs from raw text with "\n" between lines and PARAGRAPH_MARK between paragraphs. */
export function pageFromRaw(raw: string): PageText {
    const lines = raw
        .split(/[\n\u2029]/)
        .map((l) => l.replace(/­/g, '').replace(WS_RUN, ' ').trim())
        .filter(Boolean);
    return { lines, paragraphs: cleanParagraphs(raw) };
}

/** Joins wrapped lines into paragraphs, undoing end-of-line hyphenation, and drops bare page numbers. */
export function cleanParagraphs(raw: string): string[] {
    const out: string[] = [];
    for (const part of raw.split(PARAGRAPH_MARK)) {
        for (const block of part.split(/\n\s*\n/)) {
            const lines = block
                .split('\n')
                .map((l) => l.replace(/­/g, '').trim())
                .filter((l) => l && !PAGE_NUMBER.test(l));
            if (!lines.length) continue;
            let text = lines[0];
            for (const line of lines.slice(1)) {
                const hyphenated = text.length >= 2 && text.endsWith('-') && /\p{L}/u.test(text[text.length - 2]);
                if (hyphenated && /^\p{Ll}/u.test(line)) text = text.slice(0, -1) + line;
                else text += ' ' + line;
            }
            const clean = text.replace(WS_RUN, ' ').trim();
            if (clean) out.push(clean);
        }
    }
    return out;
}

// ---------------------------------------------------------------------------------------------
// Sections

export const PAGES_PER_BLOCK = 5;
const CONTENTS_SEARCH_PAGES = 5;
const TITLE_PAGE_MAX_WORDS = 80;
const MAX_HEADING_WORDS = 12;
const CONTENTS_HEADING = /^(table of\s+)?contents$/i;
const ENTRY_WITH_PAGE = /^(?:(\d{1,2}(?:\.\d{1,2})*)\.?\s+)?(\p{L}.*?)[\s.·…_]*\s(\d{1,3})$/u;
const ENTRY_NUMBERED = /^(\d{1,2}(?:\.\d{1,2})*)\.?\s+(\p{L}.*)$/u;
const NUMBERED_HEADING = /^(\d{1,2})\.?\s+(\p{Lu}.*)$/u;
const BACK_TITLES = /^(sources|references|bibliography|further reading|works cited|acknowledg(e)?ments?|credits)\b/i;

type Entry = { number: string | null; title: string; printedPage?: number };
type Heading = { title: string; page: number; paragraph: number };
type Cursor = { page: number; paragraph: number };

/** Lower-case letters and digits, single spaces: "4. Corners, phase & poles" → "4 corners phase poles". */
export function normalize(text: string): string {
    return text.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
}

function stripNumber(text: string): string {
    return text.trim().replace(/^\d{1,2}(\.\d{1,2})*\.?\s+/, '');
}

function withoutRunningLines(pages: PageText[]): PageText[] {
    const running = new Set<string>();
    if (pages.length >= 3) {
        const counts = new Map<string, number>();
        for (const page of pages) for (const line of new Set(page.lines.map(normalize))) counts.set(line, (counts.get(line) ?? 0) + 1);
        for (const [line, n] of counts) if (line && n * 2 >= pages.length) running.add(line);
    }
    return pages.map((p) => ({ ...p, lines: p.lines.filter((l) => !PAGE_NUMBER.test(l.trim()) && !running.has(normalize(l))) }));
}

function findContents(pages: PageText[]): [number, number] | null {
    let start = -1;
    for (let i = 0; i < Math.min(CONTENTS_SEARCH_PAGES, pages.length); i++) {
        if (pages[i].lines.some((l) => CONTENTS_HEADING.test(l.trim()))) {
            start = i;
            break;
        }
    }
    if (start < 0) return null;
    let end = start;
    while (end + 1 < pages.length) {
        const lines = pages[end + 1].lines;
        const entries = lines.filter((l) => ENTRY_WITH_PAGE.test(l)).length;
        if (entries >= 3 && entries * 10 >= lines.length * 6) end++;
        else break;
    }
    return [start, end];
}

/** A contents entry with where it is: page `page` of the contents, its line as extracted. */
type ContentsLine = { page: number; line: string; entry: Entry };

/** Every entry of the contents list, nested ones ("2.1 …") included, in order. */
function contentsLines(pages: PageText[], [first, last]: [number, number]): ContentsLine[] {
    const entries: ContentsLine[] = [];
    for (let page = first; page <= last; page++) {
        const lines = pages[page].lines;
        const from = page === first ? lines.findIndex((l) => CONTENTS_HEADING.test(l.trim())) + 1 : 0;
        for (const line of lines.slice(from)) {
            const text = line.trim();
            if (/^[\d\s]*$/.test(text)) continue;
            let entry: Entry | null = null;
            let m = ENTRY_WITH_PAGE.exec(text);
            if (m) entry = { number: m[1] || null, title: m[2].trim(), printedPage: Number(m[3]) };
            else if ((m = ENTRY_NUMBERED.exec(text))) entry = { number: m[1], title: m[2].trim() };
            else if (text.split(' ').length <= 6 && /^\p{L}/u.test(text)) entry = { number: null, title: text };
            if (entry) entries.push({ page, line, entry });
        }
    }
    return entries;
}

function contentsEntries(pages: PageText[], range: [number, number]): Entry[] {
    return contentsLines(pages, range)
        .map((c) => c.entry)
        .filter((e) => e.number === null || !e.number.includes('.'));
}

/**
 * An entry of a notes PDF's contents page: `line` (as extracted) on page `contentsPage` leads to `targetPage`, where its
 * section starts with the line `heading` (null when only the printed page number placed it).
 */
export type ContentsLink = { contentsPage: number; line: string; targetPage: number; heading: string | null };

/**
 * The entries of the contents page(s), each with the page its section starts on, so tapping an entry in the notes viewer
 * can go there. The section is found as speed reading finds it (its heading line in the body, in order); an entry whose
 * heading isn't found goes by its printed page number, corrected by how far printed numbers are from PDF pages for the
 * entries that were found. Empty when the PDF has no contents page. (The Android app's NotesStructure.contentsLinks.)
 */
export function contentsLinks(rawPages: PageText[]): ContentsLink[] {
    if (!rawPages.length) return [];
    const pages = withoutRunningLines(rawPages);
    const contents = findContents(pages);
    if (!contents) return [];
    const bodyStart = contents[1] + 1;
    if (bodyStart >= pages.length) return [];
    let cursor: Cursor = { page: bodyStart, paragraph: 0 };
    const found = contentsLines(pages, contents).map((line) => {
        const hit = normalize(line.entry.title) ? findHeadingLine(pages, cursor, headingMatcher(line.entry)) : null;
        if (hit) cursor = { page: hit.page, paragraph: hit.paragraph + 1 };
        return { line, hit };
    });
    // How far the printed page numbers are from the PDF's pages (a title page often goes unnumbered).
    const counts = new Map<number, number>();
    for (const { line, hit } of found) {
        if (!hit || line.entry.printedPage === undefined) continue;
        const d = hit.page - (line.entry.printedPage - 1);
        counts.set(d, (counts.get(d) ?? 0) + 1);
    }
    let offset = 0;
    let best = 0;
    for (const [d, n] of counts) if (n > best) [offset, best] = [d, n];
    const links: ContentsLink[] = [];
    for (const { line, hit } of found) {
        if (hit) links.push({ contentsPage: line.page, line: line.line, targetPage: hit.page, heading: hit.line });
        else if (line.entry.printedPage !== undefined) {
            const page = line.entry.printedPage - 1 + offset;
            if (page >= bodyStart && page < pages.length) links.push({ contentsPage: line.page, line: line.line, targetPage: page, heading: null });
        }
    }
    return links;
}

/** Whether a body line is `entry`'s heading. */
function headingMatcher(entry: Entry): (line: string) => boolean {
    const title = normalize(entry.title);
    return (line) => {
        const text = normalize(line);
        const withoutNumber = normalize(stripNumber(line));
        if (entry.number !== null) {
            return (
                text === normalize(`${entry.number} ${entry.title}`) ||
                // A long heading that wraps: its first line is a good prefix of the title.
                (text.startsWith(normalize(entry.number) + ' ') && withoutNumber.length >= 12 && title.startsWith(withoutNumber))
            );
        }
        return withoutNumber === title;
    };
}

type Found = { page: number; paragraph: number; line: string };

function findHeadingLine(pages: PageText[], from: Cursor, matches: (line: string) => boolean): Found | null {
    for (let page = from.page; page < pages.length; page++) {
        const text = pages[page];
        const min = page === from.page ? from.paragraph : 0;
        for (const line of text.lines) {
            if (!matches(line.trim())) continue;
            const key = normalize(line);
            let paragraph = text.paragraphs.findIndex((p, i) => i >= min && normalize(p).startsWith(key));
            if (paragraph < 0) paragraph = text.paragraphs.findIndex((p, i) => i >= min && normalize(p).includes(key));
            if (paragraph < 0) continue;
            return { page, paragraph, line: line.trim() };
        }
    }
    return null;
}

function matchEntries(entries: Entry[], pages: PageText[], bodyStart: number): Heading[] {
    const headings: Heading[] = [];
    let cursor: Cursor = { page: bodyStart, paragraph: 0 };
    for (const entry of entries) {
        const title = normalize(entry.title);
        if (!title) continue;
        const found = findHeadingLine(pages, cursor, headingMatcher(entry));
        if (!found) continue;
        headings.push({ title: entry.number !== null ? `${entry.number}. ${entry.title}` : entry.title, page: found.page, paragraph: found.paragraph });
        cursor = { page: found.page, paragraph: found.paragraph + 1 };
    }
    return headings;
}

function outlineHeadings(outline: OutlineMark[], pages: PageText[], bodyStart: number): Heading[] {
    const headings: Heading[] = [];
    let cursor: Cursor = { page: bodyStart, paragraph: 0 };
    for (const mark of outline) {
        if (mark.page < 0 || mark.page >= pages.length || mark.page < cursor.page) continue;
        const title = normalize(stripNumber(mark.title));
        const paragraphs = pages[mark.page].paragraphs;
        const from = mark.page === cursor.page ? cursor.paragraph : 0;
        if (paragraphs.length && from >= paragraphs.length) continue;
        let paragraph = from;
        for (let i = from; i < paragraphs.length; i++) {
            if (normalize(stripNumber(paragraphs[i])).startsWith(title)) {
                paragraph = i;
                break;
            }
        }
        headings.push({ title: mark.title.trim(), page: mark.page, paragraph });
        cursor = { page: mark.page, paragraph: paragraph + 1 };
    }
    return headings;
}

function numberedHeadings(pages: PageText[], bodyStart: number): Heading[] {
    const headings: Heading[] = [];
    let expected: number | null = null;
    let cursor: Cursor = { page: bodyStart, paragraph: 0 };
    for (;;) {
        const wanted = expected;
        const found = findHeadingLine(pages, cursor, (line) => {
            const m = NUMBERED_HEADING.exec(line);
            if (!m) return false;
            const n = Number(m[1]);
            const okNumber = (wanted === null && n >= 0 && n <= 1) || n === wanted;
            return okNumber && line.split(' ').length <= MAX_HEADING_WORDS && !',.;:'.includes(line[line.length - 1]);
        });
        if (!found) break;
        headings.push({ title: found.line, page: found.page, paragraph: found.paragraph });
        expected = Number(NUMBERED_HEADING.exec(found.line)![1]) + 1;
        cursor = { page: found.page, paragraph: found.paragraph + 1 };
    }
    if (headings.length) {
        const back = findHeadingLine(pages, cursor, (line) => BACK_TITLES.test(line.trim()) && line.split(' ').length <= 3);
        if (back) headings.push({ title: back.line, page: back.page, paragraph: back.paragraph });
    }
    return headings;
}

function looksLikeTitlePage(pages: PageText[]): boolean {
    if (pages.length < 3) return false;
    const words = pages[0].lines.reduce((a, l) => a + l.split(' ').filter((w) => w.trim()).length, 0);
    return words >= 1 && words < TITLE_PAGE_MAX_WORDS;
}

function pageBlocks(pages: PageText[], bodyStart: number): NotesSection[] {
    const sections: NotesSection[] = [];
    if (bodyStart > 0) sections.push({ title: null, kind: 'front', startPage: 0, startParagraph: 0 });
    for (let start = bodyStart; start < pages.length; start += PAGES_PER_BLOCK) sections.push({ title: null, kind: 'body', startPage: start, startParagraph: 0 });
    if (!sections.length) sections.push({ title: null, kind: 'body', startPage: 0, startParagraph: 0 });
    return sections;
}

/**
 * The sections of a notes PDF. Overview notes from the study-pack builder share one layout: a title page, a contents
 * page, numbered sections and a closing "Sources" list. Trust, in order: the contents page, then the PDF's bookmarks,
 * then numbered headings. Before the first section is front matter (skipped), "Sources" and after is back matter
 * (skipped). Without structure, blocks of 5 pages.
 */
export function detectSections(rawPages: PageText[], outline: OutlineMark[] = []): NotesSection[] {
    if (!rawPages.length) return [];
    const pages = withoutRunningLines(rawPages);
    const contents = findContents(pages);
    const titlePage = (contents === null || contents[0] !== 0) && looksLikeTitlePage(pages);
    const bodyStart = Math.min(contents ? contents[1] + 1 : titlePage ? 1 : 0, pages.length);

    let headings = contents ? matchEntries(contentsEntries(pages, contents), pages, bodyStart) : [];
    if (headings.length < 2) headings = outlineHeadings(outline, pages, bodyStart);
    if (headings.length < 2) headings = numberedHeadings(pages, bodyStart);

    const hasFront = contents !== null || titlePage;
    if (!headings.length) return pageBlocks(pages, hasFront ? bodyStart : 0);

    const sections: NotesSection[] = [];
    const first = headings[0];
    if (first.page > 0 || first.paragraph > 0) sections.push({ title: null, kind: hasFront ? 'front' : 'body', startPage: 0, startParagraph: 0 });
    headings.forEach((h, i) => {
        const kind = i > 0 && BACK_TITLES.test(stripNumber(h.title)) ? 'back' : 'body';
        sections.push({ title: h.title, kind, startPage: h.page, startParagraph: h.paragraph });
    });
    const firstBack = sections.findIndex((s) => s.kind === 'back');
    return firstBack < 0 ? sections : sections.map((s, i) => (i > firstBack ? { ...s, kind: 'back' } : s));
}

// ---------------------------------------------------------------------------------------------
// A notes PDF as chapters for speed reading

export type NotesChapter = {
    title: string | null;
    kind: SectionKind;
    paragraphs: string[];
    firstPage: number;
    /** For each page from firstPage, the index of its first word in the chapter. */
    pageStarts: number[];
    wordCount: number;
};

export type NotesBook = { chapters: NotesChapter[]; totalWords: number; chapterStarts: number[]; firstBody: number };

export function buildBook(extracted: ExtractedPdf, countWords: (paragraph: string) => number): NotesBook {
    const pages = extracted.pages;
    const sections = detectSections(pages, extracted.outline);
    const chapters: NotesChapter[] = [];
    sections.forEach((section, i) => {
        const end = sections[i + 1];
        const endPage = end ? end.startPage : pages.length;
        const endParagraph = end ? end.startParagraph : 0;
        const paragraphs: string[] = [];
        const pageStarts: number[] = [];
        let words = 0;
        const lastPage = Math.min(endParagraph === 0 ? endPage - 1 : endPage, pages.length - 1);
        for (let page = section.startPage; page <= lastPage; page++) {
            const all = pages[page].paragraphs;
            const from = Math.min(page === section.startPage ? section.startParagraph : 0, all.length);
            const to = Math.min(Math.max(page === endPage ? endParagraph : all.length, from), all.length);
            pageStarts.push(words);
            for (const p of all.slice(from, to)) {
                paragraphs.push(p);
                words += countWords(p);
            }
        }
        if (words > 0) chapters.push({ title: section.title, kind: section.kind, paragraphs, firstPage: section.startPage, pageStarts, wordCount: words });
    });
    const chapterStarts: number[] = [];
    let total = 0;
    for (const c of chapters) {
        chapterStarts.push(total);
        total += c.wordCount;
    }
    const firstBody = Math.max(0, chapters.findIndex((c) => c.kind === 'body'));
    return { chapters, totalWords: total, chapterStarts, firstBody };
}

export type NotesPosition = { chapter: number; index: number };

export function pageOfWord(chapter: NotesChapter, index: number): number {
    let page = 0;
    for (let i = 0; i < chapter.pageStarts.length; i++) {
        if (chapter.pageStarts[i] <= index) page = i;
        else break;
    }
    return chapter.firstPage + page;
}

/** Absolute word → position, or null when out of range. */
export function locate(book: NotesBook, word: number): NotesPosition | null {
    if (word < 0 || word >= book.totalWords) return null;
    let chapter = 0;
    book.chapterStarts.forEach((s, i) => {
        if (s <= word) chapter = i;
    });
    return { chapter, index: word - book.chapterStarts[chapter] };
}

export function absolute(book: NotesBook, p: NotesPosition): number {
    return (book.chapterStarts[p.chapter] ?? book.totalWords) + p.index;
}

/** Where to start for PDF page `page`: the body chapter holding it, at that page's first word. */
export function positionForPage(book: NotesBook, page: number): NotesPosition {
    for (let i = 0; i < book.chapters.length; i++) {
        const c = book.chapters[i];
        if (c.kind === 'front') continue;
        const k = page - c.firstPage;
        if (k >= 0 && k < c.pageStarts.length && c.pageStarts[k] < c.wordCount) return { chapter: i, index: c.pageStarts[k] };
    }
    for (let i = book.chapters.length - 1; i >= 0; i--) {
        if (book.chapters[i].kind !== 'front' && page >= book.chapters[i].firstPage) return { chapter: i, index: 0 };
    }
    return { chapter: book.firstBody, index: 0 };
}

/** The chapter reading continues with: the next body chapter (back matter chosen explicitly runs on). Null at the end. */
export function nextChapterAfter(book: NotesBook, chapter: number): number | null {
    const current = book.chapters[chapter];
    if (!current) return null;
    for (let i = chapter + 1; i < book.chapters.length; i++) {
        if (current.kind === 'back' || book.chapters[i].kind === 'body') return i;
    }
    return null;
}

// ---------------------------------------------------------------------------------------------
// Titles and modules

/** The PDF's own title, else one from the file name: "EE5105-ecg-amp-overview.pdf" → "Ecg amp overview". */
export function noteTitle(fileName: string, pdfTitle: string | null | undefined, moduleCode: string | null): string {
    const own = pdfTitle?.trim();
    if (own) return own;
    let base = fileName.includes('.') ? fileName.slice(0, fileName.lastIndexOf('.')).trim() : fileName.trim();
    if (moduleCode && base.toLowerCase().startsWith(moduleCode.toLowerCase()) && base.length > moduleCode.length) base = base.slice(moduleCode.length);
    const words = base.replace(/[-_]+/g, ' ').trim().replace(/\s+/g, ' ');
    return words ? words[0].toUpperCase() + words.slice(1) : fileName;
}

/**
 * The module a notes PDF belongs to: a pack that lists it in pack.notes, else the longest module code the file name
 * starts with (followed by a separator), else null (the user is asked).
 */
export function moduleForNotes(fileName: string, packs: { moduleCode: string; notes: string[] }[], moduleCodes: string[]): string | null {
    const lower = fileName.toLowerCase();
    const byPack = packs.find((p) => p.notes.some((n) => n.toLowerCase() === lower));
    if (byPack) return byPack.moduleCode;
    let best: string | null = null;
    for (const code of moduleCodes) {
        if (!code || !lower.startsWith(code.toLowerCase())) continue;
        const next = fileName[code.length];
        if (next !== undefined && /[\p{L}\p{N}]/u.test(next)) continue;
        if (!best || code.length > best.length) best = code;
    }
    return best;
}

// ---------------------------------------------------------------------------------------------
// Links in the notes viewer

/**
 * A place to click on page `page` that leads to `targetPage`: a contents entry or one of the PDF's own internal links.
 * The area is in fractions of the page from its top left corner; `targetTop` is where on the target page to scroll to
 * (its section heading), as a fraction of its height, when known. (The Android app's PdfLink.)
 */
export type PdfLink = { page: number; left: number; top: number; right: number; bottom: number; targetPage: number; targetTop: number | null };

/** A line of text on a page, where it is (fractions of the page, from its top left corner). */
export type PlacedLine = { text: string; left: number; top: number; right: number; bottom: number };

/** A positioned piece of text, in fractions of the page from its top left corner (y: the baseline). */
export type PlacedItem = { str: string; left: number; right: number; baseline: number; height: number };

/** Items on the same baseline, top to bottom, each row left to right. */
function rowsOf(items: PlacedItem[]): PlacedItem[][] {
    const rows: PlacedItem[][] = [];
    for (const it of [...items].filter((i) => i.str.trim()).sort((a, b) => a.baseline - b.baseline)) {
        const row = rows[rows.length - 1];
        if (row && Math.abs(row[0].baseline - it.baseline) <= Math.max(0.003, row[0].height * 0.5)) row.push(it);
        else rows.push([it]);
    }
    return rows.map((row) => [...row].sort((a, b) => a.left - b.left));
}

/** Items on the same baseline make a line, read left to right. */
export function placedLines(items: PlacedItem[]): PlacedLine[] {
    return rowsOf(items).map((row) => {
        const sorted = row;
        return {
            text: sorted.map((i) => i.str.trim()).join(' '),
            left: sorted[0].left,
            right: Math.max(...row.map((i) => i.right)),
            top: Math.min(...row.map((i) => i.baseline - i.height)),
            bottom: Math.max(...row.map((i) => i.baseline + i.height * 0.25)),
        };
    });
}

/** One line holds the other: a contents line may be extracted with or without its dot leaders and page number. */
function sameLine(placed: string, wanted: string): boolean {
    return placed === wanted || placed.startsWith(wanted + ' ') || (wanted.startsWith(placed + ' ') && placed.length >= 4);
}

/** The contents entries placed on their pages: the entries in order, each on the next line that reads the same. */
export function placeContentsLinks(entries: ContentsLink[], placed: Map<number, PlacedLine[]>): PdfLink[] {
    const links: PdfLink[] = [];
    const used = new Map<number, number>();
    for (const entry of entries) {
        const lines = placed.get(entry.contentsPage);
        const key = normalize(entry.line);
        if (!lines || !key) continue;
        const keys = lines.map((l) => normalize(l.text));
        let index = -1;
        for (let i = used.get(entry.contentsPage) ?? 0; i < lines.length; i++) {
            if (sameLine(keys[i], key)) {
                index = i;
                break;
            }
        }
        if (index < 0) continue;
        used.set(entry.contentsPage, index + 1);
        const line = lines[index];
        const heading = entry.heading ? normalize(entry.heading) : null;
        const target = heading ? placed.get(entry.targetPage)?.find((l) => sameLine(normalize(l.text), heading)) : undefined;
        const pad = (line.bottom - line.top) * 0.35;
        links.push({
            page: entry.contentsPage,
            left: Math.max(0, line.left - 0.02),
            top: Math.max(0, line.top - pad),
            right: Math.min(1, line.right + 0.02),
            bottom: Math.min(1, line.bottom + pad),
            targetPage: entry.targetPage,
            targetTop: target ? target.top : null,
        });
    }
    return links;
}

// ---------------------------------------------------------------------------------------------
// Search in the notes viewer

export type Box = { left: number; top: number; right: number; bottom: number };
/** A match of a search: page `page`, highlighted by `boxes` (fractions of the page, from its top left corner). */
export type SearchHit = { page: number; boxes: Box[] };

/** Lower case, accents dropped, so "Résumé" finds "resume"; one character in for one character out. */
function foldChar(c: string): string {
    const f = c.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
    return f.length === 1 ? f : c.toLowerCase().charAt(0) || c;
}

/**
 * Every place `query` appears in the pages' text, in reading order: case and accents ignored, runs of spaces matching
 * any spacing. A match is found within a line; each is highlighted over the text it covers (items are split by the
 * share of their characters, as their real glyph widths are not known).
 */
export function searchPages(pages: PlacedItem[][], query: string): SearchHit[] {
    const words = query.trim().split(/\s+/).filter(Boolean).map((w) => [...w].map(foldChar).join(''));
    if (!words.length) return [];
    const needle = words.join(' ');
    const hits: SearchHit[] = [];
    pages.forEach((items, page) => {
        for (const row of rowsOf(items)) {
            // The line's text (items joined by single spaces, spaces collapsed) and, per character, its item and place.
            let text = '';
            const at: { item: PlacedItem; index: number; count: number }[] = [];
            row.forEach((item, k) => {
                const str = item.str.replace(/\s+/g, ' ').trim();
                if (k > 0 && !text.endsWith(' ')) {
                    text += ' ';
                    at.push({ item, index: -1, count: str.length });
                }
                [...str].forEach((c, i) => {
                    text += foldChar(c);
                    at.push({ item, index: i, count: str.length });
                });
            });
            for (let from = text.indexOf(needle); from >= 0; from = text.indexOf(needle, from + Math.max(1, needle.length))) {
                const boxes = new Map<PlacedItem, Box>();
                for (let i = from; i < from + needle.length; i++) {
                    const { item, index, count } = at[i];
                    if (index < 0) continue;
                    const width = item.right - item.left;
                    const left = item.left + (width * index) / count;
                    const right = item.left + (width * (index + 1)) / count;
                    const box = boxes.get(item);
                    if (box) box.right = Math.max(box.right, right);
                    else boxes.set(item, { left, right, top: item.baseline - item.height, bottom: item.baseline + item.height * 0.25 });
                }
                if (boxes.size) hits.push({ page, boxes: [...boxes.values()] });
            }
        }
    });
    return hits;
}
