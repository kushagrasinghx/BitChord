package app

import (
	"fmt"
	"time"

	"github.com/egoist/mygo/ui"

	"bitchord/internal/player"
)

// palette holds the app's colors, for the light and the dark appearance.
type palette struct {
	dark     bool
	fluent   fluentColors
	bg       ui.Color // the content's background
	sidebar  ui.Color // under the sidebar where no material shows
	text     ui.Color
	muted    ui.Color
	faint    ui.Color
	hairline ui.Color
	// Subtle controls and rows, as WinUI's NavigationViewItem and
	// MenuFlyoutItem: hovered, SubtleFillColorSecondary; pressed, a little
	// less, SubtleFillColorTertiary; selected as hovered, and lighter again
	// when a selected one is hovered. hover also fills placeholders.
	hover, pressed          ui.Color
	selected, selectedHover ui.Color
	accent                  ui.Color // what accent buttons and checked controls fill with
	accentText              ui.Color // the accent as text takes it, readable on bg
	onAccent                ui.Color
	cardShade               ui.Color
}

// useFluent dresses the theme's own controls in Fluent's colors and type:
// left alone, they stay MyGo's, with its blue accent. Accent buttons fade a
// little under the pointer and more as they're pressed, as WinUI's do.
func useFluent(t *ui.Theme, p palette) {
	f := p.fluent
	t.Font, t.Radius = fluentFont, radiusControl
	t.Accent, t.AccentText = p.accent, p.onAccent
	t.AccentHover, t.AccentPressed = p.accent.Alpha(0.9), p.accent.Alpha(0.8)
	t.Surface, t.SurfaceHover, t.SurfacePressed = f.controlFill, f.controlFillHover, f.controlFillPressed
	t.Border = f.controlStroke
	t.Text, t.TextMuted = f.textPrimary, f.textSecondary
	t.Danger, t.Warning, t.Success = f.critical, f.caution, f.success
	t.Focus = f.focusOuter
}

// paletteFor returns the app's colors for the theme's appearance: Windows
// 11's, in the desktop's accent. The page is the layer WinUI lays over the
// Mica the sidebar shows, opaque so that what scrolls under its bars fades.
func paletteFor(t *ui.Theme) palette {
	f, shade := fluentLight, ui.RGBA(0, 0, 0, 0.16)
	if t.Dark {
		f, shade = fluentDark, ui.RGBA(0, 0, 0, 0.45)
	}
	accent := systemAccent()
	return palette{
		dark:          t.Dark,
		fluent:        f,
		bg:            f.solidTertiary,
		sidebar:       f.solidBase,
		text:          f.textPrimary,
		muted:         f.textSecondary,
		faint:         f.textTertiary,
		hairline:      f.divider,
		hover:         f.subtleSecondary,
		pressed:       f.subtleTertiary,
		selected:      f.subtleSecondary,
		selectedHover: f.subtleTertiary,
		accent:        accent.fill(t.Dark),
		accentText:    accent.text(t.Dark),
		onAccent:      f.textOnAccent,
		cardShade:     shade,
	}
}

// iconButton is a borderless button showing an icon, which a soft circle
// marks under the pointer and which gives a little as it is pressed.
func iconButton(c *ui.Context, icon *ui.SVG, size float32, color ui.Color, label string) ui.Element {
	b := roundButton(c, size, color, label)
	b.Children(func() { ui.Icon(c, icon).Size(size, size) })
	return b
}

// playButton is the icon button that plays and pauses, its icon turning
// from one into the other.
func playButton(c *ui.Context, playing bool, size float32, color ui.Color) ui.Element {
	b := roundButton(c, size, color, T("Play/Pause")).Radius(999)
	b.Children(func() { playPause(c, b, playing, size) })
	return b
}

