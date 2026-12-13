// Diagrams (`diagrams` in a .studypack.json): small declarative drawings, a frame plus primitive elements with
// plain-Unicode labels. The same spec is drawn as SVG in the notes PDF by the study-pack-builder skill and natively by
// the Android app (core/quiz Diagram.kt, DiagramScene.kt); this is a port of those, so all three draw the same picture.
// Everything here is lenient: a problem is reported and what can't be drawn is left out, never the pack.

export type DiagramFrame = {
    type: 'canvas' | 'axes';
    w?: number;
    h?: number;
    x?: [number, number];
    y?: [number, number];
    equal?: boolean;
    ticks?: number[];
    xLabel?: string;
    yLabel?: string;
    grid?: boolean;
};

export type Emphasis = 'normal' | 'highlight' | 'dim';

/** One primitive; which fields apply depends on `type` (see the builder skill's section 6.1). */
export type DiagramElement = {
    type: string;
    id?: string;
    at?: number[];
    w?: number;
    h?: number;
    label?: string;
    shape?: string;
    from?: string | number[];
    to?: string | number[];
    arrow?: string;
    labelPos?: string;
    labelAt?: number[];
    points?: number[][];
    closed?: boolean;
    r?: number;
    marker?: string;
    text?: string;
    anchor?: string;
    italic?: boolean;
    color?: string;
    fill?: string;
    dash?: boolean;
    size?: string;
    weight?: number;
    /** `image` only: the picture as a data:image/png|jpeg|webp;base64 URI. Links to the web are never fetched. */
    src?: string;
    /** Set by a question's view, never read from a file. */
    emphasis?: Emphasis;
};

export type Diagram = { id: string; title: string; alt: string; topic?: string; frame: DiagramFrame; elements: DiagramElement[] };

/** How a question shows a diagram: highlight, hide or mask elements by ID, or patch their fields. */
export type DiagramView = {
    diagram: string;
    highlight: string[];
    hide: string[];
    mask: string[];
    patch: Record<string, Record<string, unknown>>;
    alt?: string;
    title?: string;
};

/** A question's diagrams, ready to draw: `options` are in answer order (correct first). */
export type QuestionDiagrams = { prompt?: Diagram; options?: Diagram[]; optionCaptions: boolean };

export const TYPES = new Set(['box', 'arrow', 'line', 'path', 'circle', 'point', 'text', 'image']);
/** The largest embedded picture accepted, as written in the file (base64 included). */
export const MAX_IMAGE_CHARS = 400_000;
const DATA_URI = /^data:image\/(png|jpeg|jpg|webp);base64,[A-Za-z0-9+/=\s]+$/;
/** True if `src` is an embedded picture the app will draw: a base64 data URI, never a link. */
export const imageOk = (src: unknown): src is string => typeof src === 'string' && src.length <= MAX_IMAGE_CHARS && DATA_URI.test(src);
export const COLORS = new Set(['ink', 'blue', 'red', 'green', 'orange', 'purple', 'grey']);
export const MAX_ELEMENTS = 400;
export const MAX_POINTS = 2000;
export const MASK = '?';
const ID = /^[A-Za-z0-9][A-Za-z0-9_.-]*$/;

const isObj = (x: unknown): x is Record<string, any> => !!x && typeof x === 'object' && !Array.isArray(x);
const num = (x: unknown): number | undefined => (typeof x === 'number' && Number.isFinite(x) ? x : undefined);
const xy = (v: unknown): v is number[] => Array.isArray(v) && v.length === 2 && v.every((c) => num(c) !== undefined);
const text = (x: unknown): string | undefined => (typeof x === 'string' && x.trim() ? x.trim() : undefined);

