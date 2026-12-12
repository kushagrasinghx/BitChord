#!/usr/bin/env node
// Stages the web player build (../app/dist) into frontend/dist, the
// asset root app.json declares (in-app dist paths only, by validation).
// Files over the Native SDK bundler's 16 MiB per-file cap (assets.zig
// readFile) go to frontend/dist-large/ instead; the package step copies
// them into the finished artifact afterwards (postpackage-large-assets.mjs).
import { cpSync, existsSync, mkdirSync, readdirSync, rmSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const source = join(root, '..', 'app', 'dist');
const dest = join(root, 'frontend', 'dist');
const largeDest = join(root, 'frontend', 'dist-large');
const CAP = 16 * 1024 * 1024;

if (!existsSync(join(source, 'index.html'))) {
  console.error(`No frontend build at ${source}. Build the player first: pnpm --dir ../app run build`);
  process.exit(1);
}
rmSync(dest, { recursive: true, force: true });
rmSync(largeDest, { recursive: true, force: true });
let staged = 0;
let large = 0;
for (const rel of readdirSync(source, { recursive: true })) {
  const from = join(source, rel);
  if (!statSync(from).isFile()) continue;
  const toDir = statSync(from).size > CAP ? largeDest : dest;
  mkdirSync(join(toDir, dirname(rel)), { recursive: true });
  cpSync(from, join(toDir, rel));
  if (toDir === largeDest) large += 1;
  else staged += 1;
}
console.log(`staged frontend: ${staged} files -> frontend/dist, ${large} oversized -> frontend/dist-large`);