// playPause draws the icon of b, a button that plays and pauses: as it
// goes from one to the other, the icon going shrinks and fades as the one
// coming grows in, with a little spring.
func playPause(c *ui.Context, b ui.Element, playing bool, size float32) {
	to := float32(0)
	if playing {
		to = 1
	}
	v := b.AnimateTo("playing", to, ui.Animation{Spring: ui.SpringOptions{Duration: 340 * time.Millisecond, Bounce: 0.3}})
	ui.Box(c).Size(size, size).Children(func() {
		for _, icon := range []struct {
			svg   *ui.SVG
			shown float32
		}{{iconPlay, 1 - v}, {iconPause, v}} {
			if icon.shown <= 0.01 {
				continue
			}
			s := 0.4 + 0.6*icon.shown
			ui.Icon(c, icon.svg).Absolute().Top(0).Left(0).Size(size, size).Scale(s, s).Opacity(min(icon.shown, 1))
		}
	})
}

// fluentFast is how long a control takes to show it's hovered or pressed,
// WinUI's ControlFasterAnimationDuration.
var fluentFast = ui.Animation{Duration: 83 * time.Millisecond}

// roundButton is the button of iconButton, without its icon: a subtle
// button, as WinUI's, which a gray that shows on the page and on artwork
// alike fills under the pointer, less as it's pressed, when its icon dims.
func roundButton(c *ui.Context, size float32, color ui.Color, label string) ui.Element {
	b := ui.ButtonBase(c).Size(size+16, size+16).Center().Radius(radiusControl).Label(label)
	bg, fg := ui.Transparent, color
	switch {
	case b.Pressed():
		bg, fg = ui.RGBA(128, 128, 128, 0.08), color.Alpha(0.8)
	case b.Hovered():
		bg = ui.RGBA(128, 128, 128, 0.12)
	}
	b.Background(b.AnimateColor("bg", bg, fluentFast)).TextColor(b.AnimateColor("fg", fg, fluentFast))
	return b
}

// pillButton is a button filled with bg, over artwork, where WinUI's
// buttons wouldn't show: an icon and a label in fg, fading a little under
// the pointer and more as it's pressed.
func pillButton(c *ui.Context, icon *ui.SVG, label string, bg, fg ui.Color) ui.Element {
	b := fluentButton(c, icon, label)
	bgc, text := bg, fg
	switch {
	case b.Pressed():
		bgc, text = bg.Alpha(0.8), fg.Alpha(0.8)
	case b.Hovered():
		bgc = bg.Alpha(0.9)
	}
	return b.Background(b.AnimateColor("bg", bgc, fluentFast)).TextColor(b.AnimateColor("fg", text, fluentFast))
}

// accentButton is WinUI's AccentButton: filled with the accent, 90% of it
// under the pointer and 80% as it's pressed, when its label dims, edged
// with AccentControlElevationBorder, darker at its foot, but for as it's
// pressed. Disabled, it's gray, its label too.
func accentButton(c *ui.Context, icon *ui.SVG, label string, p palette, disabled bool) ui.Element {
	f := p.fluent
	b := fluentButton(c, icon, label).Disabled(disabled)
	bg, text := p.accent, p.onAccent
	switch {
	case disabled:
		bg, text = f.accentDisabled, f.textOnAccentDisabled
	case b.Pressed():
		bg, text = p.accent.Alpha(0.8), f.textOnAccentSecondary
	case b.Hovered():
		bg = p.accent.Alpha(0.9)
	}
	if !disabled && !b.Pressed() {
		b.Border(1, f.onAccentStroke).BorderLinearGradient(elevation(32, f.onAccentStrokeSecondary, f.onAccentStroke, false))
	}
	return b.Background(b.AnimateColor("bg", bg, fluentFast)).TextColor(b.AnimateColor("fg", text, fluentFast))
}

// standardButton is WinUI's standard button: ControlFillColorDefault on the
// page, Secondary under the pointer and Tertiary as it's pressed, when its
// label dims; edged with ControlElevationBorder, which takes a lighter top
// in the dark and a darker foot in the light, and as it's pressed with
// ControlStrokeColorDefault alone.
func standardButton(c *ui.Context, icon *ui.SVG, label string, p palette) ui.Element {
	return standardButtonOf(c, icon, label, p, false)
}

