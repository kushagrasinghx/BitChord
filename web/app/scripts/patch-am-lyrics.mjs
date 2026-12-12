import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const target = join(root, 'node_modules', '@uimaxbai', 'am-lyrics', 'dist', 'src', 'am-lyrics.js');

if (!existsSync(target)) {
  console.log('patch-am-lyrics: am-lyrics.js not found, skipping.');
  process.exit(0);
}

const source = readFileSync(target, 'utf8');
const original = "if (/[\\u0590-\\u08ff]/.test(text)) return 'none';";
const patched =
  "if (/[\\u0590-\\u08ff\\u0900-\\u109f\\u1780-\\u17ff\\ua800-\\ua8ff]|\\p{M}/u.test(text)) return 'none';";

if (source.includes(patched)) {
  console.log('patch-am-lyrics: already patched.');
  process.exit(0);
}

if (!source.includes(original)) {
  console.warn('patch-am-lyrics: expected characterMotionMode pattern not found.');
  process.exit(0);
}

writeFileSync(target, source.replaceAll(original, patched), 'utf8');
console.log('patch-am-lyrics: patched characterMotionMode for Indic and combining scripts.');
