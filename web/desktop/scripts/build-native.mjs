// Compiles the platform-native Bit-Perfect N-API audio engine into web/desktop/out/:
//   - Windows: wasapi_exclusive.cpp   -> out/wasapi_exclusive.node   (WASAPI Exclusive + Media Foundation)
//   - macOS:   coreaudio_exclusive.cpp -> out/coreaudio_exclusive.node (Core Audio HAL Hog Mode + AudioToolbox)
//   - Linux:   alsa_exclusive.cpp     -> out/alsa_exclusive.node     (ALSA Direct Hardware PCM + FFmpeg)

import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, rmSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const outDir = join(root, 'out');

function newestDir(base, match = () => true) {
  if (!existsSync(base)) return null;
  const entries = readdirSync(base, { withFileTypes: true })
    .filter((d) => d.isDirectory() && match(d.name))
    .map((d) => d.name)
    .sort()
    .reverse();
  return entries.length ? join(base, entries[0]) : null;
}

function findNodeIncludeDir(requireNodeLib = false) {
  const execPrefixInc = join(dirname(dirname(process.execPath)), 'include', 'node');
  if (!requireNodeLib && existsSync(join(execPrefixInc, 'node_api.h'))) {
    return { includeDir: execPrefixInc, libDir: null };
  }

  const home = homedir();
  const cacheRoots = [
    join(process.env.LOCALAPPDATA || '', 'node-gyp', 'Cache'),
    join(home, 'Library', 'Caches', 'node-gyp'),
    join(home, '.cache', 'node-gyp'),
    join(home, '.node-gyp'),
  ].filter(Boolean);

  for (const cache of cacheRoots) {
    if (!existsSync(cache)) continue;
    const versions = readdirSync(cache, { withFileTypes: true })
      .filter((d) => {
        if (!d.isDirectory()) return false;
        const inc = join(cache, d.name, 'include', 'node', 'node_api.h');
        const lib = join(cache, d.name, 'x64', 'node.lib');
        return existsSync(inc) && (!requireNodeLib || existsSync(lib));
      })
      .map((d) => d.name)
      .sort()
      .reverse();
    if (versions.length > 0) {
      return {
        includeDir: join(cache, versions[0], 'include', 'node'),
        libDir: join(cache, versions[0], 'x64'),
      };
    }
  }

  const sysInc = ['/usr/include/node', '/usr/local/include/node', '/opt/homebrew/include/node'];
  for (const dir of sysInc) {
    if (!requireNodeLib && existsSync(join(dir, 'node_api.h'))) {
      return { includeDir: dir, libDir: null };
    }
  }
  return { includeDir: null, libDir: null };
}

function findWindowsToolchain() {
  const pf = process.env.ProgramFiles || 'C:\\Program Files';
  const pf86 = process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)';

  const vsRoots = [join(pf, 'Microsoft Visual Studio'), join(pf86, 'Microsoft Visual Studio')];
  let msvcTools = null;
  for (const vsRoot of vsRoots) {
    if (!existsSync(vsRoot)) continue;
    for (const year of readdirSync(vsRoot, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name).sort().reverse()) {
      for (const edition of ['BuildTools', 'Community', 'Professional', 'Enterprise']) {
        const candidate = newestDir(join(vsRoot, year, edition, 'VC', 'Tools', 'MSVC'));
        if (candidate && existsSync(join(candidate, 'bin', 'Hostx64', 'x64', 'cl.exe'))) {
          msvcTools = candidate;
          break;
        }
      }
      if (msvcTools) break;
    }
    if (msvcTools) break;
  }

  const sdkIncRoot = join(pf86, 'Windows Kits', '10', 'Include');
  const sdkLibRoot = join(pf86, 'Windows Kits', '10', 'Lib');
  const sdkInc = newestDir(sdkIncRoot, (n) => n.startsWith('10.'));
  const sdkLib = sdkInc ? join(sdkLibRoot, sdkInc.split(/[\\/]/).pop()) : newestDir(sdkLibRoot, (n) => n.startsWith('10.'));
  const node = findNodeIncludeDir(true);
  return { msvcTools, sdkInc, sdkLib, node };
}

