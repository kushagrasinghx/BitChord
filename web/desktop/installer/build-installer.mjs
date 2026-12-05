// Builds BitChord-Installer-<version>.exe: the custom installer (Setup.cs + ui.xaml,
// compiled with the .NET Framework's csc) with the packaged app appended as a zip.
//   node installer/build-installer.mjs   (after `electron-builder --win dir`)
import { execFileSync } from 'node:child_process';
import { createReadStream, createWriteStream, existsSync, mkdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..');
const version = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version;
const unpacked = join(root, 'release', 'win-unpacked');
const work = join(root, 'release', 'installer-build');
if (!existsSync(join(unpacked, 'BitChord.exe'))) throw new Error('Run `npx electron-builder --win dir` first.');
rmSync(work, { recursive: true, force: true });
mkdirSync(work, { recursive: true });

const ps = (script) => execFileSync('powershell', ['-NoProfile', '-NonInteractive', '-Command', script], { stdio: 'inherit' });

// 1. A 256px PNG-in-ICO icon for the exe.
const png256 = join(work, 'icon256.png');
ps(`Add-Type -AssemblyName System.Drawing; $s=[System.Drawing.Image]::FromFile('${join(root, 'build', 'icon.png')}'); $b=New-Object System.Drawing.Bitmap 256,256; $g=[System.Drawing.Graphics]::FromImage($b); $g.InterpolationMode='HighQualityBicubic'; $g.DrawImage($s,0,0,256,256); $b.Save('${png256}'); $g.Dispose(); $b.Dispose(); $s.Dispose()`);
const png = readFileSync(png256);
const ico = Buffer.alloc(22);
ico.writeUInt16LE(0, 0); ico.writeUInt16LE(1, 2); ico.writeUInt16LE(1, 4);
ico.writeUInt8(0, 6); ico.writeUInt8(0, 7); ico.writeUInt8(0, 8); ico.writeUInt8(0, 9);
ico.writeUInt16LE(1, 10); ico.writeUInt16LE(32, 12); ico.writeUInt32LE(png.length, 14); ico.writeUInt32LE(22, 18);
const icoPath = join(work, 'icon.ico');
writeFileSync(icoPath, Buffer.concat([ico, png]));

// 2. Compile the installer.
const fw = 'C:/Windows/Microsoft.NET/Framework64/v4.0.30319';
const stub = join(work, 'stub.exe');
execFileSync(join(fw, 'csc.exe'), [
  '/nologo', '/target:winexe', '/optimize+', `/out:${stub}`,
  `/win32icon:${icoPath}`, `/win32manifest:${join(here, 'app.manifest')}`,
  `/resource:${join(here, 'ui.xaml')},ui.xaml`,
  `/resource:${png256},icon.png`,
  `/resource:${join(root, 'build', 'license.txt')},license.txt`,
  ...['WPF/PresentationFramework.dll', 'WPF/PresentationCore.dll', 'WPF/WindowsBase.dll', 'System.Xaml.dll', 'System.IO.Compression.dll',
    'System.IO.Compression.FileSystem.dll', 'System.Windows.Forms.dll', 'Microsoft.CSharp.dll', 'System.Core.dll'].map((r) => `/r:${join(fw, r)}`),
  join(here, 'Setup.cs'),
], { stdio: 'inherit' });

// 3. Zip the app.
const zip = join(work, 'app.zip');
ps(`Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::CreateFromDirectory('${unpacked}', '${zip}', [System.IO.Compression.CompressionLevel]::Optimal, $false)`);

// 4. stub + zip + [length][magic].
const out = join(root, 'release', `BitChord-Installer-${version}.exe`);
const trailer = Buffer.alloc(16);
trailer.writeBigInt64LE(BigInt(statSync(zip).size), 0);
trailer.write('BCPAYLD1', 8, 'ascii');
const w = createWriteStream(out);
for (const part of [stub, zip]) await new Promise((res, rej) => createReadStream(part).on('error', rej).on('end', res).pipe(w, { end: false }));
w.end(trailer);
await new Promise((res) => w.on('finish', res));
console.log(`Built ${out} (${(statSync(out).size / 1048576).toFixed(1)} MB)`);
