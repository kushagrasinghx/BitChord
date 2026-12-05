# Offline library

BitChord's Offline Library is available from the Library tab whether or not a
network connection is present. It brings together downloaded tracks, audio
files indexed on the device, and audio-cache entries that are complete on disk.
Incomplete stream-cache entries are excluded because they may still need the
network to play. Duplicate tracks are shown once.

The existing player handles these local tracks; no conversion or export step is
required. Device playlists remain available from the library's Playlists tab.

## Lyrics and translations

With **Settings → Appearance → Save lyrics with downloads** on (the default), a
download also keeps the lyrics lookup it makes. The plain LRC, the word-synced
LRC when the source provides one, the source name and the line timings are saved
in an app-private store under `noBackupFilesDir/downloaded-lyrics`, keyed by the
track's video ID. The player reads that record before the audio file's embedded
lyrics and before the network, so a container with no lyrics field (for example
HLS) or a file exported to a format without one still shows its words offline.

The same record keeps the translation for the language chosen in
**Settings → Appearance → Translation language**. The download makes one
best-effort request with an eight-second limit; it never turns a successful audio
download into a failure. Because the translation lives beside the download rather
than only in the shared translation cache, it survives cache trimming and the
translate button works with the connection off.

The shared translation cache remains a 32 MiB least-recently-used cache for
everything played online. The per-download store is not evicted; it follows the
download and is removed when the download is deleted through BitChord. Clearing
app data or uninstalling BitChord removes it too. Neither the lyrics nor the
translation are written into the public music file or a separate export.
Downloads made before this store existed keep working from their embedded
lyrics; their translation is fetched on demand when online.

Turning the setting off stops both the lyrics lookup and the best-effort
translation request. Existing records are kept until their download is deleted.

## Explicit offline mode

Settings → Downloads → **Offline mode** blocks new requests through BitChord's
shared network transport, image loader, source modules, and dedicated
catalogue/scrobbling clients. Local playback and the Offline Library remain
available. Turn the setting off to resume online features. The switch does not
cancel an already-open WebView or an established live connection. The Offline
Library does not require this switch; it can be opened directly whenever the
network is unavailable.
