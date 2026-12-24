package app

import (
	"fmt"
	"time"

	"github.com/egoist/mygo/ui"

	"bitchord/internal/lyrics"
	"bitchord/internal/music"
	"bitchord/internal/speech"
)

// captionsPane shows the episode playing's captions as lyrics show, in
// Now Playing: written down on the device as it plays. Without the model,
// it offers to download it.
func (a *app) captionsPane(c *ui.Context, tr *music.Track, h float32) {
	pl := a.pl
	cs := &a.captions
	if !a.modelReady() {
		a.modelCard(c)
		return
	}
	if !a.settings.Captions {
		a.captionsNote(c, T("Captions are off"), T("Turn On Captions"), func() {
			a.settings.Captions = true
			a.settings.save()
			a.syncCaptions()
		})
		return
	}
	// Until the player says the episode changed, what the app has is the
	// last one's: none of it shows.
	var lines []lyrics.Line
	if cs.program == captionKey(tr) {
		lines = cs.lines
	}
	pos := pl.Position()
	if len(lines) == 0 {
		switch {
		case cs.program != captionKey(tr):
			a.captionsNote(c, T("Recognizing…"), "", nil)
		case cs.failed == cs.program:
			a.captionsNote(c, T("Couldn't make captions"), "", nil)
		case a.captionsWritten():
			a.captionsNote(c, T("No speech found in this episode"), "", nil)
		default:
			a.captionsNote(c, T("Recognizing…"), "", nil)
		}
		return
	}
	cur := lyrics.Index(lines, pos)
	// A line stays lit through a pause, but not where nothing is written
	// down yet: after a seek ahead, until the words there are.
	if cur >= 0 && pos >= lines[cur].End && a.captionsWriting(pos) {
		cur = -1
	}
	if pl.Playing() {
		if i := lyrics.Index(lines, pos); i+1 < len(lines) {
			c.After(lines[i+1].At - pos + 20*time.Millisecond)
		}
	}
	if a.lyricTrack != tr.ID {
		a.lyricTrack, a.lyricAt = tr.ID, -2
		a.lyricScroll, a.lyricGlide = ui.ScrollState{}, lyricGlide{}
	}
	lag := a.lyricGlide.step(c, &a.lyricScroll)
	scroll := ui.Scroll(c.Key("captions")).Grow(1).TrackScroll(&a.lyricScroll).Padding(0, 8, h*0.5, 0)
	a.timedLines(c, scroll, lines, pos, cur, lag, linesStyle{size: 24, weight: 700, lineHeight: 1.4}, func() {
		if cs.work != nil {
			ui.Text(c, T("Recognizing…")).FontSize(typeBody).FontWeight(weightSemibold).TextColor(white.Alpha(0.35)).Padding(16, 12)
		}
	})
}

// captionsNote says how the captions are, in the middle of the pane, with
// a button if there is something to do.
func (a *app) captionsNote(c *ui.Context, text, button string, act func()) {
	ui.Column(c).Grow(1).Center().Gap(18).Children(func() {
		ui.Text(c, text).FontSize(typeSubtitle).FontWeight(weightSemibold).TextColor(white.Alpha(0.4))
		if button != "" && pillButton(c.Key("act"), nil, button, white.Alpha(0.14), white).Clicked() {
			act()
		}
	})
}

// modelCard offers to download the model that writes captions, and shows
// how far its download is.
func (a *app) modelCard(c *ui.Context) {
	m := &a.captions.model
	ui.Column(c).Grow(1).Justify(ui.Center).Gap(14).Padding(0, 12, 48, 12).MaxWidth(440).Children(func() {
		ui.Text(c, T("Captions for Podcasts")).FontSize(typeTitle).FontWeight(weightSemibold)
		ui.Text(c, Tf("Download the speech recognition model, about %s, and episodes are written down on this device as they play, scrolling like lyrics. Click a line to go there. The audio is never uploaded.", megabytes(speech.ModelSize()))).
			FontSize(typeBody).LineHeight(1.6).TextColor(white.Alpha(0.6))
		if m.downloading {
			share := float32(0)
			if m.total > 0 {
				share = float32(m.done) / float32(m.total)
			}
			ui.Box(c).Height(6).Radius(3).Background(white.Alpha(0.14)).Margin(6, 0, 0, 0).Children(func() {
				ui.Box(c).Height(6).Radius(3).WidthPercent(share * 100).Background(white.Alpha(0.85))
			})
			ui.Row(c).AlignItems(ui.Center).Children(func() {
				ui.Text(c, Tf("Downloading %s / %s", megabytes(m.done), megabytes(m.total))).FontSize(typeCaption).FontFeatures("tnum").TextColor(white.Alpha(0.5))
				ui.Spacer(c)
				if pillButton(c.Key("cancel"), nil, T("Cancel"), white.Alpha(0.14), white).Clicked() {
					a.cancelModelDownload()
				}
			})
			return
		}
		if m.err != "" {
			ui.Text(c, m.err).FontSize(typeBody).TextColor(ui.Hex("#ff8a80"))
		}
		label := T("Download Model")
		if m.err != "" {
			label = T("Retry")
		}
		ui.Row(c).Margin(6, 0, 0, 0).Children(func() {
			if pillButton(c.Key("download"), nil, label, white, ui.Hex("#141416")).Clicked() {
				a.startModelDownload()
			}
		})
	})
}

// megabytes says n bytes in megabytes, or gigabytes once there are many.
func megabytes(n int64) string {
	if n >= 1<<30 {
		return fmt.Sprintf("%.2f GB", float64(n)/(1<<30))
	}
	return fmt.Sprintf("%d MB", n>>20)
}

// captionSettings are the settings' rows for captions.
func (a *app) captionSettings(row func(label, desc string, control func()), c *ui.Context) {
	m := &a.captions.model
	s := &a.settings
	row(T("Podcast Captions"), T("Writes down episodes on this device as they play, into captions that scroll. Uses a little more power."), func() {
		if fluentSwitch(c.Key("captions"), &s.Captions, !a.modelReady(), a.pal).Label(T("Podcast Captions")).Changed() {
			a.changed()
			a.syncCaptions()
		}
	})
	var desc string
	switch {
	case m.downloading:
		desc = Tf("Downloading %s / %s", megabytes(m.done), megabytes(m.total))
	case a.modelReady():
		desc = Tf("Qwen3-ASR, downloaded, taking %s", megabytes(speech.ModelSize()))
	default:
		desc = Tf("Qwen3-ASR, about %s, which captions need", megabytes(speech.ModelSize()))
	}
	row(T("Speech Recognition Model"), desc, func() {
		switch {
		case m.downloading:
			if textButton(c.Key("model"), T("Cancel"), a.pal, false).Clicked() {
				a.cancelModelDownload()
			}
		case a.modelReady():
			if textButton(c.Key("model"), T("Delete"), a.pal, false).Clicked() {
				a.deleteModel()
			}
		default:
			if textButton(c.Key("model"), T("Download"), a.pal, false).Clicked() {
				a.startModelDownload()
			}
		}
	})
}
