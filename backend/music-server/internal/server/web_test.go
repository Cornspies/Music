package server

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func writePage(t *testing.T, dir, content string, written time.Time) {
	t.Helper()
	page := filepath.Join(dir, "index.html")
	if err := os.WriteFile(page, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(page, written, written); err != nil {
		t.Fatal(err)
	}
}

func getPage(t *testing.T, app *webApp, header map[string]string) (*http.Response, string) {
	t.Helper()
	r := httptest.NewRequest("GET", "/", nil)
	r.Header.Set("Accept", "text/html")
	for name, value := range header {
		r.Header.Set(name, value)
	}
	w := httptest.NewRecorder()
	app.ServeHTTP(w, r)
	res := w.Result()
	var body io.Reader = res.Body
	if res.Header.Get("Content-Encoding") == "gzip" && res.StatusCode == http.StatusOK {
		zr, err := gzip.NewReader(body)
		if err != nil {
			t.Fatal(err)
		}
		body = zr
	}
	text, err := io.ReadAll(body)
	if err != nil {
		t.Fatal(err)
	}
	return res, string(text)
}

func TestGoingBackToAnEarlierReleaseReachesTheBrowser(t *testing.T) {
	now := time.Now()
	tags := map[string]bool{}
	for _, encoding := range []string{"", "gzip"} {
		dir := t.TempDir()
		app := newWebApp(dir)
		writePage(t, dir, "<p>release 2</p>", now)

		res, text := getPage(t, app, map[string]string{"Accept-Encoding": encoding})
		tag := res.Header.Get("ETag")
		if res.StatusCode != http.StatusOK || text != "<p>release 2</p>" || tag == "" || tags[tag] {
			t.Fatalf("%q: first answer %d %q, tag %q", encoding, res.StatusCode, text, tag)
		}
		tags[tag] = true
		if res, _ := getPage(t, app, map[string]string{"Accept-Encoding": encoding, "If-None-Match": tag}); res.StatusCode != http.StatusNotModified {
			t.Fatalf("%q: a current copy was answered with %d", encoding, res.StatusCode)
		}

		writePage(t, dir, "<p>release 1</p>", now.Add(-24*time.Hour))
		modified := now.UTC().Format(http.TimeFormat)
		for name, header := range map[string]map[string]string{
			"a copy with a tag":                 {"If-None-Match": tag},
			"a copy with a tag and a date":      {"If-None-Match": tag, "If-Modified-Since": modified},
			"a copy from a server without tags": {"If-Modified-Since": modified},
		} {
			header["Accept-Encoding"] = encoding
			if res, text := getPage(t, app, header); res.StatusCode != http.StatusOK || text != "<p>release 1</p>" {
				t.Fatalf("%q: %s was answered with %d %q", encoding, name, res.StatusCode, text)
			}
		}
	}
}
