package server

import (
	"fmt"
	"math"
	"net/http"
	"sync"
	"testing"
	"time"
)

func listenTracks(t *testing.T, s *Server, userID string, n int, duration float64) []string {
	t.Helper()
	ids := make([]string, n)
	for i := range ids {
		ids[i] = fmt.Sprintf("track-%04d", i)
		mustExec(t, s, `INSERT INTO tracks (id, user_id, title, artist, album, duration, file_name, file_path, mime_type, file_size, has_cover, created_at)
			VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`, ids[i], userID, ids[i], "Artist", "Album", duration, "a.mp3", "uploads/"+ids[i]+".mp3", "audio/mpeg", 1, 0, nowRFC3339())
	}
	return ids
}

// Guests who may not control the session keep trying while others come and go.
// Run with -race: the refusal used to read the member list without its lock.
func TestListenRefusalsWhileMembersComeAndGo(t *testing.T) {
	c, s := newTestClient(t)
	host, hostID := c.register("host", "host-password")
	ids := listenTracks(t, s, hostID, 2, 180)
	_, session := c.do("POST", "/api/listen", host, map[string]any{"trackId": ids[0], "upcoming": ids[1:]})
	id, code := session["id"].(string), session["code"].(string)
	entry := session["entries"].([]any)[1].(map[string]any)["id"].(string)
	guest, _ := c.register("guest", "guest-password")
	other, _ := c.register("other", "other-password")
	for _, token := range []string{guest, other} {
		if status, out := c.do("POST", "/api/listen/invite/"+code+"/join", token, nil); status != http.StatusOK {
			t.Fatalf("join: %d %v", status, out)
		}
	}
	var wg sync.WaitGroup
	wg.Go(func() {
		for range 60 {
			c.do("POST", "/api/listen/"+id+"/leave", other, nil)
			c.do("POST", "/api/listen/invite/"+code+"/join", other, nil)
		}
	})
	for _, try := range []struct {
		method, path string
		body         any
	}{
		{"POST", "/control", map[string]any{"action": "next"}},
		{"POST", "/queue", map[string]any{"trackIds": ids}},
		{"DELETE", "/queue", nil},
		{"DELETE", "/queue/" + entry, nil},
		{"DELETE", "/members/" + hostID, nil},
		{"PATCH", "", map[string]any{"capacity": 3}},
		{"DELETE", "", nil},
	} {
		wg.Go(func() {
			for range 30 {
				status, out := c.do(try.method, "/api/listen/"+id+try.path, guest, try.body)
				if status != http.StatusForbidden || out["error"] != "only host can do that in this session" {
					t.Errorf("%s %s: %d %v", try.method, try.path, status, out)
					return
				}
			}
		})
	}
	wg.Wait()
}

func TestListenHistoryStaysBounded(t *testing.T) {
	now := time.Now()
	ls := &listenSession{current: -1}
	song := func(n int) []listenEntry {
		out := make([]listenEntry, n)
		for i := range out {
			out[i] = listenEntry{trackID: fmt.Sprint(i), duration: 100}
		}
		return out
	}
	for range 3000 {
		ls.add(song(1), "now", now)
	}
	if ls.current > maxListenQueue || len(ls.entries) > 2*maxListenQueue {
		t.Fatalf("%d songs kept, playing number %d", len(ls.entries), ls.current)
	}
	playing := ls.entries[ls.current].id
	if ls.trimHistory(maxListenQueue, 1); ls.entries[ls.current].id != playing {
		t.Fatal("trimming changed the song that is playing")
	}
}

func TestListenSeekStaysInTheSong(t *testing.T) {
	now := time.Now()
	for _, c := range []struct{ duration, to, want float64 }{
		{200, 50, 50}, {200, 5000, 200}, {200, -3, 0}, {0, 50, 50}, {0, math.MaxFloat64, maxListenPosition},
	} {
		ls := &listenSession{entries: []listenEntry{{duration: c.duration}}}
		ls.seek(c.to, now)
		if got := ls.positionAt(now); got != c.want {
			t.Errorf("seek to %g in a song of %g s: %g, want %g", c.to, c.duration, got, c.want)
		}
	}
}
