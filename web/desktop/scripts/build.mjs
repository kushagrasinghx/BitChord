// Bundles the desktop app's main process and preload (src/) into out/, with
// the extension's lib code they share. With --with-app it first builds the
// site (web/app) and copies it to renderer/, which is what the app serves.
//
//   node scripts/build.mjs              main + preload only
//   node scripts/build.mjs --with-app   the site too (needs VITE_PARTY_SERVER_URL, as web/app's build does)

import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { build } from 'esbuild';

const root = fileURLToPath(new URL('..', import.meta.url));
const appDir = fileURLToPath(new URL('../../app/', import.meta.url));
const extensionPackage = JSON.parse(readFileSync(new URL('../../extension/package.json', import.meta.url), 'utf8'));

// Build-time settings for the main process, from web/app's env files (.env,
// .env.local) and the environment, the environment winning (CI sets secrets there).
const vitePath = createRequire(`${appDir}package.json`).resolve('vite');
const { loadEnv } = await import(pathToFileURL(vitePath).href);
const appEnv = { ...loadEnv('production', appDir, 'BITCHORD_'), ...process.env };
const addonAuthUrl = (appEnv.BITCHORD_ADDON_AUTH_URL ?? '').trim();
if (!addonAuthUrl) console.warn('BITCHORD_ADDON_AUTH_URL is not set (web/app/.env.local): addons that ask for BitChord auth won’t work in this build.');

if (process.argv.includes('--with-app')) {
  // web/app's own Vite, with its own config (and its check for the party server).
  const vite = await import(pathToFileURL(vitePath).href);
  await vite.build({ root: appDir, configFile: `${appDir}vite.config.ts`, mode: 'production' });

  const renderer = `${root}renderer`;
  rmSync(renderer, { recursive: true, force: true });
  cpSync(`${appDir}dist`, renderer, { recursive: true });
  // The extension's zips are for browsers; the desktop app is its own bridge.
  rmSync(`${renderer}/downloads`, { recursive: true, force: true });
  console.log('renderer/ ← web/app/dist');
}

const common = {
  bundle: true,
  sourcemap: true,
  external: ['electron'],
  logLevel: 'info',
  define: {
    __BRIDGE_VERSION__: JSON.stringify(extensionPackage.version),
    // The extension's lib code, as its Chromium build compiles it.
    'import.meta.env.FIREFOX': 'false',
    __DISCORD_PRESENCE__: 'true',
    __ADDON_AUTH_URL__: JSON.stringify(addonAuthUrl),
  },
};

await build({
  ...common,
  entryPoints: [`${root}src/main.ts`],
  outfile: `${root}out/main.cjs`,
  platform: 'node',
  target: 'node22',
  format: 'cjs',
});

await build({
  ...common,
  entryPoints: [`${root}src/preload.ts`],
  outfile: `${root}out/preload.cjs`,
  // A sandboxed preload: browser APIs plus `require('electron')`.
  platform: 'browser',
  target: 'chrome130',
  format: 'cjs',
});

const sha256Of = (file) => createHash('sha256').update(readFileSync(file)).digest('hex');
const sumLines = [
  `${sha256Of(`${root}out/main.cjs`)}  out/main.cjs`,
  `${sha256Of(`${root}out/preload.cjs`)}  out/preload.cjs`,
];

if (process.platform === 'darwin') {
  const swiftSrc = `${root}native/BitChordAudioHelper.swift`;
  const helperOut = `${root}out/BitChordAudioHelper`;
  if (existsSync(swiftSrc)) {
    mkdirSync(`${root}out`, { recursive: true });
    execFileSync('swiftc', ['-O', swiftSrc, '-o', helperOut, '-framework', 'CoreAudio', '-framework', 'Foundation'], {
      stdio: 'inherit',
    });
    sumLines.push(`${sha256Of(helperOut)}  out/BitChordAudioHelper`);
    console.log('out/BitChordAudioHelper built');
  }
}

writeFileSync(`${root}out/SHA256SUMS.txt`, `${sumLines.join('\n')}\n`, 'utf8');
console.log('out/SHA256SUMS.txt written');

if (!existsSync(`${root}renderer/index.html`)) {
  console.warn('\nrenderer/ is empty: run with --with-app to build the site into it, or use `pnpm dev` against the Vite server.');
}
