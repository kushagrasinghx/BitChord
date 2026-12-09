# libmpv for the libmpv decoder backend.

## Binaries

`app/src/main/jniLibs/<abi>/libmpv.so`, taken from the builds the
`mpv_audio_kit` Flutter package (and BeatBoss through it) bundles — the same
binaries, vendored directly so a native app has no Flutter plugin to go
through:

- https://github.com/ales-drnz/mpv_audio_kit/releases/download/libmpv-r27/libmpv_android-arm64-v8a.so
- .../libmpv_android-armeabi-v7a.so
- .../libmpv_android-x86_64.so

SHA-256 checked against that release's hook manifest
(`hook/build.dart` in `mpv_audio_kit` 0.8.0):

- arm64-v8a: `70a9d58cf2a56dd0fd389385efcbf719278cae796a5ee250c51a22ce740ee7e6`
- armeabi-v7a: `ba427db72afbfa4e7cc70e1cba84d58d23fa6871e4a71e4ecdface18f393f10b`
- x86_64: `c1d64c62e58cd9451b5885a97b871b81166693cad0c7f98fa890f87b2fde09e6`

mpv v0.42.0, built with the Android `audiotrack` audio driver (plus the
`audiotrack_read_insert` patch named in that package's `libmpv_licenses`).

## Header

`include/mpv/client.h` is mpv v0.42.0's own client header, unmodified, from
https://github.com/mpv-player/mpv/raw/v0.42.0/include/mpv/client.h
(API v2.6 — headers moved from `libmpv/` to `include/` upstream).

## Licence

mpv is GPL-2.0-or-later; BitChord is GPL-3.0, so the combination stays
GPL-3.0, exactly like the existing librempeg FFmpeg build (see
`native/ffmpeg/build.sh`). Keep it that way: do not swap in a build with
extra copyleft (AGPL) pieces.

## Bridge

`mpv_bridge.c` beside this file is the app's own JNI glue (see
`MpvEngine`), built by `app/src/main/cpp/CMakeLists.txt` as
`bitchord_mpv`, linked against the vendored `libmpv.so` per ABI. It owns no
threads: Kotlin drives it (`loadfile`, `seek`, properties) and drains its
event queue (`nativePollEvents`) off the existing position loops.
