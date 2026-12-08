#!/usr/bin/env node
// The host screens of a group game, in the built app (dist/), with players joining from other browser pages. The
// desktop app's Rust server is stood in for by tests/game-relay.mjs (the same routes), reached through a fake
// window.__TAURI__. Run `npm run build` first.   node tests/game-host-e2e.mjs [screenshot folder]
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { createReadStream, existsSync, mkdirSync, statSync } from 'node:fs';
import { dirname, extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startRelay } from './game-relay.mjs';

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
let relay = null;
try {
    const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 } });
    const host = await ctx.newPage();
    host.setDefaultTimeout(15000);
    host.on('pageerror', (e) => errors.push(`host: ${e.message}`));
    await host.exposeBinding('__bridge', async (_src, cmd, args) => {
        if (cmd === 'game_start') {
            relay = await startRelay(args.page, args.katex, (json) => void host.evaluate((j) => window.__gameCb?.({ payload: j }), json));
            return { port: relay.port, addresses: ['127.0.0.1'] };
        }
        if (cmd === 'game_broadcast') return relay?.broadcast(args.state);
        if (cmd === 'game_stop') return relay?.stop();
        if (cmd === 'device_name') return 'test-host';
        throw new Error(`unexpected command ${cmd}`);
    });
    await host.addInitScript(() => {
        window.__TAURI__ = {
            core: { invoke: (cmd, args) => window.__bridge(cmd, args ?? {}) },
            event: { listen: async (_name, cb) => ((window.__gameCb = cb), () => {}) },
        };
    });
    await host.goto(`http://127.0.0.1:${app.address().port}/`);
    await host.getByRole('button', { name: 'Load sample pack' }).click();
    await host.getByRole('button', { name: 'OK' }).click();
    await host.locator('.module-card').click();
    await host.getByText('Question packs').waitFor();
    await host.keyboard.press('q');
    await host.getByRole('button', { name: 'Play together' }).click();
    await host.locator('.join-url').waitFor();
    const url = 'http://' + (await host.locator('.join-url').innerText());
    ok((await host.locator('svg.qr path').count()) === 1, `lobby shows the QR code and ${url}`);

    const players = [];
    for (const name of ['Aoife', 'Ben']) {
        const p = await (await browser.newContext({ viewport: { width: 390, height: 780 }, isMobile: true, hasTouch: true })).newPage();
        p.setDefaultTimeout(15000);
        p.on('pageerror', (e) => errors.push(`${name}: ${e.message}`));
        await p.goto(url);
        await p.getByPlaceholder('Your name').fill(name);
        await p.getByRole('button', { name: 'Join' }).click();
        await p.locator('.pill').first().waitFor();
        players.push(p);
    }
    await host.getByText('2 players').waitFor();
    ok((await host.locator('.player-chip').count()) === 2, 'both players appear in the lobby');
    ok((await host.locator('.player-chip.is-host').innerText()).includes('Aoife'), 'the first to join is marked as the host');
    await host.getByRole('button', { name: '10 s' }).click();
    await host.screenshot({ path: join(shots, 'host-01-lobby.png') });

    await host.getByRole('button', { name: 'Start game' }).click();
    await host.locator('.game-prompt').waitFor();
    await players[0].locator('.opt').first().waitFor();
    await host.screenshot({ path: join(shots, 'host-02-question.png') });
    // Each player taps the option the host shows in the same position.
    const prompt = await host.locator('.game-prompt').innerText();
    ok(prompt.length > 5 && (await players[0].locator('.prompt').innerText()).trim() === prompt.trim(), 'players see the same question');
    await players[0].locator('.opt0').click();
    await host.getByText(/1\s*of 2 answered/).waitFor();
    ok(true, 'the host sees who has answered');
    await players[1].locator('.opt1').click();
    await host.locator('.tile.is-right').waitFor();
    ok(true, 'everyone answered: the host reveals by itself');
    const counts = await host.locator('.votes').allInnerTexts();
    ok(counts.map(Number).reduce((a, b) => a + b, 0) === 2, `vote counts shown (${counts.join(', ')})`);
    await host.screenshot({ path: join(shots, 'host-03-reveal.png') });
    await players[0].locator('.banner').waitFor();

    await host.keyboard.press('Enter');
    await host.getByRole('heading', { name: 'Leaderboard' }).waitFor();
    await host.screenshot({ path: join(shots, 'host-04-leaderboard.png') });
    await host.keyboard.press('Enter');
    await host.locator('.countdown').waitFor();
    // Nobody answers question 2: it ends when the time is up (10 s).
    await host.locator('.tile.is-right').waitFor({ timeout: 14000 });
    ok(true, 'the question closes when the time runs out');
    await host.getByRole('button', { name: 'End game' }).click();
    await host.getByRole('dialog').getByRole('button', { name: 'End game' }).click();
    await host.getByRole('heading', { name: 'Final results' }).waitFor();
    await players[1].locator('.rank').first().waitFor();
    ok((await host.locator('.podium .step').count()) === 3, 'the podium shows');
    ok((await host.locator('details.game-review').count()) === 2, 'both questions played are listed for review');
    await host.locator('details.game-review summary').first().click();
    ok((await host.locator('details.game-review').first().locator('.tile.is-right').count()) === 1 && /why/i.test(await host.locator('details.game-review').first().innerText()), 'a reviewed question shows its right answer and explanation');
    await host.screenshot({ path: join(shots, 'host-05-podium.png') });
    await players[0].screenshot({ path: join(shots, 'host-06-player-end.png') });
    // Another quiz in the same game: everyone stays in, and its lobby opens on their screens.
    await host.getByRole('button', { name: 'Play another quiz' }).click();
    await host.getByText('Pick the next quiz for this game').waitFor();
    await host.locator('.pick-row').first().click();
    await host.getByRole('button', { name: 'Use in the lobby' }).waitFor();
    await host.locator('.count-slider').fill('3');
    await host.getByRole('button', { name: 'Use in the lobby' }).click();
    await host.getByRole('button', { name: 'Start game' }).waitFor();
    ok((await host.locator('.player-chip').count()) === 2, 'the next quiz opens in the same lobby, with both players still in');
    await players[1].getByText("You're in!").waitFor();
    await players[0].getByRole('button', { name: 'Start game' }).waitFor();
    ok(/3 questions/.test(await host.locator('.game-main').innerText()), 'the lobby has the next quiz (3 questions)');
    await host.screenshot({ path: join(shots, 'host-07-next-lobby.png') });
    // Someone joins from the desktop app: the game opens inside it, and Leave takes them out and back to the library.
    const desk = await (await browser.newContext({ viewport: { width: 1100, height: 760 } })).newPage();
    desk.setDefaultTimeout(15000);
    desk.on('pageerror', (e) => errors.push(`desk: ${e.message}`));
    await desk.goto(`http://127.0.0.1:${app.address().port}/`);
    await desk.getByRole('button', { name: 'Join a game' }).click();
    await desk.getByLabel('Room code or address').fill(url.replace('http://', ''));
    await desk.getByRole('button', { name: 'Join', exact: true }).click();
    const frame = desk.frameLocator('iframe.player-frame');
    await frame.getByPlaceholder('Your name').fill('Cara');
    await frame.getByRole('button', { name: 'Join' }).click();
    await host.waitForFunction(() => document.querySelectorAll('.player-chip').length === 3);
    ok(true, 'a player joins from inside the desktop app');
    await desk.screenshot({ path: join(shots, 'host-08-joined-in-app.png') });
    await desk.getByRole('button', { name: 'Leave' }).click();
    await desk.getByRole('dialog').getByRole('button', { name: 'Leave' }).click();
    await desk.getByRole('button', { name: 'Join a game' }).waitFor();
    await host.waitForFunction(() => document.querySelectorAll('.player-chip').length === 2);
    ok(true, 'Leave in the app takes the player out of the game and back to the library');
    // A player leaves (as the app's Leave does): the host's lobby drops them.
    await players[1].evaluate(() => window.studypackLeave());
    await host.waitForFunction(() => document.querySelectorAll('.player-chip').length === 1);
    ok(true, 'a player who leaves is taken out of the lobby');
    await host.getByRole('button', { name: 'Back' }).click();
    await host.getByText('New quiz').waitFor();
    ok(true, 'Back from the lobby returns to the quiz setup');
} catch (e) {
    ok(false, `ERROR ${e.message}`);
}
ok(errors.length === 0, `no page errors${errors.length ? ': ' + errors.join(' | ') : ''}`);
await browser.close();
relay?.stop();
app.close();
const failed = results.filter((r) => !r).length;
console.log(`${results.length - failed}/${results.length} host screen checks passed`);
process.exitCode = failed ? 1 : 0;
