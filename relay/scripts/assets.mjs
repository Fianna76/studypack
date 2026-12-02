// Copies the player page and KaTeX from ../game/web/player (shared with the apps) into public/.
import { copyFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const from = join(root, '../game/web/player');
mkdirSync(join(root, 'public'), { recursive: true });
copyFileSync(join(from, 'index.html'), join(root, 'public/player.html'));
copyFileSync(join(from, 'katex.js'), join(root, 'public/katex.js'));
copyFileSync(join(from, 'KATEX-LICENSE.txt'), join(root, 'public/KATEX-LICENSE.txt'));
