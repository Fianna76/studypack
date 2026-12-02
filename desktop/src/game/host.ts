/**
 * The host's side of a group game in the desktop app: runs the GameEngine, starts the local network server in the Rust
 * shell (game.rs) through Tauri commands, turns player events into engine calls, and broadcasts the public state.
 * The UI subscribes to changes.
 */
import { DURATIONS as ENGINE_DURATIONS, GameEngine, type GameQuestion } from './engine.ts';

export type HostInfo = { port: number; addresses: string[] };

/** The network side: in the desktop app, the Rust server. Tests pass a fake. */
export interface GameTransport {
    start(page: string, katex: string): Promise<HostInfo>;
    broadcast(state: string): void;
    stop(): void;
    /** Subscribes to player events (JSON strings); resolves to an unsubscribe function. */
    listen(onEvent: (json: string) => void): Promise<() => void>;
}

type TauriGlobal = {
    core: { invoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> };
    event: { listen<T>(name: string, cb: (e: { payload: T }) => void): Promise<() => void> };
};

export function tauriTransport(): GameTransport | null {
    const tauri = (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__;
    if (!tauri?.event) return null;
    return {
        start: (page, katex) => tauri.core.invoke<HostInfo>('game_start', { page, katex }),
        broadcast: (state) => void tauri.core.invoke('game_broadcast', { state }).catch(() => {}),
        stop: () => void tauri.core.invoke('game_stop').catch(() => {}),
        listen: (onEvent) => tauri.event.listen<string>('game-event', (e) => onEvent(e.payload)),
    };
}

/** Opens a URL in the default browser (the desktop app), or a new tab (a browser). */
export function openExternal(url: string) {
    const tauri = (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__;
    if (tauri) void tauri.core.invoke('open_url', { url }).catch(() => {});
    else window.open(url, '_blank', 'noopener');
}

export const DURATIONS = ENGINE_DURATIONS;

export class HostSession {
    readonly engine: GameEngine;
    info: HostInfo | null = null;
    error: string | null = null;
    private transport: GameTransport;
    private unlisten: (() => void) | null = null;
    private listeners = new Set<() => void>();
    private timer = 0;
    private lastBroadcast = 0;

    constructor(transport: GameTransport, title: string, questions: GameQuestion[], durationMs: number) {
        this.transport = transport;
        this.engine = new GameEngine(title, questions, durationMs);
    }

    get joinUrl(): string | null {
        return this.info?.addresses.length ? `http://${this.info.addresses[0]}:${this.info.port}` : null;
    }

    subscribe(fn: () => void): () => void {
        this.listeners.add(fn);
        return () => void this.listeners.delete(fn);
    }

    private changed() {
        for (const fn of this.listeners) fn();
    }

    async open(assets: { page: string; katex: string }) {
        try {
            this.unlisten = await this.transport.listen((json) => this.onEvent(json));
            this.info = await this.transport.start(assets.page, assets.katex);
            if (!this.info.addresses.length) this.error = 'This computer is not on a network. Connect to Wi-Fi (or a phone hotspot) so others can join.';
            this.broadcast();
        } catch (e) {
            this.error = `The game could not start: ${String((e as Error)?.message ?? e)}`;
        }
        this.timer = window.setInterval(() => this.tick(), 200);
        this.changed();
    }

    close() {
        clearInterval(this.timer);
        this.unlisten?.();
        this.transport.stop();
    }

    private onEvent(json: string) {
        let e: { type?: string; id?: string; name?: string; q?: number; choice?: number; action?: string; to?: string; durationMs?: number };
        try {
            e = JSON.parse(json);
        } catch {
            return;
        }
        if (typeof e.id !== 'string') return;
        if (e.type === 'join' && typeof e.name === 'string') this.engine.join(e.id, e.name);
        else if (e.type === 'answer' && typeof e.q === 'number' && typeof e.choice === 'number') {
            if (!this.engine.answer(e.id, e.q, e.choice, Date.now())) return;
        } else if (e.type === 'control' && typeof e.action === 'string') {
            // From the host player's phone; the engine ignores anyone else.
            const arg = e.action === 'transfer' ? (e.to ?? null) : e.action === 'duration' ? (e.durationMs ?? null) : null;
            if (!this.engine.control(e.id, e.action, arg, Date.now())) return;
        } else return;
        this.broadcast();
        this.changed();
    }

    private tick() {
        const now = Date.now();
        if (this.engine.shouldReveal(now)) {
            this.engine.reveal(now);
            this.broadcast();
        } else if (this.engine.shouldAdvance(now)) {
            // The reveal or the leaderboard has been up for 30 s: on to the next step.
            this.engine.next(now);
            this.broadcast();
        } else if (this.engine.phase === 'question' && now - this.lastBroadcast > 2000) {
            // Keeps the time left accurate for players who join or reconnect mid-question.
            this.broadcast();
        }
        this.changed();
    }

    broadcast() {
        this.lastBroadcast = Date.now();
        this.transport.broadcast(JSON.stringify(this.engine.publicState(this.lastBroadcast)));
    }

    setDuration(ms: number) {
        if (!this.engine.setDuration(ms)) return;
        this.broadcast();
        this.changed();
    }

    start() {
        this.engine.start(Date.now());
        this.broadcast();
        this.changed();
    }

    revealNow() {
        this.engine.reveal(Date.now());
        this.broadcast();
        this.changed();
    }

    next() {
        this.engine.next(Date.now());
        this.broadcast();
        this.changed();
    }

    finish() {
        this.engine.finish(Date.now());
        this.broadcast();
        this.changed();
    }

    remove(id: string) {
        this.engine.remove(id);
        this.broadcast();
        this.changed();
    }

    makeHost(id: string) {
        if (!this.engine.transferHost(id)) return;
        this.broadcast();
        this.changed();
    }
}
