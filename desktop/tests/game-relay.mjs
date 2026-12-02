// The desktop app's game server (src-tauri/src/game.rs) in Node, for browser tests of the host screens: serves the
// player page, passes joins and answers to the host, and streams the state the host broadcasts. Same routes as Rust.
import { createServer } from 'node:http';
import { randomBytes } from 'node:crypto';

export async function startRelay(page, katex, onEvent) {
    const clients = new Set();
    let last = '';
    const read = (req) => new Promise((r) => { let s = ''; req.on('data', (c) => (s += c)); req.on('end', () => { try { r(JSON.parse(s)); } catch { r(null); } }); });
    const server = createServer(async (req, res) => {
        const url = new URL(req.url, 'http://x');
        if (req.method === 'GET' && url.pathname === '/') return void res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }).end(page);
        if (req.method === 'GET' && url.pathname === '/katex.js') return void res.writeHead(200, { 'Content-Type': 'text/javascript' }).end(katex);
        if (req.method === 'GET' && url.pathname === '/api/events') {
            res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store' });
            if (last) res.write(`data: ${last}\n\n`);
            clients.add(res);
            req.on('close', () => clients.delete(res));
            return;
        }
        if (req.method === 'POST' && url.pathname === '/api/join') {
            const b = await read(req);
            if (!b || typeof b.name !== 'string') return void res.writeHead(400).end();
            const id = typeof b.id === 'string' && /^[0-9a-f]{16}$/.test(b.id) ? b.id : randomBytes(8).toString('hex');
            onEvent(JSON.stringify({ type: 'join', id, name: b.name }));
            return void res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({ id }));
        }
        if (req.method === 'POST' && url.pathname === '/api/control') {
            const b = await read(req);
            if (b && /^[0-9a-f]{16}$/.test(b.id) && typeof b.action === 'string' && /^[a-z]{1,16}$/.test(b.action)) {
                const e = { type: 'control', id: b.id, action: b.action };
                if (typeof b.to === 'string' && /^[0-9a-f]{16}$/.test(b.to)) e.to = b.to;
                if (Number.isInteger(b.durationMs)) e.durationMs = b.durationMs;
                onEvent(JSON.stringify(e));
            }
            return void res.writeHead(204).end();
        }
        if (req.method === 'POST' && url.pathname === '/api/answer') {
            const b = await read(req);
            if (b && /^[0-9a-f]{16}$/.test(b.id)) onEvent(JSON.stringify({ type: 'answer', id: b.id, q: b.q, choice: b.choice }));
            return void res.writeHead(204).end();
        }
        res.writeHead(404).end();
    });
    await new Promise((r) => server.listen(0, '127.0.0.1', r));
    return {
        port: server.address().port,
        broadcast(state) {
            last = state.replace(/\n/g, ' ');
            for (const c of clients) c.write(`data: ${last}\n\n`);
        },
        stop() {
            for (const c of clients) c.end();
            server.close();
        },
    };
}
