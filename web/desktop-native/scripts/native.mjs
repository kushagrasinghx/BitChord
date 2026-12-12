#!/usr/bin/env node
// Runs this shell's Native SDK zig build: resolves the framework
// checkout (global @native-sdk/cli) into $NATIVE_SDK_PATH for
// build.zig, and refuses a Zig that is not 0.16.x (the SDK build
// graphs use 0.16 APIs and fail cryptically on other versions).
import { execSync, spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const [step = 'dev', ...rest] = process.argv.slice(2);

function sdkPath() {
  if (process.env.NATIVE_SDK_PATH) return process.env.NATIVE_SDK_PATH;
  try {
    const candidate = join(execSync('npm root -g', { encoding: 'utf8' }).trim(), '@native-sdk', 'cli');
    if (existsSync(join(candidate, 'src/root.zig'))) return candidate;
  } catch {
    // Fall through to the teaching error below.
  }
  console.error(
    'Native SDK framework not found. Install it globally: npm install -g @native-sdk/cli\n' +
      '(or set NATIVE_SDK_PATH to an @native-sdk/cli checkout).',
  );
  process.exit(1);
}

const zig = process.env.ZIG || 'zig';
let zigVersion = '';
try {
  zigVersion = execSync(`${zig} version`, { encoding: 'utf8' }).trim();
} catch {
  console.error(`Zig not found (${zig}). Install Zig 0.16.x from https://ziglang.org/download/0.16.0/`);
  process.exit(1);
}
if (!zigVersion.startsWith('0.16.')) {
  console.error(
    `This shell needs Zig 0.16.x (found ${zigVersion}). The Native SDK 0.11 build graphs ` +
      'use 0.16 APIs. Get 0.16.0 from https://ziglang.org/download/0.16.0/ and put it on PATH (or set ZIG).',
  );
  process.exit(1);
}

const env = { ...process.env, NATIVE_SDK_PATH: sdkPath() };
let result;
if (step === 'doctor') {
  result = spawnSync('native', ['doctor', '--manifest', 'app.json', ...rest], { cwd: root, env, stdio: 'inherit' });
} else if (step === 'check') {
  result = spawnSync('native', ['check', '.', ...rest], { cwd: root, env, stdio: 'inherit' });
} else if (step === 'validate') {
  result = spawnSync('native', ['validate', 'app.json', ...rest], { cwd: root, env, stdio: 'inherit' });
} else {
  const args = step === 'build' ? ['build', ...rest] : ['build', step, ...rest];
  // The template's package step defaults to a macOS artifact; on other
  // hosts default to packaging for the host unless told otherwise.
  if (step === 'package' && !rest.some((arg) => arg.startsWith('-Dpackage-target'))) {
    const host =
      process.platform === 'darwin' ? 'macos' : process.platform === 'win32' ? 'windows' : 'linux';
    args.push(`-Dpackage-target=${host}`);
  }
  result = spawnSync(zig, args, { cwd: root, env, stdio: 'inherit' });
}
process.exit(result.status ?? 1);
