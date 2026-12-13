#!/usr/bin/env node
// Copies frontend/dist-large/** (files over the Native SDK bundler's
// 16 MiB per-file cap, staged aside by stage-frontend.mjs) into the
// packaged app's frontend asset root. Usage:
//   node scripts/postpackage-large-assets.mjs <package-output> [linux|windows|macos]
import { cpSync, existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const [output, target = 'linux'] = process.argv.slice(2);
if (!output) {
  console.error('usage: postpackage-large-assets.mjs <package-output> [linux|windows|macos]');
  process.exit(1);
}
const source = join(root, 'frontend', 'dist-large');
if (!existsSync(source)) {
  console.log('no large frontend assets staged; nothing to copy');
  process.exit(0);
}
// Mirror the CLI's assetOutputPath: <out>/resources/<frontend.dist> on
// desktop targets, <out>.app/Contents/Resources/<frontend.dist> on macOS
// (frontend.dist is "frontend/dist" in app.json).
const dest =
  target === 'macos'
    ? join(output, 'Contents', 'Resources', 'frontend', 'dist')
    : join(output, 'resources', 'frontend', 'dist');
cpSync(source, dest, { recursive: true });
console.log(`copied large frontend assets: ${source} -> ${dest}`);
