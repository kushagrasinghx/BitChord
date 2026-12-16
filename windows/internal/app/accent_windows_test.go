package app

import (
	"testing"

	"github.com/egoist/mygo/ui"
)

// AccentPalette's bytes come out as the seven shades, red first and
// lightest first, so dark pages fill with Light2 and light ones with Dark1.
func TestParseAccentPalette(t *testing.T) {
	// Windows 11's red accent, as Explorer stores it.
	b := []byte{
		0xfa, 0xa6, 0x83, 0x00, 0xf3, 0x80, 0x64, 0x00, 0xe7, 0x3d, 0x2e, 0x00, 0xe2, 0x24, 0x1a, 0x00,
		0xc2, 0x1c, 0x14, 0x00, 0x9a, 0x12, 0x0d, 0x00, 0x6b, 0x06, 0x05, 0x00, 0x88, 0x17, 0x98, 0x00,
	}
	r, ok := parseAccentPalette(b)
	if !ok {
		t.Fatal("parseAccentPalette refused 32 bytes")
	}
	if got, want := r.fill(true), ui.Hex("#f38064"); got != want {
		t.Errorf("dark fill = %v, want Light2 %v", got, want)
	}
	if got, want := r.fill(false), ui.Hex("#c21c14"); got != want {
		t.Errorf("light fill = %v, want Dark1 %v", got, want)
	}
	if _, ok := parseAccentPalette(b[:20]); ok {
		t.Error("parseAccentPalette took a palette too short for seven shades")
	}
}
