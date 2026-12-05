// Packs release/linux-unpacked with the installer scripts into
// release/BitChord-<version>-linux-x64.tar.gz. Unix modes are set in the
// archive itself, so it installs correctly though it was built on Windows.
import { execFileSync } from 'node:child_process';
import { cpSync, mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const { version } = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
const name = `BitChord-${version}-linux-x64`;
const stage = join(root, 'release', 'linux-stage');
const folder = join(stage, name);
rmSync(stage, { recursive: true, force: true });
mkdirSync(folder, { recursive: true });
cpSync(join(root, 'release', 'linux-unpacked'), join(folder, 'app'), { recursive: true });
for (const f of ['install.sh', 'uninstall.sh', 'README.txt']) cpSync(join(root, 'linux', f), join(folder, f));
cpSync(join(root, 'build', 'icon.png'), join(folder, 'icon.png'));
const out = join(root, 'release', `${name}.tar.gz`);
rmSync(out, { force: true });
// GNU tar (Git for Windows): everything readable, directories and the programs executable.
execFileSync('tar', ['--force-local', '-czf', out.replace(/\\/g, '/'), '--owner=0', '--group=0', '--mode=u+rwX,go+rX', '-C', stage.replace(/\\/g, '/'), name], { stdio: 'inherit' });
console.log(`Built ${out}`);