/** Keeps only the fields an element can have, with the right types; returns null if a field has the wrong type. */
function element(raw: unknown): DiagramElement | null {
    if (!isObj(raw) || typeof raw.type !== 'string') return null;
    const e: DiagramElement = { type: raw.type };
    const strings = ['id', 'label', 'shape', 'arrow', 'labelPos', 'marker', 'text', 'anchor', 'color', 'fill', 'size', 'src'] as const;
    for (const k of strings) {
        if (raw[k] === undefined || raw[k] === null) continue;
        if (typeof raw[k] !== 'string') return null;
        (e as any)[k] = raw[k];
    }
    for (const k of ['w', 'h', 'r', 'weight'] as const) {
        if (raw[k] === undefined || raw[k] === null) continue;
        if (num(raw[k]) === undefined) return null;
        e[k] = raw[k];
    }
    for (const k of ['closed', 'italic', 'dash'] as const) {
        if (raw[k] === undefined || raw[k] === null) continue;
        if (typeof raw[k] !== 'boolean') return null;
        e[k] = raw[k];
    }
    for (const k of ['at', 'labelAt'] as const) {
        if (raw[k] === undefined || raw[k] === null) continue;
        if (!Array.isArray(raw[k])) return null;
        e[k] = raw[k];
    }
    for (const k of ['from', 'to'] as const) {
        if (raw[k] === undefined || raw[k] === null) continue;
        if (typeof raw[k] !== 'string' && !Array.isArray(raw[k])) return null;
        e[k] = raw[k];
    }
    if (raw.points !== undefined && raw.points !== null) {
        if (!Array.isArray(raw.points)) return null;
        e.points = raw.points;
    }
    return e;
}

/** Why `e` can't be drawn, or null if it can. */
export function problem(e: DiagramElement, boxes: Set<string>): string | null {
    const endOk = (v: unknown) => (typeof v === 'string' ? boxes.has(v) : xy(v));
    switch (e.type) {
        case 'box':
            if (!xy(e.at)) return 'needs "at": [x, y]';
            return (e.w ?? 1) <= 0 || (e.h ?? 1) <= 0 ? 'needs a positive size' : null;
        case 'arrow':
        case 'line':
            return endOk(e.from) && endOk(e.to) ? null : 'needs "from" and "to" as [x, y] or the id of a box';
        case 'path': {
            const p = e.points;
            return p && p.length >= 2 && p.length <= MAX_POINTS && p.every(xy) ? null : `needs 2 to ${MAX_POINTS} "points" as [x, y]`;
        }
        case 'circle':
            return xy(e.at) && (e.r ?? 0) > 0 ? null : 'needs "at" and a positive "r"';
        case 'point':
            return xy(e.at) ? null : 'needs "at": [x, y]';
        case 'text':
            return xy(e.at) && e.text?.trim() ? null : 'needs "at" and "text"';
        case 'image':
            if (!xy(e.at) || !((e.w ?? 0) > 0) || !((e.h ?? 0) > 0)) return 'needs "at" and a positive "w" and "h"';
            if ((e.src?.length ?? 0) > MAX_IMAGE_CHARS) return `has a picture over ${MAX_IMAGE_CHARS / 1000} k characters`;
            return imageOk(e.src) ? null : 'needs "src" as a data:image/png, jpeg or webp base64 URI';
        default:
            return 'has an unknown type';
    }
}

function frameOf(raw: unknown): DiagramFrame | null {
    if (!isObj(raw)) return null;
    const f: DiagramFrame = { type: raw.type };
    for (const k of ['w', 'h'] as const) if (raw[k] !== undefined) f[k] = num(raw[k]);
    if (raw.type === 'axes') {
        if (!xy(raw.x) || !xy(raw.y) || raw.x[0] >= raw.x[1] || raw.y[0] >= raw.y[1]) return null;
        if ((f.w !== undefined && f.w <= 0) || (f.h !== undefined && f.h <= 0)) return null;
        f.x = [raw.x[0], raw.x[1]];
        f.y = [raw.y[0], raw.y[1]];
        f.equal = raw.equal === true;
        f.grid = raw.grid === true;
        if (Array.isArray(raw.ticks)) f.ticks = raw.ticks.map((t: unknown) => num(t) ?? 0);
        f.xLabel = text(raw.xLabel);
        f.yLabel = text(raw.yLabel);
        return f;
    }
    if (raw.type === 'canvas') return (f.w ?? 0) > 0 && (f.h ?? 0) > 0 ? f : null;
    return null;
}

/** Drops elements that can't be drawn and fixes unknown colour names, reporting each. */
function clean(name: string, elements: DiagramElement[], problems: string[]): DiagramElement[] {
    const boxes = new Set(elements.filter((e) => e.type === 'box' && e.id).map((e) => e.id!));
    const out: DiagramElement[] = [];
    elements.forEach((e, i) => {
        const what = `${name}: element ${i + 1} (${e.type})`;
        const why = problem(e, boxes);
        if (why) {
            problems.push(`${what} ${why}; it is left out.`);
            return;
        }
        const fixed = { ...e };
        if (e.color !== undefined && !COLORS.has(e.color)) {
            problems.push(`${what}: colour "${e.color}" is not a palette name; using ink.`);
            delete fixed.color;
        }
        if (e.fill !== undefined && e.fill !== 'none' && !COLORS.has(e.fill)) {
            problems.push(`${what}: fill "${e.fill}" is not a palette name; using none.`);
            delete fixed.fill;
        }
        out.push(fixed);
    });
    return out;
}

