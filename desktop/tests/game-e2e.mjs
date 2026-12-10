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
    // In the lobby: the player list (the host sees their controls instead of "You're in!").
    await page.locator('.pill').first().waitFor();
    return page;
};
try {
    const aoife = await phone('Aoife');
    const ben = await phone('Ben', 'dark');
    const cara = await phone('Cara');
    await cara.getByText('3 players').waitFor();
    ok(host.engine.playerCount === 3, 'three players joined');
    ok((await aoife.locator('.hostbar').count()) === 1 && (await aoife.getByText("You're the host").count()) === 1, 'the first to join (Aoife) is the host');
    ok((await ben.getByText('Waiting for 👑 Aoife to start').count()) === 1, 'the others see who the host is');
    await aoife.screenshot({ path: join(shots, 'game-01-host-lobby.png') });
    await ben.screenshot({ path: join(shots, 'game-01b-lobby.png') });

    // The host sets the time and starts from their phone.
    await aoife.getByRole('button', { name: '10 s' }).click();
    await aoife.locator('.hostbar button.on', { hasText: '10 s' }).waitFor();
    ok(host.engine.durationMs === 10000, 'the host set 10 s per question');
    await aoife.getByRole('button', { name: 'Start game' }).click();
    await aoife.locator('.opt').first().waitFor();
    ok(host.engine.phase === 'question', 'the host started the game from their phone');
    ok((await aoife.locator('math').count()) > 0, 'the question shows its formula with KaTeX');
    ok((await ben.getByRole('button', { name: 'Reveal now' }).count()) === 0, 'only the host has controls');
    await aoife.screenshot({ path: join(shots, 'game-02-question-host.png') });
    // Question 1: right answer is option 1 (×4). Aoife and Ben right, Cara wrong.
    await aoife.locator('.opt1').click();
    await aoife.getByText(/Locked in!/).waitFor();
    const attempts = [];
    await ben.route('**/api/answer', (route) => {
        attempts.push(route.request().postDataJSON());
        if (attempts.length === 1 || attempts.length === 3) return route.fulfill({ status: 503 });
        if (attempts.length === 2) return route.fulfill({ status: 204 });
        return route.continue();
    });
    const unconfirmedResponse = ben.waitForResponse((response) => response.url().endsWith('/api/answer') && response.status() === 204);
    await ben.locator('.opt1').click();
    await unconfirmedResponse;
    const waiting = ben.locator('.opt1.mine.pending');
    await waiting.waitFor();
    ok((await ben.locator('.opt:disabled').count()) === 4, 'the player cannot switch choices while an answer is being retried');
    const outline = (button) => {
        const { outlineWidth, outlineColor } = getComputedStyle(button);
        return { width: outlineWidth, color: outlineColor };
    };
    const pendingOutline = await waiting.evaluate(outline);
    await ben.getByText(/Locked in!/).waitFor();
    await waiting.waitFor({ state: 'hidden' });
    const confirmedOutline = await ben.locator('.opt1.mine').evaluate(outline);
    ok(pendingOutline.width === confirmedOutline.width && pendingOutline.color !== confirmedOutline.color, 'confirmation changes the outline color at the same width');
    ok(attempts.length === 4 && attempts.every((a) => a.id === attempts[0].id && a.q === 0 && a.choice === 1), 'the phone sends the original answer and retries it up to three times');
    ok((await ben.locator('.opt1.mine').count()) === 1 && host.engine.answeredCount() === 2, 'the selected answer stays highlighted and counts once');
    await cara.locator('.opt3').click();
    await aoife.locator('.banner.right').waitFor();
    ok(true, 'everyone answered, so the question was revealed');
    ok((await cara.locator('.banner.wrong').count()) === 1, 'a wrong answer shows as wrong');
    ok(/The group chose B: right!/.test(await aoife.locator('main').innerText()), 'the group choice is shown');
    await cara.locator('#nextin').filter({ hasText: /Leaderboard in \d+ s/ }).waitFor();
    ok(true, 'everyone sees when the game moves on');
    await aoife.screenshot({ path: join(shots, 'game-03-reveal-host.png') });
    await cara.screenshot({ path: join(shots, 'game-04-reveal-wrong.png') });

    // The host holds the reveal for discussion, then lets it run on.
    await aoife.locator('.hostbar').getByRole('button', { name: 'Hold for discussion' }).click();
    await cara.getByText('Held for discussion').waitFor();
    ok(host.engine.held && host.engine.nextInMs(Date.now()) === 0, 'the host holds the reveal and everyone sees it');
    await aoife.locator('.hostbar').getByRole('button', { name: 'Let it run on' }).click();
    await cara.locator('#nextin').filter({ hasText: /Leaderboard in \d+ s/ }).waitFor();
    ok(!host.engine.held, 'the reveal runs on again');

    // Aoife hands the host role to Ben.
    await aoife.getByRole('button', { name: 'Hand over host' }).click();
    await aoife.screenshot({ path: join(shots, 'game-05-hand-over.png') });
    await aoife.locator('.hostbar').getByRole('button', { name: 'Ben' }).click();
    await ben.getByText("You're the host").waitFor();
    ok(host.engine.hostId === host.engine.leaderboard().find((p) => p.name === 'Ben').id, 'Ben is now the host');
    await aoife.locator('.hostbar').waitFor({ state: 'detached', timeout: 5000 }).catch(() => {});
    ok((await aoife.locator('.hostbar').count()) === 0, 'Aoife lost the controls');

    // A reload keeps Ben's place and role.
    await ben.reload();
    await ben.getByText("You're the host").waitFor();
    ok(host.engine.playerCount === 3, 'reloading keeps the same player and the host role');

    await ben.getByRole('button', { name: 'Leaderboard' }).click();
    await cara.getByRole('heading', { name: 'Leaderboard' }).waitFor();
    ok((await cara.locator('.rank.me').innerText()).startsWith('3rd'), 'Cara is 3rd on the leaderboard');
    await ben.screenshot({ path: join(shots, 'game-06-leaderboard-host.png') });
    await ben.getByRole('button', { name: 'Next question' }).click();
    await cara.locator('.opt').first().waitFor();
    await aoife.locator('.opt0').click();
    await aoife.getByText(/Locked in!/).waitFor();
    // Question 2: the host receives neither Cara's first send nor any of her three retries.
    let failedAttempts = 0;
    await cara.route('**/api/answer', (route) => {
        failedAttempts++;
        return route.abort('failed');
    });
    const lastFailure = cara.waitForEvent('requestfailed', {
        predicate: (request) => request.url().endsWith('/api/answer') && failedAttempts === 4,
    });
    await cara.locator('.opt0').click();
    await lastFailure;
    await cara.locator('.opt0.mine.pending').waitFor();
    ok(host.engine.answeredCount() === 1 && (await cara.getByText(/Locked in!/).count()) === 0, 'the choice stays muted until the host sends fresh state');
    host.disconnectPlayers();
    await Promise.all([cara.locator('#lost').waitFor(), aoife.locator('#lost').waitFor()]);
    await cara.unroute('**/api/answer');
    await Promise.all([cara.locator('#lost').waitFor({ state: 'hidden' }), aoife.locator('#lost').waitFor({ state: 'hidden' })]);
    ok((await aoife.locator('.opt0.mine:disabled').count()) === 1, 'a recorded answer stays locked when the player reconnects');
    await cara.locator('.opt1:enabled').waitFor();
    ok((await cara.locator('.opt.mine.pending').count()) === 0, 'fresh state clears the selection when all retries failed and the host has no vote');
    await cara.locator('.opt1').click();
    await cara.getByText(/Locked in!/).waitFor();
    ok(host.engine.answeredCount() === 2, 'the player can submit a new answer after the failed selection clears');
    await ben.getByRole('button', { name: 'Reveal now' }).click();
    await ben.locator('.banner.none').waitFor();
    await cara.getByText('You chose B', { exact: true }).waitFor();
    ok(true, "the host revealed early; no answer shows Time's up");

    // Nobody presses Next: the reveal moves on by itself after 30 s.
    const t0 = Date.now();
    await cara.getByRole('heading', { name: 'Leaderboard' }).waitFor({ timeout: 35000 });
    const waited = (Date.now() - t0) / 1000;
    ok(waited > 25 && waited < 33, `the reveal moved on by itself after 30 s (${waited.toFixed(1)} s)`);

    await ben.getByRole('button', { name: 'Next question' }).click();
    await cara.locator('.opt').first().waitFor();
    ok(failedAttempts === 4 && (await cara.locator('.opt:enabled').count()) === 4, 'retries stop and the next question accepts a new choice');
    await aoife.locator('.opt0').click();
    await ben.getByRole('button', { name: 'Reveal now' }).click();
    await ben.getByRole('button', { name: 'Final results' }).click();
    await aoife.getByText('🏆 You won!').waitFor();
    ok(true, 'the game ends with the winner');
    ok((await aoife.locator('details.review').count()) === 3, 'every question is listed for review at the end');
    await aoife.locator('details.review summary').first().click();
    const first = aoife.locator('details.review').first();
    ok((await first.locator('.ropt.right').innerText()).includes('×4') && /why/i.test(await first.innerText()) && (await first.locator('math').count()) > 0, 'reviewing shows the right answer and the explanation');
    ok((await first.locator('.ropt.right .tag').allInnerTexts()).join(',') === 'Answer,You', "a question you got right shows 'Answer' and 'You' on the same option");
    await cara.locator('details.review summary').first().click();
    ok((await cara.locator('details.review').first().locator('.ropt.mine-wrong').count()) === 1, 'a wrong answer is marked in your review');
    await aoife.screenshot({ path: join(shots, 'game-08-end.png'), fullPage: true });
    await cara.screenshot({ path: join(shots, 'game-09-review-wrong.png'), fullPage: true });
} catch (e) {
    ok(false, `ERROR ${e.message}`);
}
ok(errors.length === 0, `no page errors${errors.length ? ': ' + errors.join(' | ') : ''}`);
await browser.close();
host.close();
const failed = results.filter((r) => !r).length;
console.log(`${results.length - failed}/${results.length} group game checks passed`);
process.exitCode = failed ? 1 : 0;
