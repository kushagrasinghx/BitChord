# NOVA MUSIC landing site

A standalone, responsive marketing landing page for NOVA MUSIC. It is intentionally isolated from the Android app and the existing web player so the landing-page work does not change playback code.

## Preview locally

Open `index.html` in a browser, or serve this folder with any static HTTP server.

## Deploy with Cloudflare Pages

Create a separate Cloudflare Pages project for this landing site:

- Connect repository: `novaoriginesports/BitChord`
- Production branch: `nova-music-branding` while reviewing; switch to `main` only after merging the approved work
- Root directory: `site`
- Build command: leave empty (static HTML; no build step)
- Build output directory: `.`

The download buttons currently point to this repository's GitHub Releases page. Publish a release with the signed APK before promoting the download link publicly.

## Notes

- The page uses inline CSS and JavaScript; no package installation is required.
- External Google Fonts and the Unsplash hero artwork require an internet connection.
- Keep product claims aligned with the actual app capabilities and the repository's GPL-3.0 licensing/attribution requirements.
