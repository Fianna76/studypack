import { useMemo, useState } from 'preact/hooks';
import type { Diagram } from '../engine/diagram.ts';
import { toSvg } from '../engine/diagram.ts';
import { Dialog, Icon } from './common.tsx';

/** A diagram drawn as inline SVG (colours from the --dg-* CSS variables, so it follows light and dark). */
export function DiagramSvg({ diagram, class: cls, label, width }: { diagram: Diagram; class?: string; label?: string; width?: string }) {
    const html = useMemo(() => toSvg(diagram, label ?? (diagram.alt || diagram.title)), [diagram, label]);
    return <div class={`diagram ${cls ?? ''}`} style={width ? { width } : undefined} dangerouslySetInnerHTML={{ __html: html }} />;
}

/** A question's diagram under its prompt: title, drawing, and a button (or a click) to open it larger. */
export function QuizDiagram({ diagram }: { diagram: Diagram }) {
    const [open, setOpen] = useState(false);
    return (
        <figure class="quiz-diagram">
            <button class="diagram-open" onClick={() => setOpen(true)} title="Open larger" aria-label={`Diagram${diagram.title ? `: ${diagram.title}` : ''}. Open larger`}>
                <DiagramSvg diagram={diagram} />
                <span class="diagram-enlarge" aria-hidden="true">
                    <Icon name="enlarge" size={18} />
                </span>
            </button>
            {diagram.title ? <figcaption class="dim small">{diagram.title}</figcaption> : null}
            {open ? <DiagramDialog diagram={diagram} onClose={() => setOpen(false)} /> : null}
        </figure>
    );
}

const ZOOMS = [1, 1.5, 2, 3, 4];

/** The diagram large, with zoom (buttons, + and − keys, or Ctrl+wheel); Esc or a click outside closes it. */
export function DiagramDialog({ diagram, onClose }: { diagram: Diagram; onClose: () => void }) {
    const [zoom, setZoom] = useState(0);
    const by = (step: number) => setZoom((z) => Math.max(0, Math.min(ZOOMS.length - 1, z + step)));
    return (
        <Dialog
            wide
            title={diagram.title || 'Diagram'}
            onClose={onClose}
            actions={
                <>
                    <button class="icon-btn" onClick={() => by(-1)} disabled={zoom === 0} aria-label="Zoom out" title="Zoom out (−)">
                        <Icon name="minus" />
                    </button>
                    <span class="dim small diagram-zoom">{Math.round(ZOOMS[zoom] * 100)} %</span>
                    <button class="icon-btn" onClick={() => by(1)} disabled={zoom === ZOOMS.length - 1} aria-label="Zoom in" title="Zoom in (+)">
                        <Icon name="plus" />
                    </button>
                    <button class="filled-btn" onClick={onClose} autoFocus>
                        Close
                    </button>
                </>
            }>
            <div
                class="diagram-pan"
                tabIndex={0}
                onKeyDown={(e) => {
                    if (e.key === '+' || e.key === '=') by(1);
                    else if (e.key === '-') by(-1);
                    else return;
                    e.preventDefault();
                }}
                onWheel={(e) => {
                    if (!e.ctrlKey) return;
                    e.preventDefault();
                    by(e.deltaY < 0 ? 1 : -1);
                }}>
                <DiagramSvg diagram={diagram} class="large" width={`${ZOOMS[zoom] * 100}%`} />
            </div>
            {diagram.alt ? <p class="dim small">{diagram.alt}</p> : null}
        </Dialog>
    );
}
