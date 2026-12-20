# Third-party notices — wavr Desktop bundled components

wavr Desktop is GPL-3.0 (a fork of BitChord, GPL-3.0). The desktop installers
bundle the following third-party component:

## mpv (media playback engine)

- Project: https://mpv.io · source: https://github.com/mpv-player/mpv
- License: GPLv2+ as built here (LGPLv2.1+ when built with -Dgpl=false).
  See `resources/licenses/mpv-Copyright.txt` inside the installed app.
  GPLv2+ is compatible with wavr's GPL-3.0 for combined distribution.
- Windows bundle: mpv-x86_64-20261207-git-afd386480c.7z from
  https://github.com/shinchiro/mpv-winbuild-cmake (automated builds of mpv
  master; build recipes in that repository provide the corresponding source).
  SHA-256: 891dd25ac674a7b7c05f460ed4256f6bf5eec2fca80fc61f844b87bff80b3879
- macOS bundle: mpv-arm64-0.40.0.tar.gz (self-contained build, Apple Silicon)
  from https://laboratory.stolendata.net/~djinn/mpv_osx/ (linked from
  https://mpv.io/installation/).
  SHA-256: 3170fb709defebaba33e9755297d70dc3562220541de54fc3d494a8309ef1260

The CI build downloads exactly these artifacts and verifies their SHA-256
before bundling; a mismatch fails the build. Users who prefer their own mpv
can ignore the bundled copy — MpvDiscovery also finds mpv on PATH or a custom
path set in Settings.
