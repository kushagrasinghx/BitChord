package app

import (
	"syscall"

	"github.com/egoist/mygo/ui"
)

// readAccentRamp reads the shades of the accent Windows made for its own
// apps, which WinUI's accent colors are, from Explorer's AccentPalette.
func readAccentRamp() (accentRamp, bool) {
	path, _ := syscall.UTF16PtrFromString(`Software\Microsoft\Windows\CurrentVersion\Explorer\Accent`)
	var k syscall.Handle
	if syscall.RegOpenKeyEx(syscall.HKEY_CURRENT_USER, path, 0, syscall.KEY_READ, &k) != nil {
		return accentRamp{}, false
	}
	defer syscall.RegCloseKey(k)
	name, _ := syscall.UTF16PtrFromString("AccentPalette")
	var buf [32]byte
	var typ uint32
	n := uint32(len(buf))
	if syscall.RegQueryValueEx(k, name, nil, &typ, &buf[0], &n) != nil || typ != syscall.REG_BINARY {
		return accentRamp{}, false
	}
	return parseAccentPalette(buf[:n])
}

// parseAccentPalette reads AccentPalette's eight colors, four bytes each in
// the order red, green, blue and an unused one: the seven shades, lightest
// first, then one Windows keeps for itself.
func parseAccentPalette(b []byte) (accentRamp, bool) {
	var r accentRamp
	if len(b) < 4*len(r) {
		return r, false
	}
	for i := range r {
		r[i] = ui.RGB(b[4*i], b[4*i+1], b[4*i+2])
	}
	return r, true
}