// textButton is a standard button of a label alone, disabled if disabled:
// ControlFillColorDisabled, its label in TextFillColorDisabled.
func textButton(c *ui.Context, label string, p palette, disabled bool) ui.Element {
	return standardButtonOf(c, nil, label, p, disabled)
}

func standardButtonOf(c *ui.Context, icon *ui.SVG, label string, p palette, disabled bool) ui.Element {
	f := p.fluent
	b := fluentButton(c, icon, label).Disabled(disabled)
	bg, text := f.controlFill, p.text
	switch {
	case disabled:
		bg, text = f.controlFillDisabled, f.textDisabled
	case b.Pressed():
		bg, text = f.controlFillPressed, p.muted
	case b.Hovered():
		bg = f.controlFillHover
	}
	b.Border(1, f.controlStroke)
	if !b.Pressed() && !disabled {
		b.BorderLinearGradient(elevation(32, f.controlStrokeSecondary, f.controlStroke, p.dark))
	}
	return b.Background(b.AnimateColor("bg", bg, fluentFast)).TextColor(b.AnimateColor("fg", text, fluentFast))
}

// fluentButton is the frame of WinUI's buttons, without their colors: 32
// tall, padded 11 at the sides, with corners of a control, holding an icon
// and a label in body text, centered.
func fluentButton(c *ui.Context, icon *ui.SVG, label string) ui.Element {
	b := ui.ButtonBase(c).Height(32).PaddingX(11).Gap(8).Radius(radiusControl).AlignItems(ui.Center).Justify(ui.Center)
	b.Children(func() {
		if icon != nil {
			ui.Icon(c, icon).Size(16, 16)
		}
		ui.Text(c, label).FontSize(typeBody).FontWeight(weightRegular).SingleLine()
	})
	return b
}

// elevation is the border of a control h tall, as WinUI's elevation
// brushes paint it: edge along one DIP at its top (top) or its foot,
// fading over two more into rest, which takes the other sides.
func elevation(h float32, edge, rest ui.Color, top bool) ui.LinearGradient {
	a, b := 1/h, 3/h
	if top {
		return ui.LinearGradient{Angle: 180, Stops: []ui.GradientStop{stop(edge, 0), stop(edge, a), stop(rest, b), stop(rest, 1)}}
	}
	return ui.LinearGradient{Angle: 180, Stops: []ui.GradientStop{stop(rest, 0), stop(rest, 1-b), stop(edge, 1-a), stop(edge, 1)}}
}

// stop is a color of a gradient at its place along it.
func stop(c ui.Color, at float32) ui.GradientStop { return ui.GradientStop{Color: c, At: at} }

// rowFill is what fills a subtle row, as WinUI's NavigationViewItem: b as
// it's hovered or pressed, and whether it's the one selected.
func rowFill(b ui.Element, p palette, selected bool) ui.Color {
	switch {
	case selected && b.Pressed():
		return p.selected
	case selected && b.Hovered():
		return p.selectedHover
	case selected:
		return p.selected
	case b.Pressed():
		return p.pressed
	case b.Hovered():
		return p.hover
	}
	return ui.Transparent
}

// textField dresses field, h tall, as WinUI's TextBox: ControlFillColor
// Default, Secondary under the pointer and InputActive with the focus;
// edged with ControlStrokeColorDefault over a foot of ControlStrongStroke,
// which, with the focus, is two DIPs of the accent.
func textField(field ui.Element, p palette, h float32, focused bool) ui.Element {
	f := p.fluent
	bg, foot, w := f.controlFill, f.controlStrongStroke, float32(1)
	switch {
	case focused:
		bg, foot, w = f.inputActive, p.accent, 2
	case field.Hovered():
		bg = f.controlFillHover
	}
	at := 1 - w/h
	return field.Radius(radiusControl).Background(bg).BorderWidth(1, 1, w, 1).
		BorderLinearGradient(ui.LinearGradient{Angle: 180, Stops: []ui.GradientStop{stop(f.controlStroke, 0), stop(f.controlStroke, at), stop(foot, at), stop(foot, 1)}})
}

