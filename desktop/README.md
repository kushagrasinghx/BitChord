# wavr Desktop (macOS, Windows & Linux)

Compose Multiplatform desktop app (`:desktop`) for **wavr** — maximizing reuse of `:shared` (YouTube Music client, InnerTubeX + NewPipe stream resolver, 27-provider word-synced lyrics engine, Spotify playlist importer, QueueBuilder) and `:sharedUi` (`SyncedLyricsPanel`, `PlaybackPosition`, Haze glass frost).

## Design
- **Obsidian (Dark):** pure obsidian black (`#09090B`) with warm champagne (`#D8C3A5` / `#EAD9BE`) accents.
- **Bone (Light):** warm cream (`#F6F3EC`) with deep charcoal ink (`#141413`) and champagne-bronze accents.
- **Zero purple/violet** anywhere.
- Editorial **Newsreader** serif-italic `"wavr"` wordmark.
- **Fanned 3D Coverflow Album Carousel** on Home + **Tight Edge-to-Edge Square Album Art Grid** on Library (`Albums | Playlists` pill toggle, search bar, sort & column density controls) + **Floating Frosted Glass Bottom Bar**.

## Running locally (no Android SDK required)

Requires **JDK 17+** and **mpv** (`brew install mpv` on macOS, `winget install mpv.net` on Windows, `sudo apt install mpv` on Linux):

```bash
./gradlew :desktop:run
```

## Packaging

```bash
# Runnable Uber JAR for current OS
./gradlew :desktop:packageUberJarForCurrentOS

# Native installers (on matching OS or via GitHub Actions `.github/workflows/desktop.yml`)
./gradlew :desktop:packageDmg   # macOS
./gradlew :desktop:packageMsi   # Windows
./gradlew :desktop:packageDeb   # Linux
```

## License & Credits

Released under **GNU General Public License v3.0 (GPL-3.0)** — see root `LICENSE`.
Based on [BitChord](https://github.com/kushagrasinghx/BitChord) by kushagrasinghx.

## Credit

Desktop build by Krishna Vijay.