/**
 * Reads one diagram from a pack, leniently: an element that can't be drawn is left out with a problem, and the diagram
 * is null only if it has no usable ID, frame or elements.
 */
export function readDiagram(raw: unknown, problems: string[]): Diagram | null {
    if (!isObj(raw)) {
        problems.push('a diagram is not a JSON object.');
        return null;
    }
    const id = typeof raw.id === 'string' ? raw.id.trim() : '';
    if (!id || !ID.test(id)) {
        problems.push('a diagram has no usable id (letters, digits, hyphens or underscores).');
        return null;
    }
    const name = `Diagram "${id}"`;
    const frame = frameOf(raw.frame);
    if (!frame) {
        problems.push(
            `${name}: the frame is missing or wrong. Use {"type": "canvas", "w": …, "h": …} or {"type": "axes", "x": [min, max], "y": [min, max]}.`,
        );
        return null;
    }
    if (!Array.isArray(raw.elements) || !raw.elements.length) {
        problems.push(`${name} has no elements.`);
        return null;
    }
    if (raw.elements.length > MAX_ELEMENTS) problems.push(`${name} has ${raw.elements.length} elements; only the first ${MAX_ELEMENTS} are drawn.`);
    const decoded: DiagramElement[] = [];
    raw.elements.slice(0, MAX_ELEMENTS).forEach((r: unknown, i: number) => {
        const e = element(r);
        if (e) decoded.push(e);
        else problems.push(`${name}: element ${i + 1} has a value of the wrong type; it is left out.`);
    });
    const elements = clean(name, decoded, problems);
    if (!elements.length) {
        problems.push(`${name} has no elements that can be drawn.`);
        return null;
    }
    const title = text(raw.title) ?? '';
    const alt = text(raw.alt) ?? '';
    if (!alt) problems.push(`${name} has no alt text. Describe everything it shows in words, for screen readers.`);
    return { id, title, alt: alt || title, topic: text(raw.topic), frame, elements };
}

/**
 * Reads a question's `diagramView` or one entry of `optionDiagrams`: a diagram ID, or `{"diagram": id, "highlight": [...],
 * "hide": [...], "mask": [...], "patch": {elementId: {...}}, "alt": "...", "title": "..."}`.
 */
export function readView(raw: unknown, defaultDiagram: string | undefined, problems: string[]): DiagramView | null {
    const plain = (diagram: string): DiagramView => ({ diagram, highlight: [], hide: [], mask: [], patch: {} });
    if (raw === undefined || raw === null) return defaultDiagram ? plain(defaultDiagram) : null;
    if (typeof raw === 'string') {
        if (raw.trim()) return plain(raw.trim());
        problems.push('a diagram view names no diagram.');
        return null;
    }
    if (!isObj(raw)) {
        problems.push('a diagram view must be an object like {"diagram": "id", "highlight": ["element-id"]}.');
        return null;
    }
    const diagram = text(raw.diagram) ?? defaultDiagram;
    if (!diagram) {
        problems.push('a diagram view names no diagram.');
        return null;
    }
    const ids = (key: string): string[] => {
        const v = raw[key];
        if (v === undefined || v === null) return [];
        if (typeof v === 'string') return v.trim() ? [v.trim()] : [];
        if (Array.isArray(v)) return v.filter((x): x is string => typeof x === 'string' && !!x.trim()).map((x) => x.trim());
        problems.push(`"${key}" must be a list of element ids.`);
        return [];
    };
    const patch: Record<string, Record<string, unknown>> = {};
    if (isObj(raw.patch)) {
        for (const [k, v] of Object.entries(raw.patch)) {
            if (isObj(v)) patch[k] = v;
            else problems.push(`patch for "${k}" must be an object of element fields.`);
        }
    } else if (raw.patch !== undefined && raw.patch !== null) problems.push('"patch" must be an object keyed by element id.');
    return { diagram, highlight: ids('highlight'), hide: ids('hide'), mask: ids('mask'), patch, alt: text(raw.alt), title: text(raw.title) };
}

