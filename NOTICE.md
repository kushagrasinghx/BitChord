# Notices

wavr is free software, released under the GNU General Public License v3.0 (see the LICENSE file).

## Copyright

- Copyright (C) 2026 Kushagra Singh (kushagrasinghx) and BitChord contributors. wavr is a modified version of [BitChord](https://github.com/kushagrasinghx/BitChord). The shared player code (`shared`, `sharedUi`) and the Android app are BitChord code, used under GPL-3.0.
- Modifications Copyright (C) 2026 flamex111 and the wavr contributors: the wavr interface and brand, Spotify login and playlist import, the Classipod interface, and the changes applied by the `Build wavr APK` workflow.
- The Windows desktop module (branch `desktop-krishna`, `desktop/`) is the work of Krishna Vijay. It is not merged into this branch and is published separately under the same GPL-3.0 licence.

- The Poster player style is adapted from the Poster style in [ReChord](https://github.com/dabestakoh/ReChord) (GPL-3.0), itself based on the Poster concept from Mochy Music by @realidkroo (GPL-3.0); wavr's implementation is its own subset against wavr's player controls, with no SF Pro fonts. See NOTICE.md.

## Fonts and bundled components

- Vazirmatn font: SIL Open Font License 1.1. The licence text is in `sharedUi/src/commonMain/composeResources/files/OFL-Vazirmatn.txt`.
- Newsreader fonts (used by the Windows desktop module): SIL Open Font License 1.1, Copyright the Newsreader Project Authors (Production Type). The licence text ships with the desktop branch.
- SF Pro Display font files are inherited from the upstream BitChord project. They are Apple's fonts and are not covered by the GPL or the OFL. They are being replaced.
- Signalsmith Linear and Signalsmith Stretch (native audio code): see `native/third_party/*/LICENSE.txt`.
- DSD/DST decoder (`app/src/main/cpp/dsd/dst`): LGPL-2.1, see its NOTICE.md and COPYING.LGPL-2.1.
- mpv is used by the Windows build as a separate program the user installs. It is not bundled.
- The Tidal/Qobuz session reminders (`LosslessReminders`, `LosslessReminderAlarms`) and the live-album-art / video-lyrics clock approach are ported from [Laya](https://github.com/impin2rex/Laya) (GPL-3.0) and adapted to wavr.
- The song-change artwork dissolve (`SongChangeReveal`) and the "Hide AI songs" filter (`AiSongs`) are ported from [Laya](https://github.com/impin2rex/Laya) (GPL-3.0) and adapted to wavr.
- Live album art follows the Live Album Cover approach of [Lyricify](https://github.com/WXRIW/Lyricify-App) by WXRIW / XY Wang (CC BY-SA 4.0): Apple Music album-level motion artwork (`editorialVideo`) first, then Spotify Canvas, then a loop of the official video. Lyricify's exact Live Album Cover code is not open source; wavr's implementation is its own, adapted from that approach and from the Apache-2.0 [Lyricify-Backgrounds](https://github.com/WXRIW/Lyricify-Backgrounds) dynamic-cover idea.
- Hide AI songs uses the community list [AiSList](https://github.com/Override92/AiSList) (aisloplist.com), licensed CC BY-NC 4.0. The list is downloaded at run time and is not bundled with the app.

wavr is not affiliated with YouTube, Google, Spotify or Tidal.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

Source code: https://github.com/flamex111/wavr

## Desktop Automix (beta) credits

- The Automix beat and tempo analysis in the desktop app is ported from BitChord-Desktop-Revived and BitChord (GPL-3.0), https://github.com/kushagrasinghx/BitChord . The Automix model files are downloaded from the BitChord v1.10 release. No separate licence is stated for the model files, so they are treated as covered by the BitChord GPL-3.0 licence.
- The transition design is modeled on Orchard by SFG545 and Julian-FF2000 (AGPL-3.0), https://github.com/SFG5453/Orchard . AGPL-3.0 and GPL-3.0 are compatible for combined works.
- ONNX Runtime 1.20.0 (MIT licence, Copyright (c) Microsoft Corporation), https://github.com/microsoft/onnxruntime , is used to run the model.
