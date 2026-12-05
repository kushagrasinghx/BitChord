#!/usr/bin/env bash
# BitChord for Linux: installs for this user into ~/.local, adds it to the
# app menu, and puts an uninstaller beside it. Run from the extracted folder:
#   bash install.sh
set -euo pipefail

APP="BitChord"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST="${XDG_DATA_HOME:-$HOME/.local/share}/bitchord"
BIN="$HOME/.local/bin"
APPS="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
ICONS="${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor/512x512/apps"

bold=$'\e[1m'; dim=$'\e[2m'; red=$'\e[38;5;203m'; green=$'\e[38;5;114m'; reset=$'\e[0m'
step() { printf "  ${red}●${reset} %s\n" "$1"; }
done_() { printf "  ${green}✓${reset} %s\n" "$1"; }

clear 2>/dev/null || true
printf "\n  ${bold}${red}♫  BitChord${reset}${bold} for Linux${reset}\n"
printf "  ${dim}YouTube Music and Spotify, in a beautiful player.${reset}\n\n"
printf "  Installs to ${bold}%s${reset}\n\n" "$DEST"

if [[ ! -f "$HERE/app/bitchord" ]]; then
  printf "  ${red}Run this from the extracted BitChord folder (the one with app/ in it).${reset}\n\n"; exit 1
fi

if pgrep -x bitchord >/dev/null 2>&1; then
  step "Closing BitChord"
  pkill -x bitchord || true; sleep 1
fi

step "Copying BitChord"
rm -rf "$DEST"
mkdir -p "$DEST" "$BIN" "$APPS" "$ICONS"
cp -a "$HERE/app/." "$DEST/"
cp "$HERE/uninstall.sh" "$DEST/uninstall.sh"
chmod +x "$DEST/bitchord" "$DEST/uninstall.sh" "$DEST/chrome_crashpad_handler" 2>/dev/null || true
find "$DEST" -name '*.so*' -exec chmod +x {} + 2>/dev/null || true
done_ "Copied"

# Chromium's sandbox helper must be owned by root with the setuid bit; without
# it (no sudo), BitChord runs with --no-sandbox, as many Linux Electron apps do.
FLAGS=""
step "Setting up the sandbox (asks for your password once)"
if command -v sudo >/dev/null 2>&1 && sudo -v 2>/dev/null; then
  sudo chown root:root "$DEST/chrome-sandbox" && sudo chmod 4755 "$DEST/chrome-sandbox"
  done_ "Sandbox ready"
else
  FLAGS=" --no-sandbox"
  printf "  ${dim}Skipped: BitChord will run without Chromium's sandbox.${reset}\n"
fi

step "Adding BitChord to your apps"
cp "$DEST/resources/app.asar.unpacked/build/icon.png" "$ICONS/bitchord.png" 2>/dev/null || cp "$HERE/icon.png" "$ICONS/bitchord.png"
cat > "$BIN/bitchord" <<LAUNCH
#!/usr/bin/env bash
exec "$DEST/bitchord"$FLAGS "\$@"
LAUNCH
chmod +x "$BIN/bitchord"
cat > "$APPS/bitchord.desktop" <<DESKTOP
[Desktop Entry]
Name=$APP
GenericName=Music Player
Comment=YouTube Music and Spotify, in a beautiful player
Exec="$BIN/bitchord" %U
Icon=bitchord
Terminal=false
Type=Application
Categories=Audio;AudioVideo;Player;
Keywords=music;player;youtube;spotify;lyrics;
StartupWMClass=BitChord
Actions=Uninstall;

[Desktop Action Uninstall]
Name=Uninstall BitChord
Exec=bash "$DEST/uninstall.sh" --gui
DESKTOP
chmod +x "$APPS/bitchord.desktop"
update-desktop-database "$APPS" >/dev/null 2>&1 || true
gtk-update-icon-cache -q "${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor" >/dev/null 2>&1 || true
done_ "In your app menu"

printf "\n  ${bold}${green}BitChord is installed.${reset}\n"
printf "  Open it from your apps, or run ${bold}bitchord${reset}.\n"
printf "  ${dim}To remove it: bash %s/uninstall.sh${reset}\n\n" "$DEST"

read -r -p "  Open BitChord now? [Y/n] " answer || true
if [[ ! "${answer:-y}" =~ ^[Nn] ]]; then
  nohup "$BIN/bitchord" >/dev/null 2>&1 &
fi