const isPlain = (v: DiagramView) =>
    !v.highlight.length && !v.hide.length && !v.mask.length && !Object.keys(v.patch).length && v.alt === undefined && v.title === undefined;

/** Patches, hidden or masked elements can make the diagram's own title wrong, so it is kept only without them. */
const keepsTitle = (v: DiagramView) => v.title !== undefined || (!v.hide.length && !v.mask.length && !Object.keys(v.patch).length);

/** `diagram` as `view` shows it: patched, hidden elements removed, masked labels and emphasis set. Throws if `strict` and a patch breaks an element. */
export function applyView(diagram: Diagram, view: DiagramView, strict = false): Diagram {
    if (isPlain(view)) return diagram;
    const patched = diagram.elements.map((e) => {
        const p = e.id !== undefined ? view.patch[e.id] : undefined;
        if (!p) return e;
        const merged: Record<string, unknown> = { ...e };
        for (const [k, v] of Object.entries(p)) {
            if (v === null) delete merged[k];
            else merged[k] = v;
        }
        const decoded = element(merged);
        if (!decoded) {
            if (strict) throw new Error(`element "${e.id}" has a value of the wrong type`);
            return e;
        }
        return decoded;
    });
    const hidden = new Set(view.hide);
    const kept = patched.filter((e) => e.id === undefined || !hidden.has(e.id));
    const boxes = new Set(kept.filter((e) => e.type === 'box' && e.id).map((e) => e.id!));
    const drawable = kept.filter((e) => {
        const why = problem(e, boxes);
        if (why && strict) {
            // An arrow to a hidden box goes with it; anything else broken by a patch is an error.
            const toHidden = [e.from, e.to].some((v) => typeof v === 'string' && hidden.has(v));
            if (!toHidden) throw new Error(`element ${e.id ? `"${e.id}"` : `(${e.type})`} ${why}`);
        }
        return !why;
    });
    const masked = new Set(view.mask);
    const lit = new Set(view.highlight);
    const elements = drawable.map((e): DiagramElement => {
        const out = { ...e };
        if (e.id !== undefined && masked.has(e.id)) {
            if (e.type === 'text') out.text = MASK;
            else out.label = MASK;
        }
        out.emphasis = !lit.size ? 'normal' : e.id !== undefined && lit.has(e.id) ? 'highlight' : 'dim';
        return out;
    });
    return { ...diagram, title: view.title ?? (keepsTitle(view) ? diagram.title : ''), alt: view.alt ?? diagram.alt, elements };
}

/** Checks `view` against `diagram`, returning the diagram as shown, or null if it can't be shown. */
export function checkView(diagram: Diagram, view: DiagramView, problems: string[]): Diagram | null {
    const ids = new Set(diagram.elements.map((e) => e.id).filter(Boolean));
    const unknown = [...new Set([...view.highlight, ...view.hide, ...view.mask, ...Object.keys(view.patch)])].filter((x) => !ids.has(x));
    if (unknown.length) problems.push(`diagram "${diagram.id}" has no element with id ${unknown.map((x) => `"${x}"`).join(', ')}.`);
    let applied: Diagram;
    try {
        applied = applyView(diagram, view, true);
    } catch (e) {
        problems.push(`a patch to diagram "${diagram.id}" can't be drawn: ${(e as Error).message}.`);
        return null;
    }
    if (!applied.elements.length) {
        problems.push(`the view of diagram "${diagram.id}" hides every element.`);
        return null;
    }
    return applied;
}

// ---------------------------------------------------------------------------------------------------------------------
// Layout: a diagram as plain shapes in its own units (points at print size, y down), matching the SVG renderer.

export type Pt = [number, number];
export type SceneColor = 'ink' | 'blue' | 'red' | 'green' | 'orange' | 'purple' | 'grey' | 'axis' | 'tick' | 'grid' | 'background';
type Base = { emphasis: Emphasis; clipped: boolean };
export type Shape =
    | (Base & { kind: 'poly'; points: Pt[]; closed: boolean; stroke?: SceneColor; width: number; dash: boolean; fill?: SceneColor; solid: boolean })
    | (Base & { kind: 'circle'; c: Pt; r: number; stroke?: SceneColor; width: number; dash: boolean; fill?: SceneColor; solid: boolean })
    | (Base & { kind: 'box'; x: number; y: number; w: number; h: number; rx: number; stroke: SceneColor; width: number; dash: boolean; fill?: SceneColor })
    | (Base & { kind: 'image'; x: number; y: number; w: number; h: number; src: string })
    | (Base & { kind: 'label'; at: Pt; text: string; size: number; anchor: 'start' | 'middle' | 'end'; color: SceneColor; italic: boolean; bottom: boolean });
