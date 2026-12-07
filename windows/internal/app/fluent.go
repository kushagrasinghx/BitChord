package app

import (
	"sync/atomic"

	"github.com/egoist/mygo/ui"
)

// The colors of Windows 11's Fluent design, as WinUI's theme resources
// give them (docs/design-reference/fluent.md says where from), for the
// dark and the light appearance.
type fluentColors struct {
	textPrimary, textSecondary, textTertiary ui.Color
	textOnAccent                             ui.Color
	controlFill, controlFillHover            ui.Color
	controlFillPressed                       ui.Color
	controlStroke                            ui.Color
	subtleSecondary, subtleTertiary          ui.Color
	divider                                  ui.Color
	solidBase, solidTertiary                 ui.Color
	focusOuter                               ui.Color
	critical, caution, success               ui.Color
	// flyoutFill is what AcrylicInAppFillColorDefault falls back to
	// where no acrylic shows, under menus and popovers edged with
	// flyoutStroke; surfaceStroke edges dialogs.
	flyoutFill, flyoutStroke, surfaceStroke ui.Color
	// shadow is the key shadow of Fluent's elevation: 14% black in the
	// light, 26% in the dark.
	shadow ui.Color
	// cardStroke edges cards and the page's layer; layerAlt is the top of
	// a dialog, over solidBase at its foot.
	cardStroke, layerAlt ui.Color
	// controlStrongFill is the rail of sliders and the track of progress;
	// controlStrongStroke edges a switch that's off and the foot of fields;
	// controlAltSecondary … controlAltQuarternary fill a switch that's off,
	// as it rests, is hovered and is pressed, the last also pictures of
	// people.
	controlStrongFill, controlStrongStroke                         ui.Color
	controlAltSecondary, controlAltTertiary, controlAltQuarternary ui.Color
	// inputActive fills a field with the focus. controlStrokeSecondary is
	// the edge of a button's elevation, at its top in the dark and its foot
	// in the light; onAccentStroke and onAccentStrokeSecondary are an accent
	// button's, whose edge is at its foot.
	inputActive, controlStrokeSecondary     ui.Color
	onAccentStroke, onAccentStrokeSecondary ui.Color
	// textOnAccentSecondary is an accent button's label as it's pressed.
	textOnAccentSecondary ui.Color
	// cardFill fills cards, as the settings' rows.
	cardFill ui.Color
	// controlSolidFill is the disc of a slider's thumb.
	controlSolidFill ui.Color
	// What disabled controls take: their text, an accent fill, the edge of
	// a switch that's off, and the knob of one that's on.
	textDisabled, accentDisabled, strongStrokeDisabled, textOnAccentDisabled ui.Color
	controlFillDisabled                                                      ui.Color
}

// Fluent's corner radii: ControlCornerRadius for buttons, rows, fields and
// small covers, OverlayCornerRadius for cards, artwork, popovers and
// dialogs.
const (
	radiusControl = 4
	radiusOverlay = 8
)

// Fluent's type ramp, in DIPs, and the two weights it uses.
const (
	typeCaption    = 12
	typeBody       = 14
	typeBodyLarge  = 18
	typeSubtitle   = 20
	typeTitle      = 28
	typeTitleLarge = 40
	typeDisplay    = 68

	weightRegular  = 400
	weightSemibold = 600
)

// fluentSmoke dims the window behind a dialog, SmokeFillColorDefault.
var fluentSmoke = argb("#4D000000")

var fluentDark = fluentColors{
	textPrimary:             argb("#FFFFFFFF"),
	textSecondary:           argb("#C5FFFFFF"),
	textTertiary:            argb("#87FFFFFF"),
	textOnAccent:            argb("#FF000000"),
	controlFill:             argb("#0FFFFFFF"),
	controlFillHover:        argb("#15FFFFFF"),
	controlFillPressed:      argb("#08FFFFFF"),
	controlStroke:           argb("#12FFFFFF"),
	subtleSecondary:         argb("#0FFFFFFF"),
	subtleTertiary:          argb("#0AFFFFFF"),
	divider:                 argb("#15FFFFFF"),
	solidBase:               argb("#FF202020"),
	solidTertiary:           argb("#FF282828"),
	focusOuter:              argb("#FFFFFFFF"),
	critical:                argb("#FFFF99A4"),
	caution:                 argb("#FFFCE100"),
	success:                 argb("#FF6CCB5F"),
	flyoutFill:              argb("#FF2C2C2C"),
	flyoutStroke:            argb("#33000000"),
	surfaceStroke:           argb("#66757575"),
	shadow:                  argb("#42000000"),
	cardStroke:              argb("#19000000"),
	layerAlt:                argb("#0DFFFFFF"),
	controlStrongFill:       argb("#8BFFFFFF"),
	controlStrongStroke:     argb("#8BFFFFFF"),
	controlAltSecondary:     argb("#19000000"),
	controlAltTertiary:      argb("#0BFFFFFF"),
	controlAltQuarternary:   argb("#12FFFFFF"),
	inputActive:             argb("#B31E1E1E"),
	controlStrokeSecondary:  argb("#18FFFFFF"),
	onAccentStroke:          argb("#14FFFFFF"),
	onAccentStrokeSecondary: argb("#23000000"),
	textOnAccentSecondary:   argb("#80000000"),
	cardFill:                argb("#0DFFFFFF"),
	controlSolidFill:        argb("#FF454545"),
	textDisabled:            argb("#5DFFFFFF"),
	accentDisabled:          argb("#28FFFFFF"),
	strongStrokeDisabled:    argb("#28FFFFFF"),
	textOnAccentDisabled:    argb("#87FFFFFF"),
	controlFillDisabled:     argb("#0BFFFFFF"),
}

