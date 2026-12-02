/**
 * Online rooms through the StudyPack relay (relay/ in the repository): the host's app keeps a WebSocket to
 * <relay>/room/<CODE>/host, sends the game's state and receives player events. Players open <relay>/r/<CODE> in any
 * browser, on any network. This is what makes games work on eduroam and other networks that stop devices reaching
 * each other. Reconnects by itself, with backoff, and re-sends the state when it is back.
 */
import type { GameTransport, HostInfo } from './host.ts';

const ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

/** A room code people can read out and type: 5 letters and digits, no 0/O or 1/I. */
export function newRoomCode(random: () => number = Math.random): string {
    let s = '';
    for (let i = 0; i < 5; i++) s += ALPHABET[Math.floor(random() * ALPHABET.length)];
    return s;
}

export function newSecret(): string {
    const b = new Uint8Array(16);
    crypto.getRandomValues(b);
    return [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
}

/** "https://studypack-relay.x.workers.dev/" → "https://studypack-relay.x.workers.dev"; null if not an http(s) address. */
export function normalizeRelay(raw: string): string | null {
    const t = raw.trim().replace(/\/+$/, '');
    if (!t) return null;
    const withScheme = /^https?:\/\//i.test(t) ? t : `https://${t}`;
    try {
        const u = new URL(withScheme);
        return `${u.protocol}//${u.host}`;
    } catch {
        return null;
    }
}

export type RelayStatus = 'connecting' | 'online' | 'offline';

export class RelayTransport implements GameTransport {
    readonly code: string;
    readonly url: string;
    status: RelayStatus = 'connecting';
    onStatus: (s: RelayStatus) => void = () => {};
    private relay: string;
    private secret: string;
    private ws: WebSocket | null = null;
    private handler: ((json: string) => void) | null = null;
    private last: string | null = null;
    private stopped = false;
    private attempt = 0;
    private ping = 0;
    private WS: typeof WebSocket;

    constructor(relay: string, code = newRoomCode(), secret = newSecret(), WS: typeof WebSocket = WebSocket) {
        this.relay = relay;
        this.code = code;
        this.secret = secret;
        this.url = `${relay}/r/${code}`;
        this.WS = WS;
    }

    async start(): Promise<HostInfo> {
        await this.connect();
        return { port: 0, addresses: [], url: this.url, code: this.code };
    }

    private setStatus(s: RelayStatus) {
        this.status = s;
        this.onStatus(s);
    }

    private connect(): Promise<void> {
        return new Promise((resolve, reject) => {
            const ws = new this.WS(`${this.relay.replace(/^http/, 'ws')}/room/${this.code}/host?secret=${this.secret}`);
            this.ws = ws;
            let opened = false;
            ws.onopen = () => {
                opened = true;
                this.attempt = 0;
                this.setStatus('online');
                if (this.last) ws.send(this.last);
                clearInterval(this.ping);
                this.ping = setInterval(() => ws.readyState === 1 && ws.send('{"type":"ping"}'), 20_000) as unknown as number;
                resolve();
            };
            ws.onmessage = (e) => {
                const text = String(e.data);
                if (text === '{"type":"pong"}') return;
                if (text === '{"type":"resend"}') {
                    if (this.last) ws.send(this.last);
                    return;
                }
                this.handler?.(text);
            };
            ws.onclose = () => {
                clearInterval(this.ping);
                if (this.stopped) return;
                this.setStatus(opened ? 'connecting' : 'offline');
                if (!opened && this.attempt === 0) reject(new Error('The online relay could not be reached.'));
                const delay = Math.min(30_000, 1000 * 2 ** this.attempt++);
                setTimeout(() => !this.stopped && this.connect().catch(() => {}), delay);
            };
            ws.onerror = () => {};
        });
    }

    broadcast(state: string) {
        this.last = `{"type":"state","state":${state}}`;
        if (this.ws?.readyState === 1) this.ws.send(this.last);
    }

    stop() {
        this.stopped = true;
        clearInterval(this.ping);
        this.ws?.close(1000, 'game over');
    }

    async listen(onEvent: (json: string) => void): Promise<() => void> {
        this.handler = onEvent;
        return () => {
            this.handler = null;
        };
    }
}