export type Scene = { width: number; height: number; plot?: { x: number; y: number; w: number; h: number }; shapes: Shape[] };

const FONT: Record<string, number> = { s: 10, m: 12, l: 14 };
const fontSize = (size: string | undefined, fallback = 'm') => FONT[size ?? ''] ?? FONT[fallback];
const [L, T, R, B] = [44, 14, 14, 34];
const OFF: Record<string, [number, number]> = { n: [0, -1], s: [0, 1], e: [1, 0], w: [-1, 0], ne: [1, -1], nw: [-1, -1], se: [1, 1], sw: [-1, 1] };
const HEAD = 8;
const POINT_R = 3.5;
export const STROKE = 1.2;

const colorOf = (name: string | undefined): SceneColor => (name && COLORS.has(name) ? (name as SceneColor) : 'ink');

/** Tick values from a to b: every `step`, or a round step giving about five ticks. */
export function ticks(a: number, b: number, step?: number): number[] {
    let s = step && step > 0 ? step : 0;
    if (!s) {
        const r = (b - a) / 5;
        const p = 10 ** Math.floor(Math.log10(r));
        s = [1, 2, 2.5, 5, 10].map((m) => m * p).reduce((best, q) => (Math.abs(r - q) < Math.abs(r - best) ? q : best));
    }
    const first = Math.ceil(a / s - 1e-9);
    const last = Math.floor(b / s + 1e-9);
    if (last - first > 200) return [];
    const out: number[] = [];
    for (let i = first; i <= last; i++) out.push(Math.round(i * s * 1e10) / 1e10 + 0);
    return out;
}

/** A number as a tick label: no trailing zeros, and a real minus sign. */
export const tickLabel = (v: number) => String(Number(v.toPrecision(6))).replace('-', '−');