var fluentLight = fluentColors{
	textPrimary:             argb("#E4000000"),
	textSecondary:           argb("#9E000000"),
	textTertiary:            argb("#72000000"),
	textOnAccent:            argb("#FFFFFFFF"),
	controlFill:             argb("#B3FFFFFF"),
	controlFillHover:        argb("#80F9F9F9"),
	controlFillPressed:      argb("#4DF9F9F9"),
	controlStroke:           argb("#0F000000"),
	subtleSecondary:         argb("#09000000"),
	subtleTertiary:          argb("#06000000"),
	divider:                 argb("#0F000000"),
	solidBase:               argb("#FFF3F3F3"),
	solidTertiary:           argb("#FFF9F9F9"),
	focusOuter:              argb("#E4000000"),
	critical:                argb("#FFC42B1C"),
	caution:                 argb("#FF9D5D00"),
	success:                 argb("#FF0F7B0F"),
	flyoutFill:              argb("#FFFCFCFC"),
	flyoutStroke:            argb("#0F000000"),
	surfaceStroke:           argb("#66757575"),
	shadow:                  argb("#24000000"),
	cardStroke:              argb("#0F000000"),
	layerAlt:                argb("#FFFFFFFF"),
	controlStrongFill:       argb("#72000000"),
	controlStrongStroke:     argb("#72000000"),
	controlAltSecondary:     argb("#06000000"),
	controlAltTertiary:      argb("#0F000000"),
	controlAltQuarternary:   argb("#18000000"),
	inputActive:             argb("#FFFFFFFF"),
	controlStrokeSecondary:  argb("#29000000"),
	onAccentStroke:          argb("#14FFFFFF"),
	onAccentStrokeSecondary: argb("#66000000"),
	textOnAccentSecondary:   argb("#B3FFFFFF"),
	cardFill:                argb("#B3FFFFFF"),
	controlSolidFill:        argb("#FFFFFFFF"),
	textDisabled:            argb("#5C000000"),
	accentDisabled:          argb("#37000000"),
	strongStrokeDisabled:    argb("#37000000"),
	textOnAccentDisabled:    argb("#FFFFFFFF"),
	controlFillDisabled:     argb("#4DF9F9F9"),
}

// fluentFont is Windows 11's typeface, Segoe UI Variable, at its optical
// size for text, then Segoe UI where it is missing, then the system's.
const fluentFont = "Segoe UI Variable Text, Segoe UI, system-ui"

// argb reads a color the way XAML writes one, #AARRGGBB: ui.Hex would take
// its first two digits for red.
func argb(s string) ui.Color {
	return ui.Hex("#" + s[3:] + s[1:3])
}

// accentRamp holds the shades Windows makes of the accent, lightest
// first: Light3, Light2, Light1, the accent, then Dark1, Dark2 and Dark3.
type accentRamp [7]ui.Color

// fill is what accent buttons and checked controls are filled with
// (AccentFillColorDefault): Light2 in the dark, Dark1 in the light.
func (r accentRamp) fill(dark bool) ui.Color {
	if dark {
		return r[1]
	}
	return r[4]
}

// text is the accent as text and links take it (AccentTextFillColorPrimary):
// Light3 in the dark, Dark2 in the light.
func (r accentRamp) text(dark bool) ui.Color {
	if dark {
		return r[0]
	}
	return r[5]
}

// rampOf makes the shades of base where Windows gives none, close to its.
func rampOf(base ui.Color) accentRamp {
	white, black := ui.RGB(255, 255, 255), ui.RGB(0, 0, 0)
	return accentRamp{
		base.MixOklab(white, 0.6), base.MixOklab(white, 0.4), base.MixOklab(white, 0.2),
		base,
		base.MixOklab(black, 0.15), base.MixOklab(black, 0.3), base.MixOklab(black, 0.45),
	}
}

// brandAccent is BitChord's red, the accent where Windows has none.
var brandAccent = ui.Oklch(0.6, 0.21, 24)

var accentCache atomic.Pointer[accentRamp]

// systemAccent returns the shades of the desktop's accent, read once
// until forgetAccent.
func systemAccent() accentRamp {
	if r := accentCache.Load(); r != nil {
		return *r
	}
	r, ok := readAccentRamp()
	if !ok {
		r = rampOf(brandAccent)
	}
	accentCache.Store(&r)
	return r
}

// forgetAccent has the accent read again, once the desktop's changed.
func forgetAccent() { accentCache.Store(nil) }
