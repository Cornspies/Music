package server

import (
	"html"
	"regexp"
	"slices"
	"strings"
	"sync"
)

var artistSplitRe = regexp.MustCompile(`(?i)\s*(?:,|;|&|\s(?:feat\.?|ft\.?|featuring)\s)\s*`)

// artistRef is one of the names in a credit, with the key it is compared by.
type artistRef struct {
	name, key string
}

const (
	maxCachedCredits   = 20000
	maxCachedCreditLen = 200
)

// credits remembers how credits come apart. Home, search and statistics go
// through the credit of every track each time, and there are few new ones.
var credits = struct {
	sync.RWMutex
	refs map[string][]artistRef
}{refs: map[string][]artistRef{}}

// artistRefs returns the artists in a credit. The slice is shared: don't change it.
func artistRefs(credit string) []artistRef {
	credits.RLock()
	refs, ok := credits.refs[credit]
	credits.RUnlock()
	if ok {
		return refs
	}
	refs = parseCredit(credit)
	if len(credit) <= maxCachedCreditLen {
		credits.Lock()
		if len(credits.refs) >= maxCachedCredits {
			clear(credits.refs)
		}
		credits.refs[credit] = refs
		credits.Unlock()
	}
	return refs
}

func parseCredit(credit string) []artistRef {
	credit = strings.TrimSpace(html.UnescapeString(credit))
	if credit == "" {
		return nil
	}
	var out []artistRef
	seen := map[string]bool{}
	for _, part := range artistSplitRe.Split(credit, -1) {
		part = strings.TrimSpace(part)
		key := artistKey(part)
		if key == "" || seen[key] {
			continue
		}
		seen[key] = true
		out = append(out, artistRef{part, key})
	}
	if len(out) == 0 {
		return []artistRef{{credit, artistKey(credit)}}
	}
	return out
}

func splitArtists(credit string) []string {
	var names []string
	for _, a := range artistRefs(credit) {
		names = append(names, a.name)
	}
	return names
}

func artistKey(name string) string { return normalizeForMatch(name) }

func hasArtist(credit, name string) bool {
	want := artistKey(name)
	return want != "" && slices.ContainsFunc(artistRefs(credit), func(a artistRef) bool { return a.key == want })
}

func artistsOverlap(a, b string) bool {
	return slices.ContainsFunc(artistRefs(a), func(x artistRef) bool { return hasArtist(b, x.name) })
}
