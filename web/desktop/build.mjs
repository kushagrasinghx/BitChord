// Bundles the main process (with the extension's background code) and the preload.
import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';

const here = (p) => fileURLToPath(new URL(p, import.meta.url));

const common = {
  bundle: true,
  platform: 'node',
  target: 'node22',
  format: 'cjs',
  external: ['electron'],
  sourcemap: true,
  logLevel: 'info',
  alias: {
    '@bitchord/shared/bridge': here('../shared/src/bridge/index.ts'),
    '@bitchord/shared': here('../shared/src/index.ts'),
  },
};

await build({
  ...common,
  entryPoints: [here('src/main.ts')],
  outfile: here('out/main.js'),
  // The extension's code uses `browser` and `defineBackground` as globals (WXT auto-imports).
  inject: [here('src/shim.ts')],
  define: {
    'import.meta.env.FIREFOX': 'false',
    __SITE_ORIGINS__: JSON.stringify(['bitchord://app']),
    __DISCORD_PRESENCE__: 'true',
  },
});

await build({ ...common, entryPoints: [here('src/preload.ts')], outfile: here('out/preload.js') });
await build({ ...common, entryPoints: [here('src/mini-preload.ts')], outfile: here('out/mini-preload.js') });
await build({ ...common, entryPoints: [here('src/lyrics-preload.ts')], outfile: here('out/lyrics-preload.js') });
