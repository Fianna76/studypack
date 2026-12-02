#!/usr/bin/env node
// The relay against a running `wrangler dev` (RELAY=http://127.0.0.1:8787 by default): a host WebSocket, players over
// HTTP, the event stream, room ownership. Plain node 22 (global WebSocket and fetch).
import assert from 'node:assert/strict';

const BASE = process.env.RELAY ?? 'http://127.0.0.1:8787';
const WS = BASE.replace(/^http/, 'ws');
let passed = 0;
const tests = [];
const test = (name, fn) => tests.push([name, fn]);
const code = () => Math.random().toString(36).slice(2, 7).toUpperCase().replace(/[^A-Z0-9]/g, 'X').padEnd(5, 'Q');
const secret = () => crypto.randomUUID().replace(/-/g, '');

function host(room, s = secret()) {
    return new Promise((resolve, reject) => {
        const ws = new WebSocket(`${WS}/room/${room}/host?secret=${s}`);
        const events = [];
        const waiters = [];
        ws.onmessage = (e) => {
            const msg = JSON.parse(e.data);
            const w = waiters.findIndex((x) => x.match(msg));
            if (w >= 0) waiters.splice(w, 1)[0].resolve(msg);
            else events.push(msg);
        };
        ws.onopen = () =>
            resolve({
                ws,
                secret: s,
                send: (state) => ws.send(JSON.stringify({ type: 'state', state })),
                next: (match = () => true) =>
                    new Promise((res, rej) => {
                        const i = events.findIndex(match);
                        if (i >= 0) return res(events.splice(i, 1)[0]);
                        waiters.push({ match, resolve: res });
                        setTimeout(() => rej(new Error('no event')), 5000);
                    }),
            });
        ws.onerror = () => reject(new Error('host could not connect'));
    });
}

async function stream(room) {
    const ctrl = new AbortController();
    const res = await fetch(`${BASE}/r/${room}/api/events`, { signal: ctrl.signal });
    assert.equal(res.headers.get('content-type'), 'text/event-stream');
    const reader = res.body.getReader();
    const dec = new TextDecoder();
    let buf = '';
    return {
        async next() {
            for (;;) {
                const i = buf.indexOf('\n\n');
                if (i >= 0) {
                    const chunk = buf.slice(0, i);
                    buf = buf.slice(i + 2);
                    const data = chunk.split('\n').find((l) => l.startsWith('data: '));
                    if (data) return JSON.parse(data.slice(6));
                    continue;
                }
                const { value, done } = await reader.read();
                if (done) throw new Error('stream ended');
                buf += dec.decode(value, { stream: true });
            }
        },
        close: () => ctrl.abort(),
    };
}

const post = (room, path, body) => fetch(`${BASE}/r/${room}/api/${path}`, { method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'text/plain' } });

test('serves the player page for a room, and the code page at the root', async () => {
    const page = await fetch(`${BASE}/r/ABCDE`);
    assert.equal(page.status, 200);
    assert.ok((await page.text()).includes('Join the game'));
    const lower = await fetch(`${BASE}/r/abcde`, { redirect: 'manual' });
    assert.equal(lower.status, 302, 'lower-case codes redirect to the upper-case room');
    assert.ok((await (await fetch(`${BASE}/`)).text()).includes('Type the room code'));
    assert.ok((await (await fetch(`${BASE}/katex.js`)).text()).length > 100000);
});

test('players join through the host; the host state streams to them', async () => {
    const room = code();
    const h = await host(room);
    const res = await post(room, 'join', { id: null, name: 'Aoife' });
    assert.equal(res.status, 200);
    const { id } = await res.json();
    assert.match(id, /^[0-9a-f]{16}$/);
    assert.deepEqual(await h.next(), { type: 'join', id, name: 'Aoife' });
    h.send({ v: 2, phase: 'lobby', players: [{ id, name: 'Aoife' }] });
    await new Promise((r) => setTimeout(r, 100));
    const s = await stream(room);
    assert.equal((await s.next()).phase, 'lobby', 'a new stream gets the latest state at once');
    h.send({ v: 2, phase: 'question' });
    assert.equal((await s.next()).phase, 'question');
    assert.equal((await post(room, 'answer', { id, q: 0, choice: 2 })).status, 204);
    assert.deepEqual(await h.next(), { type: 'answer', id, q: 0, choice: 2 });
    await post(room, 'control', { id, action: 'transfer', to: '0123456789abcdef' });
    assert.deepEqual(await h.next(), { type: 'control', id, action: 'transfer', to: '0123456789abcdef' });
    await post(room, 'control', { id, action: 'drop table' });
    await post(room, 'answer', { id: 'nope', q: 0, choice: 1 });
    h.send({ v: 2, phase: 'reveal' });
    assert.equal((await s.next()).phase, 'reveal', 'junk never reached the host (the next message is the reveal)');
    s.close();
    h.ws.close();
});

test('a room belongs to the host that opened it', async () => {
    const room = code();
    const h = await host(room, 'a'.repeat(32));
    await assert.rejects(host(room, 'b'.repeat(32)), 'another secret is refused');
    h.ws.close();
    await new Promise((r) => setTimeout(r, 200));
    const again = await host(room, 'a'.repeat(32));
    assert.ok(again, 'the same host can reconnect');
    again.ws.close();
});

test('joining a room with no host says so', async () => {
    const res = await post(code(), 'join', { name: 'X' });
    assert.equal(res.status, 503);
    assert.match((await res.json()).error, /not connected/);
});

test('a stream with no state yet asks the host to resend', async () => {
    const room = code();
    const h = await host(room);
    const s = await stream(room);
    assert.deepEqual(await h.next((m) => m.type === 'resend'), { type: 'resend' });
    h.send({ v: 2, phase: 'lobby' });
    assert.equal((await s.next()).phase, 'lobby');
    s.close();
    h.ws.close();
});

test('pings are answered (keep-alive)', async () => {
    const room = code();
    const h = await host(room);
    h.ws.send('{"type":"ping"}');
    assert.deepEqual(await h.next((m) => m.type === 'pong'), { type: 'pong' });
    h.ws.close();
});

for (const [name, fn] of tests) {
    try {
        await fn();
        passed++;
    } catch (e) {
        console.error(`FAIL ${name}\n${e.stack}`);
        process.exitCode = 1;
    }
}
console.log(`${passed}/${tests.length} relay tests passed`);
process.exit();
