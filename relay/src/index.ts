/**
 * StudyPack relay: online rooms for the group game ("Play together"), so a game works when the host and players are
 * on networks that stop devices reaching each other (eduroam, most campus and office Wi-Fi), or on different networks
 * altogether. Everyone connects out over HTTPS (port 443):
 *
 * - The host's app opens a WebSocket to /room/<CODE>/host?secret=<S>. The first connection to a code claims the room
 *   with its secret; only that secret can host it afterwards (reconnects included). Over it, the host sends the game's
 *   public state ({"type":"state","state":{…}}) and receives player events, the same JSON the apps' local servers pass
 *   on ({"type":"join"|"answer"|"control", …}), plus {"type":"resend"} when the relay needs the state again.
 * - Players open /r/<CODE> in any browser: the same player page as on a local network, with the same API under
 *   /r/<CODE>/api (join, answer, control, and the Server-Sent Events stream of the state).
 *
 * The relay runs no game logic and stores almost nothing: the room's host secret, and in memory the latest state.
 * A room is forgotten a day after it was last used. See docs/GROUP_GAME.md.
 */
import { DurableObject } from 'cloudflare:workers';

export interface Env {
    ROOMS: DurableObjectNamespace<GameRoom>;
    ASSETS: Fetcher;
}

const CODE = /^[A-Z0-9]{4,8}$/;
const ID = /^[0-9a-f]{16}$/;
const MAX_BODY = 4096;
const IDLE_MS = 24 * 60 * 60 * 1000;
const CORS = { 'Access-Control-Allow-Origin': '*' };

