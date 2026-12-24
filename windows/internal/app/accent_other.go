//go:build !windows

package app

// readAccentRamp finds no shades of an accent outside Windows.
func readAccentRamp() (accentRamp, bool) { return accentRamp{}, false }
