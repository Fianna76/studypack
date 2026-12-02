#!/usr/bin/env node
// Three phones play a group game against the reference host (tests/game-host.mjs) with the real player page.
//   node tests/game-e2e.mjs [screenshot folder]
import { createRequire } from 'node:module';
import { mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { startHost } from './game-host.mjs';

const shots = process.argv[2] ?? new URL('../test-results', import.meta.url).pathname;
mkdirSync(shots, { recursive: true });
const { chromium } = createRequire(import.meta.url)('playwright');
const fixture = JSON.parse(readFileSync(new URL('../../game/fixtures/scenario.json', import.meta.url), 'utf8'));
const host = await startHost({ title: 'Circuit basics', questions: fixture.questions, durationMs: 15000 });
const results = [];
const ok = (c, m) => (results.push(!!c), console.log(`${c ? 'ok  ' : 'FAIL'} ${m}`));
const browser = await chromium.launch();
const errors = [];
const phone = async (name, scheme = 'light') => {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 780 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, colorScheme: scheme });
    const page = await ctx.newPage();
    page.setDefaultTimeout(15000);
    page.on('pageerror', (e) => errors.push(`${name}: ${e.message}`));
    await page.goto(host.url);
    await page.getByPlaceholder('Your name').fill(name);
    await page.getByRole('button', { name: 'Join' }).click();
    await page.getByText("You're in!").waitFor();
    return page;
};
try {
    const aoife = await phone('Aoife');
    const ben = await phone('Ben', 'dark');
    const cara = await phone('Cara');
    await cara.getByText('3 players').waitFor();
    ok(host.engine.playerCount === 3, 'three players joined');
    await aoife.screenshot({ path: join(shots, 'game-01-lobby.png') });

    host.start();
    await aoife.locator('.opt').first().waitFor();
    ok((await aoife.locator('math').count()) > 0, 'the question shows its formula with KaTeX');
    await aoife.screenshot({ path: join(shots, 'game-02-question.png') });
    // Question 1: right answer is option 1 (×4). Aoife and Ben right, Cara wrong.
    await aoife.locator('.opt1').click();
    await aoife.getByText(/Locked in!/).waitFor();
    await aoife.screenshot({ path: join(shots, 'game-03-locked.png') });
    await ben.locator('.opt1').click();
    await cara.locator('.opt3').click();
    // Everyone answered: the host reveals by itself.
    await aoife.locator('.banner.right').waitFor();
    ok(true, 'everyone answered, so the question was revealed');
    ok((await cara.locator('.banner.wrong').count()) === 1, 'a wrong answer shows as wrong');
    const revealText = await aoife.locator('main').innerText();
    ok(/The group chose B: right!/.test(revealText), 'the group choice is shown');
    await aoife.screenshot({ path: join(shots, 'game-04-reveal-right.png') });
    await cara.screenshot({ path: join(shots, 'game-05-reveal-wrong.png') });
    await ben.screenshot({ path: join(shots, 'game-06-reveal-dark.png') });

    host.next();
    await ben.getByText('Leaderboard').waitFor();
    ok((await cara.locator('.rank.me').innerText()).startsWith('3rd'), "Cara is 3rd on the leaderboard");
    await aoife.screenshot({ path: join(shots, 'game-07-leaderboard.png') });

    // Question 2: nobody answers, time runs out.
    host.next();
    await cara.locator('.opt').first().waitFor();
    host.reveal();
    await cara.locator('.banner.none').waitFor();
    ok(true, "no answer shows Time's up");

    // A player reloads mid-game and keeps their place.
    await ben.reload();
    await ben.locator('.banner').waitFor();
    ok(host.engine.playerCount === 3, 'reloading keeps the same player');

    host.next();
    host.next();
    await aoife.locator('.opt0').click();
    host.reveal();
    host.next();
    await aoife.getByText('🏆 You won!').waitFor();
    ok(true, 'the game ends with the winner');
    await aoife.screenshot({ path: join(shots, 'game-08-end.png') });
} catch (e) {
    ok(false, `ERROR ${e.message}`);
}
ok(errors.length === 0, `no page errors${errors.length ? ': ' + errors.join(' | ') : ''}`);
await browser.close();
host.close();
const failed = results.filter((r) => !r).length;
console.log(`${results.length - failed}/${results.length} group game checks passed`);
process.exitCode = failed ? 1 : 0;