export function layout(d: Diagram): Scene {
    const f = d.frame;
    const axes = f.type === 'axes';
    const out: Shape[] = [];
    let width: number, height: number, k: number, plot: Scene['plot'];
    let p: (x: number, y: number) => Pt;
    if (axes) {
        const [x0, x1] = f.x!;
        const [y0, y1] = f.y!;
        const pw = (f.w ?? 360) - L - R;
        const ph = f.equal ? (pw * (y1 - y0)) / (x1 - x0) : (f.h ?? 240) - T - B;
        width = pw + L + R;
        height = ph + T + B;
        k = pw / (x1 - x0);
        plot = { x: L, y: T, w: pw, h: ph };
        p = (x, y) => [L + ((x - x0) / (x1 - x0)) * pw, T + ((y1 - y) / (y1 - y0)) * ph];
    } else {
        width = f.w!;
        height = f.h!;
        k = 1;
        p = (x, y) => [x, y];
    }
    const at = (v: number[]) => p(v[0], v[1]);
    const N = { emphasis: 'normal' as Emphasis, clipped: false };
    const label = (s: string, x: number, y: number, size: number, anchor: 'start' | 'middle' | 'end', color: SceneColor, extra: Partial<Shape> = {}) =>
        out.push({ ...N, kind: 'label', at: [x, y], text: s, size, anchor, color, italic: false, bottom: false, ...extra } as Shape);

    if (axes) {
        const [x0, x1] = f.x!;
        const [y0, y1] = f.y!;
        const ay = y0 <= 0 && 0 <= y1 ? 0 : y0;
        const ax = x0 <= 0 && 0 <= x1 ? 0 : x0;
        const xs = ticks(x0, x1, f.ticks?.[0]);
        const ys = ticks(y0, y1, f.ticks?.[1]);
        const line = (a: Pt, b: Pt, color: SceneColor, w: number) =>
            out.push({ ...N, kind: 'poly', points: [a, b], closed: false, stroke: color, width: w, dash: false, solid: false });
        if (f.grid) {
            for (const v of xs) line(p(v, y0), p(v, y1), 'grid', 0.6);
            for (const v of ys) line(p(x0, v), p(x1, v), 'grid', 0.6);
        }
        line(p(x0, ay), p(x1, ay), 'axis', 1);
        line(p(ax, y0), p(ax, y1), 'axis', 1);
        for (const v of xs) if (v !== 0 || ax !== 0) label(tickLabel(v), p(v, ay)[0], p(v, ay)[1] + 11, fontSize('s'), 'middle', 'tick');
        for (const v of ys) if (v !== 0 || ay !== 0) label(tickLabel(v), p(ax, v)[0] - 5, p(ax, v)[1], fontSize('s'), 'end', 'tick');
        if (f.xLabel) label(f.xLabel, plot!.x + plot!.w, plot!.y + plot!.h + 26, fontSize('m'), 'end', 'ink', { italic: true } as Partial<Shape>);
        if (f.yLabel) label(f.yLabel, L + 4, T - 4, fontSize('m'), 'start', 'ink', { italic: true, bottom: true } as Partial<Shape>);
    }

    type Geom = { c: Pt; w: number; h: number; shape: string };
    const geom = (e: DiagramElement): Geom => {
        const shape = e.shape ?? 'rect';
        return { c: at(e.at!), w: k * (e.w ?? 80), h: k * (e.h ?? (shape === 'circle' ? e.w ?? 80 : 36)), shape };
    };
    const boxes = new Map<string, Geom>();
    for (const e of d.elements) if (e.type === 'box' && e.id) boxes.set(e.id, geom(e));
    const edge = (b: Geom, to: Pt): Pt => {
        const dx = to[0] - b.c[0];
        const dy = to[1] - b.c[1];
        if (!dx && !dy) return b.c;
        const s =
            b.shape === 'circle'
                ? b.w / 2 / Math.hypot(dx, dy)
                : b.shape === 'diamond'
                  ? 1 / (Math.abs(dx) / (b.w / 2) + Math.abs(dy) / (b.h / 2))
                  : Math.min(dx ? b.w / 2 / Math.abs(dx) : 1e9, dy ? b.h / 2 / Math.abs(dy) : 1e9);
        return [b.c[0] + dx * s, b.c[1] + dy * s];
    };

    for (const e of d.elements) {
        const c = colorOf(e.color);
        const em: Emphasis = e.emphasis ?? 'normal';
        const clipped = axes && ['line', 'arrow', 'path', 'circle'].includes(e.type);
        const fill = e.fill && e.fill !== 'none' && ['box', 'circle', 'path'].includes(e.type) ? colorOf(e.fill) : undefined;
        const w = e.weight && e.weight > 0 ? e.weight : STROKE;
        const base = { emphasis: em, clipped };
        const head = (a: Pt, b: Pt) => {
            const t = Math.atan2(b[1] - a[1], b[0] - a[0]);
            const pts: Pt[] = [b, ...[-0.4, 0.4].map((q): Pt => [b[0] - HEAD * Math.cos(t + q), b[1] - HEAD * Math.sin(t + q)])];
            out.push({ ...base, kind: 'poly', points: pts, closed: true, width: 0, dash: false, fill: c, solid: true });
        };
        const lab = (x: number, y: number, s: string, pos: string, gap: number) => {
            const [dx, dy] = OFF[pos] ?? [0, -1];
            const [bx, by] = xy(e.labelAt) ? at(e.labelAt) : [x, y];
            label(s, bx + dx * gap, by + dy * gap, fontSize(e.size, 's'), dx > 0 ? 'start' : dx < 0 ? 'end' : 'middle', c, { emphasis: em } as Partial<Shape>);
        };
        switch (e.type) {
            case 'box': {
                const b = (e.id && boxes.get(e.id)) || geom(e);
                const [x, y] = b.c;
                if (b.shape === 'circle') out.push({ ...base, kind: 'circle', c: b.c, r: b.w / 2, stroke: c, width: w, dash: !!e.dash, fill, solid: false });
                else if (b.shape === 'diamond')
                    out.push({
                        ...base,
                        kind: 'poly',
                        points: [[x, y - b.h / 2], [x + b.w / 2, y], [x, y + b.h / 2], [x - b.w / 2, y]],
                        closed: true,
                        stroke: c,
                        width: w,
                        dash: !!e.dash,
                        fill,
                        solid: false,
                    });
                else out.push({ ...base, kind: 'box', x: x - b.w / 2, y: y - b.h / 2, w: b.w, h: b.h, rx: b.shape === 'round' ? 6 : 0, stroke: c, width: w, dash: !!e.dash, fill });
                const lines = e.label ? e.label.split('\n') : [];
                const fs = fontSize(e.size);
                lines.forEach((s, i) => {
                    if (s) label(s, x, y + (i - (lines.length - 1) / 2) * fs * 1.15, fs, 'middle', 'ink', { emphasis: em } as Partial<Shape>);
                });
                break;
            }
            case 'line':
            case 'arrow': {
                const centre = (v: string | number[]) => (typeof v === 'string' ? boxes.get(v)!.c : at(v));
                let a = centre(e.from!);
                let b = centre(e.to!);
                if (typeof e.from === 'string') a = edge(boxes.get(e.from)!, b);
                if (typeof e.to === 'string') b = edge(boxes.get(e.to)!, a);
                const heads = e.arrow ?? (e.type === 'arrow' ? 'end' : 'none');
                out.push({ ...base, kind: 'poly', points: [a, b], closed: false, stroke: c, width: w, dash: !!e.dash, solid: false });
                if (heads === 'end' || heads === 'both') head(a, b);
                if (heads === 'start' || heads === 'both') head(b, a);
                if (e.label) lab((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, e.label, e.labelPos ?? 'n', 6);
                break;
            }
            case 'path': {
                const q = e.points!.map(at);
                out.push({ ...base, kind: 'poly', points: q, closed: !!e.closed, stroke: c, width: w, dash: !!e.dash, fill, solid: false });
                if (e.arrow === 'end') head(q[q.length - 2], q[q.length - 1]);
                if (e.label) lab(q[q.length - 1][0], q[q.length - 1][1], e.label, e.labelPos ?? 'e', 5);
                break;
            }
            case 'circle':
                out.push({ ...base, kind: 'circle', c: at(e.at!), r: k * e.r!, stroke: c, width: w, dash: !!e.dash, fill, solid: false });
                break;
            case 'point': {
                const [x, y] = at(e.at!);
                const r = POINT_R;
                const nb = { emphasis: em, clipped: false };
                const m = e.marker ?? 'dot';
                if (m === 'o') out.push({ ...nb, kind: 'circle', c: [x, y], r: r + 1, stroke: c, width: 1.6, dash: false, fill: 'background', solid: true });
                else if (m === 'x') {
                    out.push({ ...nb, kind: 'poly', points: [[x - r, y - r], [x + r, y + r]], closed: false, stroke: c, width: 2, dash: false, solid: false });
                    out.push({ ...nb, kind: 'poly', points: [[x - r, y + r], [x + r, y - r]], closed: false, stroke: c, width: 2, dash: false, solid: false });
                } else if (m === 'square')
                    out.push({ ...nb, kind: 'poly', points: [[x - r, y - r], [x + r, y - r], [x + r, y + r], [x - r, y + r]], closed: true, width: 0, dash: false, fill: c, solid: true });
                else out.push({ ...nb, kind: 'circle', c: [x, y], r, width: 0, dash: false, fill: c, solid: true });
                if (e.label) lab(x, y, e.label, e.labelPos ?? 'ne', 7);
                break;
            }
            case 'image': {
                const [x, y] = at(e.at!);
                const iw = k * e.w!;
                const ih = k * e.h!;
                if (e.label === MASK) {
                    out.push({ ...base, kind: 'box', x: x - iw / 2, y: y - ih / 2, w: iw, h: ih, rx: 6, stroke: 'grey', width: w, dash: true, fill: 'grey' });
                    label(MASK, x, y, fontSize('l') * 3, 'middle', 'grey', { emphasis: em } as Partial<Shape>);
                } else {
                    out.push({ ...base, kind: 'image', x: x - iw / 2, y: y - ih / 2, w: iw, h: ih, src: e.src! });
                    if (e.label) label(e.label, x, y + ih / 2 + 10, fontSize(e.size, 's'), 'middle', c, { emphasis: em } as Partial<Shape>);
                }
                break;
            }
            case 'text': {
                const [x, y] = at(e.at!);
                const anchor = e.anchor === 'start' || e.anchor === 'end' ? e.anchor : 'middle';
                label(e.text!, x, y, fontSize(e.size), anchor, c, { italic: !!e.italic, emphasis: em } as Partial<Shape>);
                break;
            }
        }
    }
    return { width, height, plot, shapes: out };
}

// ---------------------------------------------------------------------------------------------------------------------
// SVG: colours are CSS variables (--dg-ink, --dg-blue, …), so the stylesheet maps the palette for light and dark.

const esc = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const n = (v: number) => (Math.round(v * 10) / 10).toString();
const col = (c: SceneColor) => `var(--dg-${c})`;
let clipIds = 0;

/** The diagram as an SVG string, sized by its viewBox (CSS sets the width). Highlighted elements get a glow, the rest fade. */
export function toSvg(d: Diagram, label = d.alt): string {
    const scene = layout(d);
    const clip = `dg-clip-${++clipIds}`;
    const parts: string[] = [];
    for (const s of scene.shapes) {
        const attrs: string[] = [];
        if (s.emphasis === 'dim') attrs.push('opacity="0.4"');
        if (s.clipped && scene.plot) attrs.push(`clip-path="url(#${clip})"`);
        const lit = s.emphasis === 'highlight';
        const stroke = (c: SceneColor | undefined, w: number, dash: boolean) =>
            c ? ` stroke="${col(c)}" stroke-width="${n(w * (lit ? 1.8 : 1))}"${dash ? ' stroke-dasharray="5 3"' : ''} stroke-linejoin="round"` : ' stroke="none"';
        const fill = (c: SceneColor | undefined, solid: boolean) =>
            c ? ` fill="${col(c)}"${solid ? '' : ` fill-opacity="${lit ? 0.3 : 0.15}"`}` : ' fill="none"';
        const glow = (shape: string) => (lit ? shape.replace(/ (stroke|fill)(-[a-z]+)?="[^"]*"/g, '').replace(/\/>$/, ' class="dg-glow"/>') : '');
        let el = '';
        if (s.kind === 'poly') {
            const pts = s.points.map((q) => `${n(q[0])},${n(q[1])}`).join(' ');
            const tag = s.closed ? 'polygon' : 'polyline';
            el = `<${tag} points="${pts}"${stroke(s.stroke, s.width, s.dash)}${fill(s.fill, s.solid)}/>`;
        } else if (s.kind === 'circle') {
            el = `<circle cx="${n(s.c[0])}" cy="${n(s.c[1])}" r="${n(s.r)}"${stroke(s.stroke, s.width, s.dash)}${fill(s.fill, s.solid)}/>`;
        } else if (s.kind === 'box') {
            el = `<rect x="${n(s.x)}" y="${n(s.y)}" width="${n(s.w)}" height="${n(s.h)}" rx="${s.rx}"${stroke(s.stroke, s.width, s.dash)}${fill(s.fill, false)}/>`;
        } else if (s.kind === 'image') {
            if (!imageOk(s.src)) continue;
            el = `<image x="${n(s.x)}" y="${n(s.y)}" width="${n(s.w)}" height="${n(s.h)}" href="${esc(s.src)}" preserveAspectRatio="xMidYMid meet"/>`;
            if (lit) parts.push(`<rect x="${n(s.x)}" y="${n(s.y)}" width="${n(s.w)}" height="${n(s.h)}" class="dg-glow"/>`);
            parts.push(attrs.length ? el.replace(/\/>$/, ` ${attrs.join(' ')}/>`) : el);
            continue;
        } else {
            const base = s.bottom ? 'auto' : 'central';
            const style = `${s.italic ? ' font-style="italic"' : ''}${lit ? ' font-weight="bold"' : ''}`;
            const common = `x="${n(s.at[0])}" y="${n(s.at[1])}" font-size="${s.size}" text-anchor="${s.anchor}" dominant-baseline="${base}"${style}`;
            parts.push(
                `<text ${common} class="${lit ? 'dg-label dg-lit' : 'dg-label'}" fill="${col(s.color)}" ${attrs.join(' ')}>${esc(s.text)}</text>`,
            );
            continue;
        }
        if (lit) parts.push(glow(el));
        parts.push(attrs.length ? el.replace(/\/>$/, ` ${attrs.join(' ')}/>`) : el);
    }
    const defs = scene.plot
        ? `<defs><clipPath id="${clip}"><rect x="${scene.plot.x}" y="${scene.plot.y}" width="${n(scene.plot.w)}" height="${n(scene.plot.h)}"/></clipPath></defs>`
        : '';
    return (
        `<svg xmlns="http://www.w3.org/2000/svg" class="diagram-svg" viewBox="0 0 ${n(scene.width)} ${n(scene.height)}" role="img" aria-label="${esc(label)}">` +
        `${defs}${parts.join('')}</svg>`
    );
}