// fluentTip shows s by e as WinUI's ToolTip does, as the pointer rests on
// it or the keyboard focus comes to it: SystemChromeMediumLow, edged with
// SurfaceStrokeColorFlyout, in caption type, padded 9 at the sides, 6 over
// it and 8 under, with corners of a control. It describes e to assistive
// technology, and returns it.
func fluentTip(c *ui.Context, e ui.Element, s string, p palette) ui.Element {
	f := p.fluent
	fill := ui.Hex("#f2f2f2")
	if p.dark {
		fill = ui.Hex("#2b2b2b")
	}
	ui.TooltipBase(c, e, func(tip ui.Element) {
		tip.AttachTo(e, ui.AnchorTop, ui.AnchorBottom).Margin(0, 0, 8, 0).MaxWidth(320).Padding(6, 9, 8, 9).
			Radius(radiusControl).Background(fill).Border(1, f.flyoutStroke).Shadow(0, 4, 8, 0, f.shadow).TextColor(p.text)
		tip.Children(func() { ui.Text(c, s).FontSize(typeCaption) })
	})
	return e.Description(s)
}

// textBox is WinUI's TextBox: a field 32 tall of body text, padded as
// TextControlThemePadding, dressed as textField says.
func textBox(c *ui.Context, value *string, p palette) ui.Element {
	in := ui.TextInputBase(c, value).Height(32).Padding(5, 10, 6, 10).FontSize(typeBody).TextColor(p.text)
	return textField(in, p, 32, in.Focused())
}

// fieldButton is a button inside a field, as AutoSuggestBox's delete and
// query buttons: subtle, 30 by 24, its icon 12 in secondary text.
func fieldButton(c *ui.Context, icon *ui.SVG, label string, p palette) ui.Element {
	b := ui.ButtonBase(c).Size(30, 24).Center().Radius(radiusControl).KeepFocus().FocusRing(false).Label(label)
	fg := p.muted
	if b.Pressed() {
		fg = p.faint
	}
	b.Background(rowFill(b, p, false)).TextColor(fg)
	b.Children(func() { ui.Icon(c, icon).Size(12, 12) })
	return b
}

// fluentSwitch is WinUI's ToggleSwitch: a track 40 by 20, outlined with
// ControlStrongStroke while off with a knob of secondary text, filled with
// the accent while on with a knob on it; the knob grows from 12 to 14
// under the pointer, and stretches to 17 as it's pressed.
func fluentSwitch(c *ui.Context, on *bool, disabled bool, p palette) ui.Element {
	f := p.fluent
	sw := ui.SwitchBase(c, on).Size(40, 20).Radius(10).Disabled(disabled).FocusRing(true)
	pos := sw.AnimateTo("on", b2f(*on), ui.Animation{Duration: 167 * time.Millisecond})
	offFill, offEdge, offKnob := f.controlAltSecondary, f.controlStrongStroke, f.textSecondary
	onFill, onKnob := p.accent, p.onAccent
	kw, kh := float32(12), float32(12)
	switch {
	case disabled:
		offFill, offEdge, offKnob = ui.Transparent, f.strongStrokeDisabled, f.textDisabled
		onFill, onKnob = f.accentDisabled, f.textOnAccentDisabled
	case sw.Pressed():
		offFill, onFill = f.controlAltQuarternary, p.accent.Alpha(0.8)
		kw, kh = 17, 14
	case sw.Hovered():
		offFill, onFill = f.controlAltTertiary, p.accent.Alpha(0.9)
		kw, kh = 14, 14
	}
	kw = sw.Animate("kw", kw, fluentFast.Duration)
	kh = sw.Animate("kh", kh, fluentFast.Duration)
	sw.Background(offFill.Mix(onFill, pos)).Border(1, offEdge.Mix(onFill, pos))
	// The knob's center goes from 10 to 30; stretched, it keeps clear of
	// the ends.
	x := min(max(10+20*pos-kw/2, 4), 36-kw) - 1
	sw.Children(func() {
		ui.Box(c).Absolute().Left(x).Top((18-kh)/2).Size(kw, kh).Radius(kh / 2).Background(offKnob.Mix(onKnob, pos)).PassThrough()
	})
	return sw
}