function buildWindows(force) {
  const srcPath = join(root, 'native', 'wasapi_exclusive.cpp');
  const outPath = join(outDir, 'wasapi_exclusive.node');
  if (!existsSync(srcPath)) return false;
  if (!force && existsSync(outPath) && statSync(outPath).mtimeMs >= statSync(srcPath).mtimeMs) return true;

  const { msvcTools, sdkInc, sdkLib, node } = findWindowsToolchain();
  if (!msvcTools || !sdkInc || !sdkLib || !node.includeDir || !node.libDir) {
    console.warn('BitChord: MSVC/Windows SDK/node-gyp headers missing; skipping native WASAPI exclusive build.');
    return false;
  }

  mkdirSync(outDir, { recursive: true });
  const cl = join(msvcTools, 'bin', 'Hostx64', 'x64', 'cl.exe');
  const msvcBin = join(msvcTools, 'bin', 'Hostx64', 'x64');
  const includes = [node.includeDir, join(msvcTools, 'include'), join(sdkInc, 'ucrt'), join(sdkInc, 'um'), join(sdkInc, 'shared')];
  const libPaths = [node.libDir, join(msvcTools, 'lib', 'x64'), join(sdkLib, 'ucrt', 'x64'), join(sdkLib, 'um', 'x64')];
  const libs = ['node.lib', 'delayimp.lib', 'ole32.lib', 'avrt.lib', 'mfplat.lib', 'mfreadwrite.lib', 'mfuuid.lib', 'shlwapi.lib', 'propsys.lib'];

  const objPath = join(outDir, 'wasapi_exclusive.obj');
  const args = [
    '/nologo',
    '/EHsc',
    '/std:c++17',
    '/O2',
    '/MD',
    '/LD',
    '/DUNICODE',
    '/D_UNICODE',
    '/DNAPI_VERSION=8',
    '/DWIN32_LEAN_AND_MEAN',
    '/DNOMINMAX',
    ...includes.map((dir) => `/I${dir}`),
    `/Fo${objPath}`,
    srcPath,
    '/link',
    ...libPaths.map((dir) => `/LIBPATH:${dir}`),
    '/DELAYLOAD:node.exe',
    `/OUT:${outPath}`,
    ...libs,
  ];

  execFileSync(cl, args, {
    cwd: outDir,
    stdio: 'inherit',
    env: { ...process.env, PATH: `${msvcBin};${process.env.PATH || ''}` },
  });
  for (const tempExt of ['obj', 'lib', 'exp']) {
    const tempFile = join(outDir, `wasapi_exclusive.${tempExt}`);
    if (existsSync(tempFile)) rmSync(tempFile, { force: true });
  }
  console.log('native/ → out/wasapi_exclusive.node');
  return true;
}

function buildMacOs(force) {
  const srcPath = join(root, 'native', 'coreaudio_exclusive.cpp');
  const outPath = join(outDir, 'coreaudio_exclusive.node');
  if (!existsSync(srcPath)) return false;
  if (!force && existsSync(outPath) && statSync(outPath).mtimeMs >= statSync(srcPath).mtimeMs) return true;

  const { includeDir } = findNodeIncludeDir(false);
  if (!includeDir) {
    console.warn('BitChord: Node-API headers missing; skipping native Core Audio exclusive build.');
    return false;
  }

  mkdirSync(outDir, { recursive: true });
  const args = [
    '-std=c++17',
    '-O2',
    '-shared',
    '-fPIC',
    '-undefined',
    'dynamic_lookup',
    '-DNAPI_VERSION=8',
    `-I${includeDir}`,
    srcPath,
    '-o',
    outPath,
    '-framework',
    'CoreAudio',
    '-framework',
    'AudioToolbox',
    '-framework',
    'AudioUnit',
    '-framework',
    'CoreFoundation',
  ];

  try {
    execFileSync('clang++', args, { cwd: outDir, stdio: 'inherit' });
    console.log('native/ → out/coreaudio_exclusive.node');
    return true;
  } catch (error) {
    console.warn('BitChord: Core Audio native build failed; skipping bit-perfect macOS addon:', error instanceof Error ? error.message : String(error));
    return false;
  }
}

function buildLinux(force) {
  const srcPath = join(root, 'native', 'alsa_exclusive.cpp');
  const outPath = join(outDir, 'alsa_exclusive.node');
  if (!existsSync(srcPath)) return false;
  if (!force && existsSync(outPath) && statSync(outPath).mtimeMs >= statSync(srcPath).mtimeMs) return true;

  const { includeDir } = findNodeIncludeDir(false);
  if (!includeDir) {
    console.warn('BitChord: Node-API headers missing; skipping native ALSA exclusive build.');
    return false;
  }

  mkdirSync(outDir, { recursive: true });
  const args = [
    '-std=c++17',
    '-O2',
    '-shared',
    '-fPIC',
    '-DNAPI_VERSION=8',
    `-I${includeDir}`,
    srcPath,
    '-o',
    outPath,
    '-ldl',
    '-pthread',
  ];

  for (const cxx of ['g++', 'clang++']) {
    try {
      execFileSync(cxx, args, { cwd: outDir, stdio: 'inherit' });
      console.log('native/ → out/alsa_exclusive.node');
      return true;
    } catch {
      // Try next compiler.
    }
  }
  console.warn('BitChord: C++ compiler unavailable; skipping native ALSA exclusive build.');
  return false;
}

export function buildNativeAudio({ force = false } = {}) {
  switch (process.platform) {
    case 'win32':
      return buildWindows(force);
    case 'darwin':
      return buildMacOs(force);
    case 'linux':
      return buildLinux(force);
    default:
      return false;
  }
}

export const buildNativeWasapi = buildNativeAudio;

if (process.argv[1] && fileURLToPath(import.meta.url).toLowerCase() === process.argv[1].toLowerCase()) {
  const ok = buildNativeAudio({ force: process.argv.includes('--force') });
  if (!ok && process.platform === 'win32') process.exitCode = 1;
}