export default {
    async fetch(request: Request, env: Env): Promise<Response> {
        const url = new URL(request.url);
        // /room/<CODE>/host (the host's app) and /r/<CODE>[/api/…] (players).
        const host = /^\/room\/([A-Za-z0-9]{4,8})\/host$/.exec(url.pathname);
        const room = /^\/r\/([A-Za-z0-9]{4,8})(\/.*)?$/.exec(url.pathname);
        const code = (host?.[1] ?? room?.[1])?.toUpperCase();
        if (!code || !CODE.test(code)) {
            if (url.pathname === '/health') return Response.json({ ok: true, service: 'studypack-relay' }, { headers: CORS });
            return env.ASSETS.fetch(request);
        }
        const rest = room?.[2] ?? '';
        if (room && (rest === '' || rest === '/')) {
            // The player page; it finds its API under /r/<CODE>/api from its own address.
            if (rest === '' && room[1] !== code) return Response.redirect(`${url.origin}/r/${code}`, 302);
            const page = await env.ASSETS.fetch(new Request(`${url.origin}/player.html`));
            return new Response(page.body, { headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' } });
        }
        const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
        return stub.fetch(new Request(`https://room/${host ? 'host' : rest.replace(/^\/api\//, 'api/')}${url.search}`, request));
    },
};

export class GameRoom extends DurableObject<Env> {
    /** Players' event streams. */
    private streams = new Set<WritableStreamDefaultWriter<Uint8Array>>();
    /** The latest public state from the host (JSON), for players who connect later. */
    private last = '';
    private encoder = new TextEncoder();

    constructor(ctx: DurableObjectState, env: Env) {
        super(ctx, env);
        // The host's app pings to keep its connection open; answered without waking the object.
        ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('{"type":"ping"}', '{"type":"pong"}'));
    }

    async fetch(request: Request): Promise<Response> {
        const path = new URL(request.url).pathname.slice(1);
        await this.ctx.storage.setAlarm(Date.now() + IDLE_MS);
        if (path === 'host') return this.connectHost(request);
        if (request.method === 'OPTIONS') return new Response(null, { headers: { ...CORS, 'Access-Control-Allow-Methods': 'GET, POST', 'Access-Control-Allow-Headers': 'Content-Type' } });
        if (request.method === 'GET' && path === 'api/events') return this.events();
        if (request.method === 'POST' && (path === 'api/join' || path === 'api/answer' || path === 'api/control')) {
            const text = await request.text();
            if (text.length > MAX_BODY) return new Response('too large', { status: 413, headers: CORS });
            let body: Record<string, unknown>;
            try {
                body = JSON.parse(text);
            } catch {
                return new Response('bad json', { status: 400, headers: CORS });
            }
            if (!body || typeof body !== 'object') return new Response('bad json', { status: 400, headers: CORS });
            return this.playerEvent(path.slice(4), body);
        }
        return new Response('not found', { status: 404, headers: CORS });
    }

    private hosts(): WebSocket[] {
        return this.ctx.getWebSockets('host');
    }

    private toHost(event: unknown): boolean {
        const hosts = this.hosts();
        for (const ws of hosts) {
            try {
                ws.send(JSON.stringify(event));
            } catch {}
        }
        return hosts.length > 0;
    }

    private async connectHost(request: Request): Promise<Response> {
        if (request.headers.get('Upgrade') !== 'websocket') return new Response('expected a WebSocket', { status: 426 });
        const secret = new URL(request.url).searchParams.get('secret') ?? '';
        if (!/^[A-Za-z0-9_-]{16,64}$/.test(secret)) return new Response('bad secret', { status: 400 });
        const owner = await this.ctx.storage.get<string>('secret');
        if (owner && owner !== secret) return new Response('this room belongs to another host', { status: 403 });
        if (!owner) await this.ctx.storage.put('secret', secret);
        // One host connection: a reconnect replaces the old one.
        for (const old of this.hosts()) old.close(1000, 'replaced');
        const pair = new WebSocketPair();
        this.ctx.acceptWebSocket(pair[1], ['host']);
        return new Response(null, { status: 101, webSocket: pair[0] });
    }

    async webSocketMessage(_ws: WebSocket, message: string | ArrayBuffer) {
        if (typeof message !== 'string' || message.length > 512 * 1024) return;
        let msg: { type?: string; state?: unknown };
        try {
            msg = JSON.parse(message);
        } catch {
            return;
        }
        if (msg.type === 'state' && msg.state && typeof msg.state === 'object') {
            this.last = JSON.stringify(msg.state);
            this.send(`data: ${this.last}\n\n`);
        }
    }

    async webSocketClose(ws: WebSocket, code: number) {
        try {
            ws.close(code === 1005 ? 1000 : code, 'closed');
        } catch {}
    }

    private send(text: string) {
        const bytes = this.encoder.encode(text);
        for (const w of this.streams) {
            w.write(bytes).catch(() => this.streams.delete(w));
        }
    }

    private events(): Response {
        const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
        const writer = writable.getWriter();
        this.streams.add(writer);
        void writer.write(this.encoder.encode('retry: 2000\n\n'));
        if (this.last) void writer.write(this.encoder.encode(`data: ${this.last}\n\n`));
        // After the room slept, the state is gone from memory: ask the host for it again.
        else this.toHost({ type: 'resend' });
        return new Response(readable, {
            headers: { ...CORS, 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', 'X-Accel-Buffering': 'no' },
        });
    }

    private playerEvent(kind: string, b: Record<string, unknown>): Response {
        if (!this.hosts().length) return Response.json({ error: 'The host is not connected.' }, { status: 503, headers: CORS });
        if (kind === 'join') {
            if (typeof b.name !== 'string') return new Response('name missing', { status: 400, headers: CORS });
            const id = typeof b.id === 'string' && ID.test(b.id) ? b.id : newId();
            this.toHost({ type: 'join', id, name: b.name.slice(0, 64) });
            return Response.json({ id }, { headers: CORS });
        }
        if (typeof b.id !== 'string' || !ID.test(b.id)) return new Response(null, { status: 204, headers: CORS });
        if (kind === 'answer' && Number.isInteger(b.q) && Number.isInteger(b.choice)) {
            this.toHost({ type: 'answer', id: b.id, q: b.q, choice: b.choice });
        } else if (kind === 'control' && typeof b.action === 'string' && /^[a-z]{1,16}$/.test(b.action)) {
            const e: Record<string, unknown> = { type: 'control', id: b.id, action: b.action };
            if (typeof b.to === 'string' && ID.test(b.to)) e.to = b.to;
            if (Number.isInteger(b.durationMs)) e.durationMs = b.durationMs;
            this.toHost(e);
        }
        return new Response(null, { status: 204, headers: CORS });
    }

    /** A day after the room was last used, it is forgotten. */
    async alarm() {
        if (this.hosts().length || this.streams.size) {
            await this.ctx.storage.setAlarm(Date.now() + IDLE_MS);
            return;
        }
        await this.ctx.storage.deleteAll();
    }
}

function newId(): string {
    const b = new Uint8Array(8);
    crypto.getRandomValues(b);
    return [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
}