// contentDialog lays out a dialog as WinUI's ContentDialog: its title and
// body on LayerFillColorAlt, padded 24, and its buttons, sharing its width,
// in a foot of SolidBackgroundFillColorBase that a line of CardStroke
// parts from them; edged with SurfaceStroke, over SmokeFill.
func contentDialog(c *ui.Context, backdrop, panel ui.Element, p palette, title string, body, buttons func()) {
	f := p.fluent
	backdrop.Background(fluentSmoke)
	panel.Width(440).Radius(radiusOverlay).Clip().Background(f.solidBase).
		Border(1, f.surfaceStroke).Shadow(0, 32, 64, 0, f.shadow).
		Transition(ui.ElementTransition{Animation: &ui.Snappy, Colors: true, Enter: &ui.Motion{Scale: 1.05}, Exit: &ui.Motion{Scale: 1.05}})
	ui.Column(c).Padding(24).Gap(12).Background(f.layerAlt.Over(f.solidBase)).Children(func() {
		ui.Text(c, title).FontSize(typeSubtitle).FontWeight(weightSemibold)
		body()
	})
	ui.Row(c).Padding(24).Gap(8).BorderWidth(1, 0, 0, 0).BorderColor(f.cardStroke).Children(buttons)
}

// navRowHeight is the height of the rows of a sidebar, WinUI's
// NavigationViewItemOnLeftMinHeight; navIconBox is the width their icons
// center in, NavigationViewIconBoxWidth.
const (
	navRowHeight = 36
	navIconBox   = 40
)

// navRow dresses b as WinUI's NavigationViewItem: 36 tall, an icon box at
// its start and its label after, filled as rowFill says, its label in
// secondary text as it's pressed.
func navRow(c *ui.Context, b ui.Element, p palette, selected bool) ui.Element {
	b.Height(navRowHeight).PaddingEnd(8).Radius(radiusControl).AlignItems(ui.Center).Justify(ui.Start).FocusRing(false)
	fg := p.text
	if b.Pressed() {
		fg = p.muted
	}
	return b.Background(b.AnimateColor("bg", rowFill(b, p, selected), fluentFast)).TextColor(b.AnimateColor("fg", fg, fluentFast))
}

// menuRow dresses b as WinUI's MenuFlyoutItem, with the narrow padding
// menus opened by the pointer take: 11 at the sides, 30 tall, filled as
// rowFill says, highlighted as hovered.
func menuRow(b ui.Element, p palette, highlighted bool) ui.Element {
	b.Height(30).PaddingX(11).Gap(12).Radius(radiusControl).AlignItems(ui.Center).Justify(ui.Start)
	bg := rowFill(b, p, false)
	if highlighted && bg == ui.Transparent || b.FocusVisible() {
		bg = p.hover
	}
	return b.Background(bg).TextColor(p.text)
}

// flyout dresses panel as WinUI's MenuFlyoutPresenter: a fill where its
// acrylic would be, edged with SurfaceStrokeColorFlyout, with corners of
// an overlay and a flyout's shadow, its items 4 in from its edges and
// from each other.
func flyout(panel ui.Element, p palette) ui.Element {
	pop := popoverColors(p.dark)
	return panel.Padding(4).Gap(4).Radius(radiusOverlay).Background(pop.fill).Border(1, pop.edge).Shadow(0, 8, 16, 0, pop.shadow)
}

