// A reference host for tests: the real game engine behind a Node HTTP + Server-Sent Events server that speaks the same
// protocol as the desktop (Rust) and Android (Kotlin) servers (docs/GROUP_GAME.md), serving the real player page.
import { createServer } from 'node:http';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';

const G = await import(new URL('../src/game/engine.ts', import.meta.url).href);
const playerDir = new URL('../../game/web/player/', import.meta.url);

export async function startHost({ title, questions, durationMs = 20000, port = 0 }) {
    const engine = new G.GameEngine(title, questions, durationMs);
    const clients = new Set();
    let last = '';
    const broadcast = () => {
        last = JSON.stringify(engine.publicState(Date.now()));
        for (const res of clients) res.write(`data: ${last}\n\n`);
    };
    const timer = setInterval(() => {
        const now = Date.now();
        if (engine.shouldReveal(now)) {
            engine.reveal(now);
            broadcast();
        } else if (engine.shouldAdvance(now)) {
            engine.next(now);
            broadcast();
        }
    }, 100);
    const body = (req) =>
        new Promise((resolve) => {
            let s = '';
            req.on('data', (c) => (s += c));
            req.on('end', () => {
                try {
                    resolve(JSON.parse(s));
                } catch {
                    resolve(null);
                }
            });
        });
    const server = createServer(async (req, res) => {
        const url = new URL(req.url, 'http://x');
        if (req.method === 'GET' && (url.pathname === '/' || url.pathname === '/index.html')) {
            res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
            return res.end(readFileSync(new URL('index.html', playerDir)));
        }
        if (req.method === 'GET' && url.pathname === '/katex.js') {
            res.writeHead(200, { 'Content-Type': 'text/javascript' });
            return res.end(readFileSync(new URL('katex.js', playerDir)));
        }
        if (req.method === 'GET' && url.pathname === '/api/events') {
            res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', Connection: 'keep-alive' });
            res.write(`data: ${last || JSON.stringify(engine.publicState(Date.now()))}\n\n`);
            clients.add(res);
            req.on('close', () => clients.delete(res));
            return;
        }
        if (req.method === 'POST' && url.pathname === '/api/join') {
            const b = await body(req);
            if (!b || typeof b.name !== 'string') return void res.writeHead(400).end();
            const id = typeof b.id === 'string' && /^[0-9a-f]{16}$/.test(b.id) ? b.id : randomBytes(8).toString('hex');
            engine.join(id, b.name);
            broadcast();
            res.writeHead(200, { 'Content-Type': 'application/json' });
            return res.end(JSON.stringify({ id }));
        }
        if (req.method === 'POST' && url.pathname === '/api/control') {
            const b = await body(req);
            const arg = b?.action === 'transfer' ? b.to : b?.action === 'duration' ? b.durationMs : null;
            if (b && typeof b.action === 'string' && engine.control(b.id, b.action, arg ?? null, Date.now())) broadcast();
            return void res.writeHead(204).end();
        }
        if (req.method === 'POST' && url.pathname === '/api/answer') {
            const b = await body(req);
            if (b && engine.answer(b.id, b.q, b.choice, Date.now())) broadcast();
            return void res.writeHead(204).end();
        }
        res.writeHead(404).end();
    });
    await new Promise((r) => server.listen(port, '127.0.0.1', r));
    return {
        engine,
        url: `http://127.0.0.1:${server.address().port}/`,
        start: () => (engine.start(Date.now()), broadcast()),
        reveal: () => (engine.reveal(Date.now()), broadcast()),
        next: () => (engine.next(Date.now()), broadcast()),
        disconnectPlayers: () => {
            for (const client of clients) client.end();
            clients.clear();
        },
        close: () => {
            clearInterval(timer);
            for (const c of clients) c.end();
            server.close();
        },
    };
}
