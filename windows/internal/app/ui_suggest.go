package app

import (
	"strings"
	"time"

	"github.com/egoist/mygo/ui"
)

// suggestDelay is how long typing pauses before suggestions are asked for.
const suggestDelay = 220 * time.Millisecond

// suggestState is what a search may be after, as its query is typed.
type suggestState struct {
	query   string   // what they are for
	items   []string // what the source says it may be after
	loading bool
	failed  bool
	timer   *time.Timer // waiting for typing to pause
}

// suggest asks the source for suggestions for q, once typing pauses, if it has
// any to give.
func (a *app) suggest(q string) {
	s := &a.suggestions
	if q == s.query {
		return
	}
	a.dismissSuggestions()
	s.query = q
	lib := a.library
	if !lib.can("suggest") {
		return
	}
	s.loading = true
	s.timer = time.AfterFunc(suggestDelay, func() {
		items, err := lib.src.Suggest(q)
		a.post(func() {
			// Typed on, or searched since.
			if q != s.query {
				return
			}
			s.timer, s.loading, s.failed = nil, false, err != nil
			s.items = items[:min(len(items), 10)]
		})
	})
}

func (a *app) dismissSuggestions() {
	s := &a.suggestions
	if s.timer != nil {
		s.timer.Stop()
	}
	*s = suggestState{}
}

// searchField is the search field atop the sidebar, which suggests what
// its query may be after as it is typed, and, empty, lists the searches
// before.
func (a *app) searchField(c *ui.Context) {
	p := a.pal
	// WinUI's AutoSuggestBox, 16 in from the pane's edges: the input
	// fills it, so a click anywhere on it focuses it, under its buttons.
	field := textField(ui.Row(c).Height(32).AlignItems(ui.Stretch).Margin(0, 12, 12, 12), p, 32, c.Focused(a.searchBox))
	field.Children(func() {
		// With something to clear, it shows a button that clears it, as
		// AutoSuggestBox's delete button: the query, and the results the
		// sidebar goes back to.
		clearable := a.query != "" || a.searched.query != "" && a.searched.src == a.id
		end := float32(38)
		if clearable {
			end = 68
		}
		cb := ui.ComboboxBase(c.Key("search"), &a.query)
		in := cb.Input.Bind(&a.searchBox).Grow(1).MinWidth(0).PaddingStart(10).PaddingEnd(end).
			Placeholder(T("Search")).FontSize(typeBody).Label(T("Search"))
		// Its buttons, as AutoSuggestBox's, the query button last.
		ui.Row(c).Absolute().Right(4).Top(3).Children(func() {
			if clearable && fieldButton(c.Key("clear-search"), iconX, T("Clear Search"), p).Clicked() {
				cb.SetOpen(false)
				a.clearSearch()
			}
			if fieldButton(c.Key("query"), iconSearch, T("Start Search"), p).Clicked() && strings.TrimSpace(a.query) != "" {
				cb.SetOpen(false)
				a.search(strings.TrimSpace(a.query))
			}
		})
		q := strings.TrimSpace(a.query)
		s := &a.suggestions
		switch {
		case in.Focused() && cb.Open() && q != "":
			a.suggest(q)
		case s.query != "":
			a.dismissSuggestions()
		}
		// Empty, it lists the searches before, if any.
		if q == "" && len(a.settings.SearchHistory) == 0 {
			cb.SetOpen(false)
		}
		// It drops down as NSSearchField's menu does, in the colors of the
		// sidebar's other dropdowns: a header, the options, and clearing
		// the searches before last.
		cb.Popup(func(panel ui.Element) {
			flyout(panel.AttachTo(field, ui.AnchorBottomStart, ui.AnchorTopStart).
				Margin(6, 0, 0, 0).MaxWidth(sidebarWidth+60), p)
			if w := field.Bounds().W; w > 0 {
				panel.MinWidth(w)
			}
			header := func(label string) {
				ui.Text(c, label).FontSize(typeCaption).TextColor(p.muted).SingleLine().Padding(4, 11, 0, 11)
			}
			option := func(key, label string, weight int) {
				row := cb.Item(key).Label(label)
				menuRow(row, p, row.Highlighted())
				row.Children(func() {
					ui.Text(c, label).FontSize(typeBody).FontWeight(weight).TextColor(p.text).SingleLine().Shrink(1).MinWidth(0)
				})
			}
			if q == "" {
				panel.Label(T("Recent Searches"))
				header(T("Recent Searches"))
				for _, h := range a.settings.SearchHistory {
					option("history:"+h, h, 400)
				}
				ui.Box(c).Height(1).Margin(-1, -4).Background(p.fluent.divider)
				option("clear", T("Clear Recent Searches"), 400)
				return
			}
			panel.Label(T("Suggestions"))
			// The query first, which Enter searches as typed.
			option("query", Tf("Search for “%s”", q), weightSemibold)
			if s.query == q && len(s.items) > 0 {
				ui.Box(c).Height(1).Margin(-1, -4).Background(p.fluent.divider)
				for _, item := range s.items {
					option("suggest:"+item, item, 400)
				}
			}
		})
		if key, ok := cb.Chosen(); ok {
			cb.SetOpen(false)
			a.choose(key, q)
		} else if in.Submitted() && q != "" {
			cb.SetOpen(false)
			a.search(q)
		}
	})
}

// choose goes where the option chosen in the search field's popup goes.
func (a *app) choose(key, q string) {
	if key == "clear" {
		a.clearSearchHistory()
		return
	}
	if h, ok := strings.CutPrefix(key, "history:"); ok {
		a.query = h
		a.search(h)
		return
	}
	if key == "query" {
		a.search(q)
		return
	}
	if item, ok := strings.CutPrefix(key, "suggest:"); ok {
		a.query = item
		a.search(item)
	}
}
