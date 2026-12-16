import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { appRoot } from './appPaths';

let cache: Record<string, unknown> = {};
let loaded = false;
let writing: ReturnType<typeof setTimeout> | undefined;

function configFile(): string {
  return join(appRoot(), 'config', 'settings.json');
}

function load(): void {
  if (loaded) return;
  loaded = true;
  try {
    cache = JSON.parse(readFileSync(configFile(), 'utf8')) as Record<string, unknown>;
  } catch {
    cache = {};
  }
}

/** A snapshot of everything saved so far. */
export function configGet(): Record<string, unknown> {
  load();
  return structuredClone(cache);
}

/** Merges [patch] into the saved config and schedules a debounced write. */
export function configSet(patch: Record<string, unknown>): void {
  load();
  for (const [key, value] of Object.entries(patch)) {
    cache[key] = structuredClone(value);
  }
  scheduleFlush();
}

/** Writes immediately, for quitting. */
export function configFlush(): void {
  if (writing) {
    clearTimeout(writing);
    writing = undefined;
  }
  const file = configFile();
  // The folder can refuse writes (Windows' Controlled folder access guards
  // Music). This runs from a timer, so a throw would take the whole app down.
  try {
    mkdirSync(dirname(file), { recursive: true });
    const temp = `${file}.tmp`;
    writeFileSync(temp, JSON.stringify(cache, null, 2));
    renameSync(temp, file);
  } catch (error) {
    console.warn(`BitChord: couldn’t save ${file}`, error);
  }
}

function scheduleFlush(): void {
  if (writing) clearTimeout(writing);
  writing = setTimeout(() => {
    writing = undefined;
    configFlush();
  }, 250);
}