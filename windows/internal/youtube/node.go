package youtube

import (
	"encoding/json"
	"sort"
	"strconv"
	"strings"
)

// node is a piece of an InnerTube response, decoded without a schema: the
// responses are deep and change often, so the parser reads paths and walks
// trees rather than declaring structs it would have to keep in step.
type node struct{ v any }

func parseNode(data []byte) (node, error) {
	var v any
	if err := json.Unmarshal(data, &v); err != nil {
		return node{}, err
	}
	return node{v}, nil
}

// get follows keys, and indexes into arrays where a key is a number written
// as "0", "1"...: get("tabs", "0", "tabRenderer").
func (n node) get(path ...string) node {
	cur := n.v
	for _, k := range path {
		switch c := cur.(type) {
		case map[string]any:
			cur = c[k]
		case []any:
			i := 0
			for _, r := range k {
				if r < '0' || r > '9' {
					return node{}
				}
				i = i*10 + int(r-'0')
			}
			if i >= len(c) {
				return node{}
			}
			cur = c[i]
		default:
			return node{}
		}
	}
	return node{cur}
}

func (n node) ok() bool { return n.v != nil }

func (n node) str() string {
	switch v := n.v.(type) {
	case string:
		return v
	case float64:
		return strconv.FormatFloat(v, 'f', -1, 64)
	case bool:
		if v {
			return "true"
		}
		return "false"
	}
	return ""
}

func (n node) list() []node {
	a, _ := n.v.([]any)
	out := make([]node, len(a))
	for i, v := range a {
		out[i] = node{v}
	}
	return out
}

func (n node) keys() map[string]any {
	m, _ := n.v.(map[string]any)
	return m
}

// first is the first of the paths that leads somewhere.
func (n node) first(paths ...[]string) node {
	for _, p := range paths {
		if c := n.get(p...); c.ok() {
			return c
		}
	}
	return node{}
}

// collect finds every value stored under key, anywhere below n, depth first
// in document order.
func (n node) collect(key string) []node {
	var out []node
	var walk func(v any)
	walk = func(v any) {
		switch c := v.(type) {
		case map[string]any:
			// Arrays keep document order; an object's keys lost theirs
			// in decoding, so they're walked sorted, for answers that
			// don't change from one run to the next.
			if hit, ok := c[key]; ok {
				out = append(out, node{hit})
			}
			ks := make([]string, 0, len(c))
			for k := range c {
				if k != key {
					ks = append(ks, k)
				}
			}
			sort.Strings(ks)
			for _, k := range ks {
				walk(c[k])
			}
		case []any:
			for _, child := range c {
				walk(child)
			}
		}
	}
	walk(n.v)
	return out
}

// contains reports whether s appears as a string value anywhere below n.
func (n node) contains(s string) bool {
	found := false
	var walk func(v any)
	walk = func(v any) {
		if found {
			return
		}
		switch c := v.(type) {
		case string:
			if c == s {
				found = true
			}
		case map[string]any:
			for _, child := range c {
				walk(child)
			}
		case []any:
			for _, child := range c {
				walk(child)
			}
		}
	}
	walk(n.v)
	return found
}

// runs joins a text's runs, or gives its simpleText.
func (n node) runs() string {
	if s := n.get("simpleText").str(); s != "" {
		return s
	}
	var b strings.Builder
	for _, r := range n.get("runs").list() {
		b.WriteString(r.get("text").str())
	}
	return b.String()
}

// bestThumb is the largest of a thumbnails list, which YouTube orders
// smallest first.
func (n node) bestThumb() string {
	l := n.list()
	if len(l) == 0 {
		return ""
	}
	return l[len(l)-1].get("url").str()
}

// thumbIsWide reports whether the largest thumbnail isn't square, as a music
// video's is.
func (n node) thumbIsWide() bool {
	l := n.list()
	if len(l) == 0 {
		return false
	}
	last := l[len(l)-1]
	w, _ := last.get("width").v.(float64)
	h, _ := last.get("height").v.(float64)
	if w == 0 || h == 0 {
		return false
	}
	r := w / h
	return r < 0.85 || r > 1.15
}
