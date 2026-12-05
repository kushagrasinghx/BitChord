#!/usr/bin/env bash
# Removes BitChord. Your settings and downloads stay in ~/.config/BitChord
# unless you choose to remove them too.
set -uo pipefail

DEST="${XDG_DATA_HOME:-$HOME/.local/share}/bitchord"
APPS="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
ICON="${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor/512x512/apps/bitchord.png"
CONFIG="${XDG_CONFIG_HOME:-$HOME/.config}/BitChord"

ask() {
  if [[ "${1:-}" == "--gui" ]] && command -v zenity >/dev/null 2>&1; then
    zenity --question --title="Uninstall BitChord" --text="$2" --ok-label="${3:-Uninstall}" --cancel-label="Cancel" 2>/dev/null
  else
    read -r -p "$2 [y/N] " a; [[ "$a" =~ ^[Yy] ]]
  fi
}

mode="${1:-}"
ask "$mode" "Remove BitChord from this computer?" || exit 0
pkill -x bitchord 2>/dev/null; sleep 1
removeData=0
ask "$mode" "Also remove your BitChord settings, sign-ins and downloaded songs?" "Remove Everything" && removeData=1

rm -f "$HOME/.local/bin/bitchord" "$APPS/bitchord.desktop" "$ICON"
update-desktop-database "$APPS" >/dev/null 2>&1 || true
[[ $removeData == 1 ]] && rm -rf "$CONFIG"
# The folder last: this script lives in it.
if [[ -O "$DEST/chrome-sandbox" ]] || [[ ! -e "$DEST/chrome-sandbox" ]]; then rm -rf "$DEST"; else sudo rm -rf "$DEST" 2>/dev/null || rm -rf "$DEST"; fi

if [[ "$mode" == "--gui" ]] && command -v zenity >/dev/null 2>&1; then
  zenity --info --title="BitChord" --text="BitChord has been removed." 2>/dev/null
else
  echo "BitChord has been removed."
fi
