#!/usr/bin/env node
// Online rooms end to end: the built app (dist/) hosts a game with no local server at all (as on eduroam, where
// devices can't reach each other), only through the relay; players join through the relay by room code.
// Needs the relay running: `cd ../relay && npm run dev` (RELAY=http://127.0.0.1:8787 by default).
//   node tests/online-e2e.mjs [screenshot folder]
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { createReadStream, existsSync, mkdirSync, statSync } from 'node:fs';
import { dirname, extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';

const RELAY = process.env.RELAY ?? 'http://127.0.0.1:8787';
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const dist = join(root, 'dist');
const shots = process.argv[2] ?? join(root, 'test-results');
mkdirSync(shots, { recursive: true });
const { chromium } = createRequire(import.meta.url)('playwright');
const MIME = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.pdf': 'application/pdf', '.png': 'image/png' };
const app = createServer((req, res) => {
    let f = normalize(join(dist, decodeURIComponent(new URL(req.url, 'http://x').pathname)));
    if (existsSync(f) && statSync(f).isDirectory()) f = join(f, 'index.html');
    if (!f.startsWith(dist) || !existsSync(f)) return void res.writeHead(404).end();
    res.writeHead(200, { 'Content-Type': MIME[extname(f)] ?? 'application/octet-stream' });
    createReadStream(f).pipe(res);
});
await new Promise((r) => app.listen(0, '127.0.0.1', r));
const results = [];
const ok = (c, m) => (results.push(!!c), console.log(`${c ? 'ok  ' : 'FAIL'} ${m}`));
const errors = [];
const browser = await chromium.launch();
try {
    if (!(await fetch(`${RELAY}/health`).then((r) => r.ok).catch(() => false))) throw new Error(`no relay at ${RELAY}`);
    const host = await (await browser.newContext({ viewport: { width: 1280, height: 800 } })).newPage();
    host.setDefaultTimeout(15000);
    host.on('pageerror', (e) => errors.push(`host: ${e.message}`));
    await host.goto(`http://127.0.0.1:${app.address().port}/`);
    await host.getByRole('button', { name: 'Load sample pack' }).click();
    await host.getByRole('button', { name: 'OK' }).click();
    await host.locator('.module-card').click();
    await host.getByText('Question packs').waitFor();
    await host.keyboard.press('q');
    await host.getByRole('button', { name: 'Play together' }).click();
    // No local server here (a browser, not the app) and no relay yet: the lobby asks for one.
    await host.getByText('Online relay address').waitFor();
    await host.getByLabel(/Online relay address/).fill(RELAY);
    await host.getByRole('button', { name: 'Save' }).click();
    await host.keyboard.press('Escape');
    await host.getByText('New quiz').waitFor();
    await host.getByRole('button', { name: 'Play together' }).click();
    await host.locator('.room-code').waitFor();
    const code = (await host.locator('.room-code').innerText()).trim();
    ok(/^[A-HJ-NP-Z2-9]{5}$/.test(code), `the lobby shows an online room code (${code})`);
    ok((await host.locator('svg.qr path').count()) === 1, 'and a QR code of the room link');
    await host.screenshot({ path: join(shots, 'online-01-lobby.png') });

    // Players: one by the code page, one by the link.
    const phone = async (name, how) => {
        const p = await (await browser.newContext({ viewport: { width: 390, height: 780 }, isMobile: true })).newPage();
        p.setDefaultTimeout(15000);
        p.on('pageerror', (e) => errors.push(`${name}: ${e.message}`));
        if (how === 'code') {
            await p.goto(`${RELAY}/`);
            await p.getByPlaceholder('CODE').fill(code.toLowerCase());
            await p.getByRole('button', { name: 'Join' }).click();
        } else {
            await p.goto(`${RELAY}/r/${code}`);
        }
        await p.getByPlaceholder('Your name').fill(name);
        await p.getByRole('button', { name: 'Join' }).click();
        await p.locator('.pill').first().waitFor();
        return p;
    };
    const aoife = await phone('Aoife', 'code');
    const ben = await phone('Ben', 'link');
    await host.getByText('2 players').waitFor();
    ok(true, 'two players joined through the relay (by code and by link)');
    ok((await aoife.locator('.hostbar').count()) === 1, 'the first to join is the host, online too');
    await aoife.getByRole('button', { name: '10 s' }).click();
    await aoife.getByRole('button', { name: 'Start game' }).click();
    await ben.locator('.opt').first().waitFor();
    ok(true, "the host started from their phone; it reached the app through the relay and back to Ben's phone");
    await host.screenshot({ path: join(shots, 'online-02-question.png') });
    await aoife.locator('.opt0').click();
    await ben.locator('.opt1').click();
    await host.locator('.tile.is-right').waitFor();
    await aoife.locator('.banner').waitFor();
    ok(true, 'answers went through the relay; everyone got the reveal');
    await ben.screenshot({ path: join(shots, 'online-03-phone-reveal.png') });
    await aoife.getByRole('button', { name: 'Leaderboard' }).click();
    await ben.getByRole('heading', { name: 'Leaderboard' }).waitFor();
    ok(true, 'host controls keep working online');
    // A player reloads: the relay replays the latest state.
    await ben.reload();
    await ben.getByRole('heading', { name: 'Leaderboard' }).waitFor();
    ok(true, 'a reloaded phone gets the game back from the relay');
    await host.getByRole('button', { name: 'End game' }).click();
    await host.getByRole('dialog').getByRole('button', { name: 'End game' }).click();
    await ben.locator('details.review').first().waitFor();
    ok(true, 'the end and the review reach the phones online');
} catch (e) {
    ok(false, `ERROR ${e.message}`);
}
ok(errors.length === 0, `no page errors${errors.length ? ': ' + errors.join(' | ') : ''}`);
await browser.close();
app.close();
const failed = results.filter((r) => !r).length;
console.log(`${results.length - failed}/${results.length} online room checks passed`);
process.exitCode = failed ? 1 : 0;
