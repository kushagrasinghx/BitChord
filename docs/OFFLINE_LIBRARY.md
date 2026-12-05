# Offline library

BitChord's Offline Library is available from the Library tab whether or not a
network connection is present. It brings together downloaded tracks, audio
files indexed on the device, and audio-cache entries that are complete on disk.
Incomplete stream-cache entries are excluded because they may still need the
network to play. Duplicate tracks are shown once.

The existing player handles these local tracks; no conversion or export step is
required. Device playlists remain available from the library's Playlists tab.

## Lyrics and translations

Downloaded tracks keep their original lyrics in the audio file when the source
provides them. While a download is in progress, BitChord also attempts to
translate those lyrics to the selected app language. Successful translations
are stored in persistent app-private storage and can be loaded alongside the
downloaded lyrics without a connection. Translation is best-effort: if the
provider is unavailable during download, the original lyrics are still kept and
translation can be attempted later while online.

The translation cache is shared across tracks and capped at 32 MiB; least
recently used entries are removed first when space is needed. It is not part of
the public music file or a separate export.

## Explicit offline mode

Settings → Downloads → **Offline mode** blocks new requests through BitChord's
shared network transport, image loader, source modules, and dedicated
catalogue/scrobbling clients. Local playback and the Offline Library remain
available. Turn the setting off to resume online features. The switch does not
cancel an already-open WebView or an established live connection. The Offline
Library does not require this switch; it can be opened directly whenever the
network is unavailable.
