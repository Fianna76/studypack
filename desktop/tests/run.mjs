#!/usr/bin/env node
// Runs every unit test file (plain node, no test framework): engine, storage, import, PDFs and sync.
import { spawnSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
let failed = false;
for (const file of ['study.test.mjs', 'recall.test.mjs', 'focus.test.mjs', 'memorise.test.mjs', 'diagram.test.mjs', 'rsvp.test.mjs', 'notes.test.mjs', 'data.test.mjs', 'game.test.mjs']) {
    const r = spawnSync(process.execPath, [join(here, file)], { stdio: ['ignore', 'pipe', 'inherit'], encoding: 'utf8' });
    process.stdout.write(r.stdout.split('\n').filter((l) => !l.startsWith('Warning:')).join('\n'));
    if (r.status !== 0) failed = true;
}
process.exitCode = failed ? 1 : 0;