// navPill marks the selected item of a sidebar, as WinUI's NavigationView
// does: a bar of the accent 3 by 16 at its leading edge, which grows in
// as the item is chosen. b is the item.
func navPill(c *ui.Context, b ui.Element, p palette, selected bool) {
	to := float32(0)
	if selected {
		to = 1
	}
	v := b.AnimateTo("pill", to, ui.Animation{Spring: ui.SpringOptions{Duration: 250 * time.Millisecond, Bounce: 0}})
	if v <= 0.01 {
		return
	}
	ui.Box(c).Absolute().Left(0).Top((navRowHeight-16)/2).Size(3, 16).Radius(2).Background(p.accent).
		Scale(1, v).Opacity(min(v, 1)).PassThrough()
}

// cover shows an artwork, or a placeholder of the same size while it loads.
func (a *app) cover(c *ui.Context, url string, px int, size, radius float32) ui.Element {
	p := a.pal
	box := ui.Box(c).Size(size, size).Radius(radius).Center()
	bmp := bitmap(a.art.get(sized(url, px), false))
	in := artIn(box, bmp)
	if in < 1 {
		box.Background(p.hover)
	}
	box.Children(func() {
		if in < 1 {
			ui.Icon(c, iconNote).Size(size*0.3, size*0.3).TextColor(p.faint).Opacity(1 - in)
		}
		artImage(c, bmp, radius, in)
	})
	return box
}

// bitmap returns the cover of art, nil while it loads.
func bitmap(art *artwork) *ui.Bitmap {
	if art == nil {
		return nil
	}
	return art.bmp
}

// backdrop returns the blurred cover of art, nil while it loads.
func backdrop(art *artwork) *ui.Bitmap {
	if art == nil {
		return nil
	}
	return art.backdrop
}

// artFade is how an artwork fades in over its placeholder.
var artFade = ui.Animation{Duration: 320 * time.Millisecond}

// artIn returns how far bmp has faded in on el, the element that shows it
// or its placeholder: over a moment once it loads while el shows, and at
// once if it was ready as el first showed.
func artIn(el ui.Element, bmp *ui.Bitmap) float32 {
	if bmp == nil {
		return el.Jump("art", 0)
	}
	return el.AnimateTo("art", 1, artFade)
}

// artImage fills its parent with bmp, its corners rounded by radius, as
// far faded in as in.
func artImage(c *ui.Context, bmp *ui.Bitmap, radius, in float32) {
	if bmp == nil || in <= 0 {
		return
	}
	img := ui.Image(c, bmp).Absolute().Top(0).Left(0).Right(0).Bottom(0).Fit(ui.Cover).Radius(radius)
	if in < 1 {
		img.Opacity(in)
	}
}

// clock formats a duration as minutes and seconds.
func clock(d time.Duration) string {
	if d < 0 {
		d = 0
	}
	s := int(d.Round(time.Second) / time.Second)
	return fmt.Sprintf("%d:%02d", s/60, s%60)
}

// greeting returns what to say at this hour.
func greeting(now time.Time) string {
	switch h := now.Hour(); {
	case h < 5:
		return T("Good night")
	case h < 12:
		return T("Good morning")
	case h < 18:
		return T("Good afternoon")
	default:
		return T("Good evening")
	}
}

// bars draws n bars of an equalizer in r, from the levels of what plays,
// smoothed in st between frames; idle bars rest low.
type barState struct {
	h    [player.Bands]float32
	last time.Time
}

func (st *barState) step(now time.Time, target [player.Bands]float32, live bool) {
	dt := float32(now.Sub(st.last).Seconds())
	if st.last.IsZero() || dt > 0.2 {
		dt = 0.016
	}
	st.last = now
	for i := range st.h {
		tg := target[i]
		if !live {
			tg = 0
		}
		k := float32(18) // rises fast
		if tg < st.h[i] {
			k = 6 // falls slowly
		}
		st.h[i] += (tg - st.h[i]) * min(1, k*dt)
	}
}

