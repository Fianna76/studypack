#!/usr/bin/env node
// End-to-end check of the built app (dist/) in Chromium: the same web code Tauri wraps. Run `npm run build` first.
//   node tests/e2e.mjs [screenshot folder]
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { createReadStream, existsSync, mkdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const dist = join(root, 'dist');
const shots = process.argv[2] ?? join(root, 'test-results');
mkdirSync(shots, { recursive: true });
const require = createRequire(import.meta.url);
let chromium;
try {
    ({ chromium } = require('playwright'));
} catch {
    ({ chromium } = await import('playwright'));
}
const MIME = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.pdf': 'application/pdf', '.png': 'image/png' };
const server = createServer((req, res) => {
    let f = normalize(join(dist, decodeURIComponent(new URL(req.url, 'http://x').pathname)));
    if (!f.startsWith(dist)) return void res.writeHead(403).end();
    if (existsSync(f) && statSync(f).isDirectory()) f = join(f, 'index.html');
    if (!existsSync(f)) return void res.writeHead(404).end();
    res.writeHead(200, { 'Content-Type': MIME[extname(f)] ?? 'application/octet-stream' });
    createReadStream(f).pipe(res);
});
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const base = `http://127.0.0.1:${server.address().port}/`;

const results = [];
const ok = (cond, msg) => {
    results.push(!!cond);
    console.log(`${cond ? 'ok  ' : 'FAIL'} ${msg}`);
};
const browser = await chromium.launch();
const errors = [];
async function newPage(scheme = 'light') {
    const ctx = await browser.newContext({ viewport: { width: 1200, height: 800 }, colorScheme: scheme });
    const page = await ctx.newPage();
    page.setDefaultTimeout(20000);
    page.on('pageerror', (e) => errors.push(e.message));
    page.on('console', (m) => m.type() === 'error' && errors.push(m.text()));
    await page.goto(base);
    return page;
}
const shot = (page, name) => page.screenshot({ path: join(shots, `${name}.png`) });

try {
    const page = await newPage();
    await page.getByText('No modules yet').waitFor();
    await shot(page, '01-empty');
    await page.getByRole('button', { name: 'Load sample pack' }).click();
    await page.getByRole('dialog').getByText(/Imported .* in DEMO101/).waitFor();
    const report = await page.getByRole('dialog').innerText();
    ok(/Notes added to DEMO101/.test(report), 'sample pack and notes import together');
    await shot(page, '02-import-report');
    await page.getByRole('button', { name: 'OK' }).click();
    await page.locator('.module-card', { hasText: 'DEMO101' }).click();
    await page.getByText('Question packs').waitFor();
    await shot(page, '03-module');

    // Quiz in tutor mode with the keyboard.
    await page.keyboard.press('q');
    await page.getByText('New quiz').waitFor();
    await shot(page, '04-setup');
    // The length slider: 12 of the sample's 35 questions (19 written, 16 from its memorisation items).
    await page.locator('.count-slider').fill('12');
    ok(await page.getByText('12 of 35').isVisible(), 'the slider sets the number of questions');
    // Missed questions coming back would change the count; the confidence question stays on (the default).
    await page.getByRole('switch', { name: /Bring missed questions back/ }).uncheck();
    await page.locator('.screen-heading').click();
    await page.keyboard.press('Enter');
    await page.getByText(/^Question 1 \/ 12$/).waitFor();
    await page.keyboard.press('1');
    await page.getByText('How sure are you?').waitFor();
    ok(!(await page.locator('.feedback').count()), 'the answer waits for how sure you are');
    await page.keyboard.press('s');
    await page.locator('.feedback').waitFor();
    ok(await page.locator('.option.right').count() === 1, 'tutor mode reveals the right answer');
    await shot(page, '05-tutor-feedback');
    await page.keyboard.press('Enter');
    await page.getByText(/^Question 2 \/ 12$/).waitFor();
    await page.keyboard.press('?');
    const skippedText = await page.locator('.feedback').innerText();
    ok(skippedText.includes('Skipped and marked for revision'), "Don't know reveals the answer, marked for revision");
    await shot(page, '06-dont-know');
    await page.keyboard.press('Enter');
    let mathSeen = false;
    for (let i = 3; i <= 12; i++) {
        await page.getByText(new RegExp(`^Question ${i} / 12$`)).waitFor();
        if (await page.locator('math').count()) {
            if (!mathSeen) await shot(page, '07-latex');
            mathSeen = true;
        }
        await page.keyboard.press(String(1 + (i % 4)));
        await page.getByText('How sure are you?').waitFor();
        await page.keyboard.press('g');
        // The 12 questions are drawn at random, so also look in the feedback (worked explanations hold most formulas).
        await page.locator('.feedback').waitFor();
        if (!mathSeen && (await page.locator('math').count())) mathSeen = true;
        await page.keyboard.press('Enter');
    }
    ok(mathSeen, 'LaTeX drawn as MathML');
    await page.getByText('Results').first().waitFor();
    ok(await page.getByText('How sure you were').isVisible(), 'results show how sure you were');
    const res = await page.locator('.results').innerText();
    ok(/1 skipped/.test(res), 'results count the skip separately');
    ok(res.includes('Retry skipped (1)'), 'Retry skipped offered');
    await shot(page, '08-results');
    await page.getByRole('button', { name: 'Retry skipped (1)' }).click();
    await page.getByText(/^Question 1 \/ 1$/).waitFor();
    ok(true, 'retry asks the skipped question again');
    await page.keyboard.press('Escape');
    await page.getByRole('button', { name: 'End quiz' }).click();
    // Back on setup: the marked question gives a "Marked for revision" length.
    await page.getByText('New quiz').waitFor();
    ok(await page.getByText('Marked for revision').count() === 1, 'setup offers Marked for revision');
    await page.keyboard.press('Escape');
    await page.getByText('Question packs').waitFor();
    ok(await page.getByText(/1 marked for revision/).count() === 1, 'the pack shows its marked question');

    // Notes viewer.
    await page.getByRole('button', { name: 'Open' }).click();
    await page.locator('.pdf-page canvas').first().waitFor();
    await page.waitForTimeout(800);
    await shot(page, '09-notes');
    await page.keyboard.press('ArrowRight');
    await page.waitForTimeout(600);
    ok((await page.locator('.topbar').innerText()).includes('2 / '), 'page indicator follows the page');

    // The contents page's entries are links: Op-amps goes to page 5.
    const opAmps = page.locator('#page-1 .pdf-link[aria-label="Go to page 5"]').first();
    await opAmps.waitFor();
    ok((await page.locator('#page-1 .pdf-link').count()) >= 5, 'the contents entries are links');
    await opAmps.click();
    await page.waitForFunction(() => /(^|\D)5 \/ /.test(document.querySelector('.topbar')?.textContent ?? ''), null, { timeout: 5000 });
    ok(true, 'tapping a contents entry scrolls to its section');

    // Ctrl+F searches the text of the notes.
    await page.keyboard.press('Control+f');
    await page.getByRole('searchbox', { name: 'Search the notes' }).fill('ohm');
    await page.locator('.pdf-hit.active').first().waitFor();
    const found = await page.locator('.pdf-search-count').innerText();
    ok(/^1 of \d+$/.test(found) && Number(found.split(' of ')[1]) > 1, `Ctrl+F finds the matches (${found})`);
    await page.keyboard.press('Enter');
    ok((await page.locator('.pdf-search-count').innerText()).startsWith('2 of'), 'Enter goes to the next match');
    await shot(page, '09b-search');
    await page.keyboard.press('Escape');
    ok((await page.locator('.pdf-search').count()) === 0 && (await page.locator('.pdf-page').count()) > 0, 'Escape closes the search, not the notes');
    // Back to page 2, where speed reading is checked from.
    await page.evaluate(() => document.getElementById('page-1').scrollIntoView());
    await page.waitForFunction(() => /(^|\D)2 \/ /.test(document.querySelector('.topbar')?.textContent ?? ''), null, { timeout: 5000 });

    // Speed reader from the viewer.
    await page.keyboard.press('s');
    await page.locator('.rsvp-word').waitFor();
    const section = await page.locator('.section-name').innerText();
    ok(section.startsWith('1. Ohm'), `speed reading starts at section 1, skipping the title page and contents (${section.split('\n')[0]})`);
    await shot(page, '10-reader');
    const first = await page.locator('.rsvp-word').innerText();
    await page.keyboard.press(' ');
    await page.waitForTimeout(1500);
    await page.keyboard.press(' ');
    ok((await page.locator('.rsvp-word').innerText()) !== first, 'playing moves through the words');
    await page.keyboard.press('l');
    await page.locator('.sections').waitFor();
    await shot(page, '11-sections');
    ok(await page.locator('.section-item.skipped').count() >= 2, 'front and back matter shown as skipped');
    await page.keyboard.press('Escape');
    await page.keyboard.press('t');
    await page.locator('.text-view .word').nth(30).click();
    ok(await page.locator('.rsvp-word').count() === 1, 'clicking a word in the text returns to speed reading');
    await page.keyboard.press('ArrowUp');
    ok((await page.locator('.wpm-value').innerText()) === '325 wpm', 'up arrow is 25 wpm faster');
    await page.keyboard.press('Escape');
    await page.keyboard.press('Escape');
    await page.keyboard.press('Escape');

    // Import through the file picker: a valid pack with formulas and a broken one.
    await page.getByText('No modules yet').or(page.locator('.module-card').first()).waitFor();
    const chooser = page.waitForEvent('filechooser');
    await page.getByRole('button', { name: 'Import' }).first().click();
    await (await chooser).setFiles([{ name: 'TEST101-sample.studypack.json', mimeType: 'application/json', buffer: readFileSync(join(root, 'tests/fixtures/TEST101-sample.studypack.json')) }, { name: 'broken.studypack.json', mimeType: 'application/json', buffer: Buffer.from('{"format":') }]);
    await page.getByRole('dialog').getByText('broken.studypack.json').waitFor();
    const r2 = await page.getByRole('dialog').innerText();
    ok(/Imported .* in TEST101/.test(r2) && /broken\.studypack\.json/.test(r2), 'a broken pack is refused without blocking the other');
    await shot(page, '12-import-errors');
    await page.getByRole('button', { name: 'OK' }).click();
    ok(await page.locator('.module-card').count() === 2, 'two modules in the library');

    // Delete a pack.
    await page.locator('.module-card', { hasText: 'TEST101' }).click();
    await page.getByRole('button', { name: /^Delete .*sample/i }).first().click();
    await page.getByRole('button', { name: 'Delete', exact: true }).click();
    await page.locator('.module-card').first().waitFor();
    ok(await page.locator('.module-card', { hasText: 'TEST101' }).count() === 0, 'deleting the only pack removes the module');

    // Drive sync screen.
    await page.getByRole('button', { name: 'Drive sync' }).click();
    await page.getByText('Relay URL', { exact: true }).waitFor();
    await page.getByLabel('Relay URL').fill('http://not-https/exec');
    ok(await page.getByText('The relay URL starts with https://').count() === 1, 'a non-https URL is flagged');
    await shot(page, '13-sync');

    // Persistence across a reload.
    await page.reload();
    await page.locator('.module-card', { hasText: 'DEMO101' }).waitFor();
    ok(true, 'the library survives a reload');

    // A fresh profile in dark mode.
    const dark = await newPage('dark');
    await dark.getByRole('button', { name: 'Load sample pack' }).click();
    await dark.getByRole('button', { name: 'OK' }).click();
    await dark.locator('.module-card').first().waitFor();
    await shot(dark, '14-dark-library');
    await dark.locator('.module-card').first().click();
    await dark.getByText('Question packs').waitFor();
    await dark.keyboard.press('q');
    await dark.getByText('New quiz').waitFor();
    await dark.keyboard.press('Enter');
    await dark.getByText(/^Question 1 /).waitFor();
    await dark.keyboard.press('2');
    await dark.getByText('How sure are you?').waitFor();
    await dark.keyboard.press('u');
    await dark.locator('.feedback').waitFor();
    await shot(dark, '15-dark-quiz');
    ok(true, 'dark theme quiz');
    // The focus timer keeps running on other screens.
    await dark.keyboard.press('Escape');
    await dark.getByRole('button', { name: 'End quiz' }).click();
    await dark.getByText('Results').first().waitFor();
    await dark.keyboard.press('Escape');
    await dark.keyboard.press('Escape');
    await dark.keyboard.press('Escape');
    await dark.getByRole('button', { name: /Focus/ }).first().click();
    await dark.getByText('What will you work on?').waitFor();
    await dark.getByPlaceholder(/Laplace/).fill('Revise op-amps');
    await dark.getByRole('button', { name: /^Start 25 minutes$/ }).click();
    await dark.locator('.focus-clock').waitFor();
    await shot(dark, '15b-focus');
    await dark.keyboard.press('Escape');
    await dark.locator('.focus-dock').waitFor();
    ok(true, 'the focus timer runs and shows on other screens');
    await dark.locator('.focus-dock').click();
    await dark.getByRole('button', { name: 'End session' }).click();
    await dark.getByText('What will you work on?').waitFor();

    // Diagrams: a pack of the sample's diagram questions (a diagram under the prompt, highlight, mask, diagram answers).
    const sample = JSON.parse(readFileSync(join(root, 'public/sample/demo.studypack.json'), 'utf8'));
    const dgPack = {
        ...sample,
        pack: { ...sample.pack, id: 'diagram-demo', moduleCode: 'DIAG101', moduleName: 'Diagrams', notes: [] },
        questions: sample.questions.filter((q) => q.diagram || q.diagramView || q.optionDiagrams),
        memorise: undefined,
    };
    const dg = await newPage();
    const dgChooser = dg.waitForEvent('filechooser');
    await dg.getByRole('button', { name: 'Import' }).first().click();
    await (await dgChooser).setFiles([{ name: 'DIAG101.studypack.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(dgPack)) }]);
    await dg.getByRole('dialog').getByText(/Imported .* in DIAG101/).waitFor();
    await dg.getByRole('button', { name: 'OK' }).click();
    await dg.locator('.module-card', { hasText: 'DIAG101' }).click();
    await dg.getByText('Question packs').waitFor();
    await dg.keyboard.press('q');
    await dg.getByText('New quiz').waitFor();
    await dg.getByRole('switch', { name: /Bring missed questions back/ }).uncheck();
    await dg.getByRole('switch', { name: /Say how sure you are/ }).uncheck();
    await dg.locator('.screen-heading').click();
    await dg.keyboard.press('Enter');
    let prompts = 0;
    let answerSets = 0;
    for (let i = 1; i <= dgPack.questions.length; i++) {
        await dg.getByText(new RegExp(`^Question ${i} / ${dgPack.questions.length}$`)).waitFor();
        if (await dg.locator('.diagram-options').count()) {
            answerSets++;
            ok((await dg.locator('.diagram-options .option svg.diagram-svg').count()) === 4, 'four diagram answers');
            ok((await dg.locator('.diagram-options .option[aria-label^="Option A: "]').count()) === 1, 'diagram answers keep their text for screen readers');
            await shot(dg, '16-diagram-answers');
            await dg.keyboard.press('1');
            await dg.locator('.feedback').waitFor();
            ok((await dg.locator('.option.right svg.diagram-svg').count()) === 1, 'the right diagram answer is marked');
            await shot(dg, '17-diagram-answers-feedback');
        } else {
            prompts++;
            ok((await dg.locator('.quiz-diagram svg.diagram-svg').count()) === 1, 'a diagram under the prompt');
            if (await dg.locator('.quiz-diagram .dg-glow').count()) {
                await shot(dg, '18-diagram-highlight');
                await dg.locator('.diagram-open').click();
                await dg.getByRole('dialog').locator('svg.diagram-svg').waitFor();
                await dg.getByRole('button', { name: 'Zoom in' }).click();
                ok((await dg.getByRole('dialog').innerText()).includes('150 %'), 'the diagram opens larger and zooms');
                await shot(dg, '19-diagram-zoom');
                await dg.keyboard.press('Escape');
                await dg.getByRole('dialog').waitFor({ state: 'detached' });
            }
            await dg.keyboard.press('2');
            await dg.locator('.feedback').waitFor();
        }
        await dg.keyboard.press('Enter');
    }
    ok(prompts >= 2 && answerSets === 1, `diagram questions shown (${prompts} with a diagram, ${answerSets} with diagram answers)`);
    await dg.getByText('Results').first().waitFor();

    // Memorisation helper: the sample's four acronyms, played fast once each, then the quiz on them.
    const memPack = {
        ...sample,
        pack: { ...sample.pack, id: 'memorise-demo', moduleCode: 'MEM101', moduleName: 'Memorise', notes: [] },
        questions: sample.questions.slice(0, 2),
        memorise: sample.memorise.filter((m) => m.kind === 'acronym'),
    };
    const mem = await newPage();
    const memChooser = mem.waitForEvent('filechooser');
    await mem.getByRole('button', { name: 'Import' }).first().click();
    await (await memChooser).setFiles([{ name: 'MEM101.studypack.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(memPack)) }]);
    await mem.getByRole('dialog').getByText(/Imported .* in MEM101/).waitFor();
    await mem.getByRole('button', { name: 'OK' }).click();
    await mem.locator('.module-card', { hasText: 'MEM101' }).click();
    await mem.getByRole('button', { name: 'Memorise' }).click();
    await mem.getByText('What to memorise').waitFor();
    await shot(mem, '20-memorise-setup');
    const press = async (label, times) => {
        for (let i = 0; i < times; i++) await mem.getByRole('button', { name: label }).click();
    };
    await press('Less: Prompt shown for', 3);
    await press('Less: Answer shown for', 5);
    await press('Less: Pause after', 3);
    await press('Less: Times each is shown', 2);
    ok(await mem.getByText('4 items, about 0.1 min').isVisible(), 'memorise timing and repeats are set on the start screen');
    await mem.getByRole('button', { name: 'Start' }).click();
    await mem.locator('.memorise-card .memorise-cue').first().waitFor();
    await shot(mem, '21-memorise-card');
    // Skip by item, jump to an item, and leave and come back to the same place.
    await mem.getByRole('button', { name: 'Pause' }).click();
    // Paused on a prompt, the answer and the item's explanation are a tap away; on the answer they show by themselves.
    await mem.getByRole('button', { name: /^Item \d of 4$/ }).click();
    await mem.getByLabel('Item number, 1 to 4').fill('1');
    await mem.getByRole('button', { name: 'Go', exact: true }).click();
    await mem.getByRole('button', { name: 'Show the answer and explanation' }).click();
    await mem.getByRole('region', { name: 'Explanation' }).getByText(/common mode/).waitFor();
    ok(await mem.getByText('Common-Mode Rejection Ratio').isVisible(), 'a paused item shows its answer and explanation');
    await shot(mem, '22-memorise-explanation');
    await mem.getByRole('button', { name: 'Next item' }).click();
    await mem.getByRole('button', { name: 'Item 2 of 4' }).waitFor();
    await mem.getByRole('button', { name: 'Item 2 of 4' }).click();
    await mem.getByLabel('Item number, 1 to 4').fill('4');
    await mem.getByRole('button', { name: 'Go', exact: true }).click();
    await mem.getByRole('button', { name: 'Item 4 of 4' }).waitFor();
    await mem.getByRole('button', { name: 'Back' }).first().click();
    await mem.getByRole('button', { name: 'Memorise' }).click();
    await mem.getByRole('button', { name: 'Item 4 of 4' }).waitFor();
    ok(await mem.getByText(/paused/).isVisible(), 'memorise skips by item, jumps to an item and resumes where it was left');
    // Settings open over the run and back keeps the place; timing changes apply to the same run.
    await mem.getByRole('button', { name: 'Change settings' }).click();
    await mem.getByText(/carries on from item 4 of 4/).waitFor();
    await press('More: Answer shown for', 1);
    await mem.getByRole('button', { name: 'Back' }).first().click();
    await mem.getByRole('button', { name: 'Item 4 of 4' }).waitFor();
    ok(await mem.getByText(/paused/).isVisible(), 'memorise settings change mid-run without losing the place');
    await mem.getByRole('button', { name: 'Play' }).click();
    await mem.getByText('Done', { exact: true }).waitFor({ timeout: 15000 });
    await mem.getByRole('button', { name: /Quiz me on these/ }).click();
    await mem.getByText(/^Question 1 \/ 4$/).waitFor();
    ok(true, 'memorise then quiz on the items played');
    // Quiz setup: memorisation questions are a kind that can be left out.
    await mem.reload();
    await mem.locator('.module-card', { hasText: 'MEM101' }).click();
    await mem.getByText('Question packs').waitFor();
    await mem.keyboard.press('q');
    await mem.getByText('Kinds of question').waitFor();
    await mem.getByRole('button', { name: /^Memorisation/ }).click();
    ok(await mem.getByText('All 2').isVisible(), 'leaving out memorisation leaves the written questions');
} catch (e) {
    ok(false, `ERROR ${e.message}`);
}
ok(errors.length === 0, `no page errors${errors.length ? ': ' + errors.slice(0, 3).join(' | ') : ''}`);
await browser.close();
server.close();
const failed = results.filter((r) => !r).length;
console.log(`${results.length - failed}/${results.length} e2e checks passed`);
process.exitCode = failed ? 1 : 0;
