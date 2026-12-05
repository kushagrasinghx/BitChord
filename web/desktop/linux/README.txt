BitChord for Linux (Ubuntu 22.04 and later, 64-bit)

Install
  1. Extract this archive:   tar xzf BitChord-*-linux-x64.tar.gz
  2. Open the folder:        cd BitChord-*-linux-x64
  3. Run the installer:      bash install.sh

BitChord then appears in your app menu. It installs for your user only, in
~/.local/share/bitchord. The installer asks for your password once to set up
Chromium's sandbox; you can skip that.

Uninstall
  Right-click BitChord in the app menu and choose "Uninstall BitChord", or run:
  bash ~/.local/share/bitchord/uninstall.sh

Sign-in uses your default browser (Brave, Chrome, Chromium, Edge, Vivaldi or
Firefox). The tray icon needs AppIndicator support, which Ubuntu has built in.