// group returns the mean of bands [from, to).
func (st *barState) group(from, to int) float32 {
	var s float32
	for i := from; i < to; i++ {
		s += st.h[i]
	}
	return s / float32(to-from)
}

func drawBars(p *ui.Painter, r ui.Rect, st *barState, n int, color ui.Color, minH float32) {
	gap := r.W / float32(n) * 0.38
	w := (r.W - gap*float32(n-1)) / float32(n)
	per := player.Bands / n
	for i := range n {
		// Shape the response: low bands are loud already.
		v := st.group(i*per, (i+1)*per)
		v = v * v * 1.15
		h := max(minH, min(r.H, r.H*v))
		x := r.X + float32(i)*(w+gap)
		p.Fill(ui.Rect{X: x, Y: r.Y + (r.H-h)/2, W: w, H: h}, color, w/2)
	}
}

// segmented is a segmented control as Windows 11 draws one: segments of one
// width in a track edged as a control is, the one chosen raised on a
// lighter face marked by a short bar of the accent, which slide to the next
// as it changes. It reports whether the user chose another.
func segmented(c *ui.Context, selected *int, labels ...string) bool {
	t := c.Theme()
	f := fluentLight
	if t.Dark {
		f = fluentDark
	}
	const height, inset, radius = 32, 3, radiusControl
	width := float32(0)
	for _, l := range labels {
		w, _ := c.MeasureText(0, ui.Span{Text: l, Size: typeBody})
		width = max(width, w+28)
	}
	track, face := f.subtleSecondary, ui.RGB(255, 255, 255)
	if t.Dark {
		face = f.controlFill
	}
	before := *selected
	parts := ui.SegmentedBase(c, selected, len(labels))
	at := parts.Track.AnimateTo("at", float32(*selected), ui.Animation{Spring: ui.SpringOptions{Duration: 250 * time.Millisecond, Bounce: 0}})
	accent := t.Accent
	parts.Track.Height(height).Padding(inset).Radius(radius).Background(track).Border(1, f.controlStroke).Draw(func(p *ui.Painter, r ui.Rect) {
		pill := ui.Rect{X: r.X + inset + at*width, Y: r.Y + inset, W: width, H: r.H - 2*inset}
		p.Fill(pill, face, radius-1)
		p.Fill(ui.Rect{X: pill.X + (pill.W-16)/2, Y: pill.Y + pill.H - 3, W: 16, H: 3}, accent, 1.5)
	}).Children(func() {
		for i, l := range labels {
			seg := parts.Segment(i).Width(width).Height(height - 2*inset).Center().Radius(radius - 1)
			text := t.Text
			if seg.Pressed() && i != *selected {
				text = f.textSecondary
			}
			seg.Children(func() { ui.Text(c, l).FontSize(typeBody).TextColor(text).SingleLine() })
		}
	})
	return *selected != before
}

// paged is how a list loaded a page at a time is coming along.
type paged struct {
	loaded  bool // whether the first page came
	loading bool
	more    bool   // whether there is a page after those loaded
	err     string // why the last page didn't load
}

// pageFoot ends a list loaded a page at a time, asking next for the next
// page once it is within a screen of coming into view: where the last
// failed, it says so, with a button to try again.
func (a *app) pageFoot(c *ui.Context, pg *paged, next func()) {
	foot := ui.Row(c.Key("foot")).Height(56).Gap(12).Center()
	foot.Children(func() {
		switch {
		case pg.loading:
			ui.Text(c, T("Loading…")).FontSize(typeCaption).TextColor(a.pal.muted)
		case pg.err != "":
			ui.Text(c, pg.err).FontSize(typeCaption).TextColor(a.pal.muted)
			if textButton(c.Key("retry"), T("Retry"), a.pal, false).Clicked() {
				next()
			}
		}
	})
	_, h := c.Size()
	if b := foot.Bounds(); pg.more && !pg.loading && pg.err == "" && b.W > 0 && b.Y < 2*h {
		next()
	}
}
