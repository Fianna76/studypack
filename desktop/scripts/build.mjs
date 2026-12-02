#!/usr/bin/env node
// Builds the web app into dist/ (what Tauri wraps): one minified bundle, pdf.js split out and loaded on first use, the
// pdf.js worker, the stylesheet, the sample pack and the icon.
//   node scripts/build.mjs            production build
//   node scripts/build.mjs --watch    rebuild on change and serve on http://localhost:1420 (tauri dev uses it)
import * as esbuild from 'esbuild';
import { copyFileSync, cpSync, mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const out = join(root, 'dist');
const watch = process.argv.includes('--watch');
const version = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version;
// The online relay built in by default (game/relay.json; hosts can change it in the game lobby). STUDYPACK_RELAY
// overrides it, e.g. empty for the tests, which use a local relay.
const relayUrl = process.env.STUDYPACK_RELAY ?? JSON.parse(readFileSync(join(root, '../game/relay.json'), 'utf8')).url ?? '';

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
copyFileSync(join(root, 'index.html'), join(out, 'index.html'));
copyFileSync(join(root, 'src/ui/app.css'), join(out, 'app.css'));
copyFileSync(join(root, 'node_modules/pdfjs-dist/legacy/build/pdf.worker.min.mjs'), join(out, 'pdf.worker.mjs'));
cpSync(join(root, 'public'), out, { recursive: true });
// The group game's player page, which the app hands to its local server (shared with the Android app).
mkdirSync(join(out, 'player'), { recursive: true });
for (const f of ['index.html', 'katex.js']) copyFileSync(join(root, '../game/web/player', f), join(out, 'player', f));

const options = {
    entryPoints: { app: join(root, 'src/main.tsx') },
    outdir: out,
    bundle: true,
    format: 'esm',
    splitting: true,
    minify: !watch,
    sourcemap: watch,
    target: ['es2020', 'chrome105', 'safari15'],
    jsx: 'automatic',
    jsxImportSource: 'preact',
    define: { __APP_VERSION__: JSON.stringify(version), __RELAY_URL__: JSON.stringify(relayUrl) },
    chunkNames: 'chunks/[name]-[hash]',
    legalComments: 'none',
    logLevel: 'info',
    supported: { 'top-level-await': true },
};

if (watch) {
    const ctx = await esbuild.context(options);
    await ctx.watch();
    const { port } = await ctx.serve({ servedir: out, port: 1420 });
    console.log(`serving dist/ on http://localhost:${port}`);
} else {
    const result = await esbuild.build({ ...options, metafile: true });
    const sizes = Object.entries(result.metafile.outputs).map(([f, o]) => `${f.replace(out + '/', '').replace(/^.*dist\//, '')} ${(o.bytes / 1024).toFixed(0)} KB`);
    console.log(sizes.join('\n'));
}
