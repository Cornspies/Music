package server

import (
	"bytes"
	"fmt"
	"io"
	"math/rand"
	"mime/multipart"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// codes sends the same kind of request many times at once and counts the answers.
func codes(n int, send func(i int) int) map[int]int {
	out := make([]int, n)
	var wg sync.WaitGroup
	for i := range n {
		wg.Go(func() { out[i] = send(i) })
	}
	wg.Wait()
	counts := map[int]int{}
	for _, code := range out {
		counts[code]++
	}
	return counts
}

func TestSignInLimitHoldsForRequestsSentTogether(t *testing.T) {
	c, _ := newTestClient(t)
	c.register("sam", "right-password")
	authLimiter = &limiter{entries: map[string]*attemptRecord{}}
	got := codes(40, func(i int) int {
		code, _ := c.do("POST", "/api/auth/login", "", map[string]string{"username": "sam", "password": fmt.Sprint("wrong-", i)})
		return code
	})
	if got[http.StatusUnauthorized] > authMaxAttempts || got[http.StatusUnauthorized]+got[http.StatusTooManyRequests] != 40 {
		t.Fatalf("answers = %v, want at most %d passwords checked", got, authMaxAttempts)
	}
}

func TestSignUpLimitHoldsForRequestsSentTogether(t *testing.T) {
	c, s := newTestClient(t)
	got := codes(12, func(i int) int {
		code, _ := c.do("POST", "/api/auth/register", "", map[string]string{"username": fmt.Sprint("member", i), "password": "some-password"})
		return code
	})
	if got[http.StatusCreated] != registrationMaxPerWindow {
		t.Fatalf("answers = %v, want %d accounts", got, registrationMaxPerWindow)
	}
	var admins int
	if err := s.db.QueryRow(`SELECT COUNT(1) FROM users WHERE role = ?`, roleAdmin).Scan(&admins); err != nil || admins != 1 {
		t.Fatalf("%d admins (%v), want 1", admins, err)
	}
	// Someone who has an account can still get in from the same address.
	var name string
	if err := s.db.QueryRow(`SELECT username FROM users WHERE username LIKE 'member%' LIMIT 1`).Scan(&name); err != nil {
		t.Fatal(err)
	}
	if code, _ := c.do("POST", "/api/auth/login", "", map[string]string{"username": name, "password": "some-password"}); code != http.StatusOK {
		t.Fatalf("sign-in after the sign-ups: %d", code)
	}
}

func TestLimiterForgetsFinishedAttempts(t *testing.T) {
	l := &limiter{entries: map[string]*attemptRecord{}}
	var ends []func()
	for i := range 3 {
		end, ok, _ := l.enter("a", 3)
		if !ok {
			t.Fatalf("attempt %d refused", i+1)
		}
		ends = append(ends, end)
	}
	if _, ok, retry := l.enter("a", 3); ok || retry > time.Second {
		t.Fatalf("a fourth attempt at the same time: ok %v, retry %v", ok, retry)
	}
	for _, end := range ends {
		end()
	}
	if len(l.entries) != 0 {
		t.Fatalf("%d entries left after attempts that all succeeded", len(l.entries))
	}
	for range 3 {
		l.touch("a", func(rec *attemptRecord) { rec.count++ })
	}
	if _, ok, retry := l.enter("a", 3); ok || retry < authAttemptWindow-time.Minute {
		t.Fatalf("after three wrong attempts: ok %v, retry %v", ok, retry)
	}
}

func TestResetLinkDiesWithTheOldPassword(t *testing.T) {
	for _, how := range []string{"password", "logout-all"} {
		t.Run(how, func(t *testing.T) {
			c, _ := newTestClient(t)
			admin, _ := c.register("admin", "admin-password")
			user, userID := c.register("sam", "old-password")
			_, reset := c.do("POST", "/api/admin/users/"+userID+"/password-reset", admin, nil)
			code := reset["code"].(string)
			var body any
			if how == "password" {
				body = map[string]string{"currentPassword": "old-password", "newPassword": "new-password"}
			}
			if status, out := c.do("POST", "/api/auth/"+how, user, body); status >= 300 {
				t.Fatalf("%s: %d %v", how, status, out)
			}
			if status, _ := c.do("POST", "/api/auth/reset", "", map[string]string{"code": code, "password": "stolen-password"}); status != http.StatusForbidden {
				t.Fatalf("old reset link still answered %d", status)
			}
		})
	}
}

func audioUpload(t *testing.T, name string, data []byte) multipartBody {
	t.Helper()
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	part, err := mw.CreateFormFile("file", name)
	if err != nil {
		t.Fatal(err)
	}
	part.Write(data)
	mw.Close()
	return multipartBody{data: buf.Bytes(), contentType: mw.FormDataContentType()}
}

func noise(seed int64, n int) []byte {
	b := make([]byte, n)
	rand.New(rand.NewSource(seed)).Read(b)
	return b
}

func TestQuotaHoldsForUploadsSentTogether(t *testing.T) {
	c, s := newTestClient(t)
	token, userID := c.register("admin", "admin-password")
	t.Setenv("MUSIC_MAX_BYTES_PER_USER", "250K")
	uploads := make([]multipartBody, 8)
	for i := range uploads {
		uploads[i] = audioUpload(t, fmt.Sprintf("song %d.wav", i), noise(int64(i), 100<<10))
	}
	got := codes(len(uploads), func(i int) int {
		code, _ := c.do("POST", "/api/tracks?force=1", token, uploads[i])
		return code
	})
	if got[http.StatusCreated] != 2 || got[http.StatusInsufficientStorage] != 6 {
		t.Fatalf("answers = %v, want 2 stored and 6 refused", got)
	}
	used, err := s.bytesUsedBy(userID)
	if err != nil || used != 200<<10 {
		t.Fatalf("used %d (%v)", used, err)
	}
	if left, _ := os.ReadDir(filepath.Join(s.dataDir, "uploads")); len(left) != 2 {
		t.Fatalf("%d files stored, want 2", len(left))
	}
	if len(quotaHolds.byUser) != 0 {
		t.Fatalf("room still reserved: %v", quotaHolds.byUser)
	}
}

func TestStoredUploadCountsOnce(t *testing.T) {
	c, s := newTestClient(t)
	_, userID := c.register("admin", "admin-password")
	t.Setenv("MUSIC_MAX_BYTES_PER_USER", "250K")
	const size = 100 << 10
	hold := func() (*quotaHold, error) { return s.holdQuota(userID, size) }

	first, err := hold()
	if err != nil {
		t.Fatal(err)
	}
	// From here on it is in the library, while its request goes on.
	if err := first.settle(func() error {
		addTestTrack(t, s, "first", userID, "Someone")
		mustExec(t, s, `UPDATE tracks SET file_size = ? WHERE id = 'first'`, size)
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	second, err := hold()
	if err != nil {
		t.Fatalf("an upload that fits was refused: %v", err)
	}
	first.release()
	if _, err := hold(); err == nil {
		t.Fatal("a third upload got the second one's room")
	}
	second.release()
	second.release()
	third, err := hold()
	if err != nil {
		t.Fatalf("the room of an upload that failed is still taken: %v", err)
	}
	third.release()
}

func TestHeldUploadWaitsInTmp(t *testing.T) {
	c, s := newTestClient(t)
	token, _ := c.register("admin", "admin-password")
	song := audioUpload(t, "song.wav", noise(1, 20<<10))
	if code, out := c.do("POST", "/api/tracks", token, song); code != http.StatusCreated {
		t.Fatalf("upload: %d %v", code, out)
	}
	code, dup := c.do("POST", "/api/tracks", token, song)
	if code != http.StatusConflict {
		t.Fatalf("same file again: %d %v", code, dup)
	}
	files := func(dir string) int {
		left, err := os.ReadDir(filepath.Join(s.dataDir, dir))
		if err != nil {
			t.Fatal(err)
		}
		return len(left)
	}
	if files("uploads") != 1 || files("tmp") != 1 {
		t.Fatalf("while waiting: %d in uploads, %d in tmp", files("uploads"), files("tmp"))
	}
	code, track := c.do("POST", "/api/uploads/pending/"+dup["pendingId"].(string), token, nil)
	if code != http.StatusCreated {
		t.Fatalf("keep both: %d %v", code, track)
	}
	if files("uploads") != 2 || files("tmp") != 0 {
		t.Fatalf("after keeping both: %d in uploads, %d in tmp", files("uploads"), files("tmp"))
	}
	var rel string
	if err := s.db.QueryRow(`SELECT file_path FROM tracks WHERE id = ?`, track["id"]).Scan(&rel); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, rel)); err != nil || filepath.Dir(rel) != "uploads" {
		t.Fatalf("stored as %s: %v", rel, err)
	}
}

func TestSyncedLyricsCantGrowWithoutLimit(t *testing.T) {
	song := "[00:10.00][01:10.00]Chorus\n[00:20.50]Verse\n"
	if got := parseLRC(song); len(got) != 3 || got[2].Line != "Chorus" || got[2].T != 70 {
		t.Fatalf("parsed %v", got)
	}
	for name, text := range map[string]string{
		"one long line, many stamps": strings.Repeat("[0:01]", 6000) + strings.Repeat("a", 24<<10),
		"many empty lines":           strings.Repeat("[0:01]\n", 9000),
	} {
		lines := parseLRC(text)
		size := 0
		for _, l := range lines {
			size += len(l.Line)
		}
		if len(lines) == 0 || len(lines) > maxSyncedLyricsLines || size > maxSyncedLyricsBytes {
			t.Errorf("%s: %d lines, %d bytes", name, len(lines), size)
		}
	}
}

func TestTrackTextIsCutBetweenLetters(t *testing.T) {
	long := strings.Repeat("a", maxTrackText-1) + "ééé"
	got := trackText("  " + long)
	if got != strings.Repeat("a", maxTrackText-1) {
		t.Fatalf("cut to %d bytes ending in %q", len(got), got[len(got)-3:])
	}
	if got := trackText(" Sigur Rós "); got != "Sigur Rós" {
		t.Fatalf("short text became %q", got)
	}
}

func TestEditingDetailsRefusesEndlessText(t *testing.T) {
	c, _ := newTestClient(t)
	token, _ := c.register("admin", "admin-password")
	_, track := c.do("POST", "/api/tracks", token, audioUpload(t, "song.wav", noise(1, 2<<10)))
	path := "/api/tracks/" + track["id"].(string)
	if code, _ := c.do("PATCH", path, token, map[string]string{"artist": strings.Repeat("x", maxTrackText+1)}); code != http.StatusBadRequest {
		t.Fatalf("an endless artist was answered with %d", code)
	}
	if code, out := c.do("PATCH", path, token, map[string]string{"artist": strings.Repeat("x", maxTrackText)}); code != http.StatusOK {
		t.Fatalf("a long artist: %d %v", code, out)
	}
}

func TestFFmpegLogKeepsBothEnds(t *testing.T) {
	var l ffmpegLog
	l.Write([]byte("first line\n"))
	filler := bytes.Repeat([]byte("damaged packet\n"), 1000)
	for range 400 {
		l.Write(filler)
	}
	l.Write([]byte("last line\n"))
	out := l.String()
	if !strings.HasPrefix(out, "first line\n") || !strings.HasSuffix(out, "\nlast line\n") {
		t.Fatal("the start or the end is missing")
	}
	if len(out) > ffmpegLogHead+3*ffmpegLogTail {
		t.Fatalf("kept %d bytes", len(out))
	}
}

func TestWaveformDoesNotDependOnTheChunks(t *testing.T) {
	raw := noise(7, 2*waveformBlock*waveformBuckets*3+7)
	var whole waveform
	whole.Write(raw)
	want, err := whole.peaks()
	if err != nil {
		t.Fatal(err)
	}
	var pieces waveform
	for i := 0; i < len(raw); {
		n := min(1+i%13, len(raw)-i)
		pieces.Write(raw[i : i+n])
		i += n
	}
	if got, err := pieces.peaks(); err != nil || !slices.Equal(got, want) {
		t.Fatalf("in pieces: %v (%v), want %v", got, err, want)
	}
	loud := waveform{}
	loud.Write(bytes.Repeat([]byte{0x00, 0x80}, waveformBlock*waveformBuckets)) // -32768
	if got, _ := loud.peaks(); len(got) != waveformBuckets || got[0] != 100 {
		t.Fatalf("loudest possible sound drawn as %v", got)
	}
}

func TestLogHidesCodesInUnknownPaths(t *testing.T) {
	for path, want := range map[string]string{
		"/api/auth/reset/SECRET/":        "/api/auth/reset/…",
		"/api/share/SECRET/nothing":      "/api/share/…",
		"/api//listen/invite/SECRET":     "/api/listen/invite/…",
		"/api/admin/invites/SECRET/what": "/api/admin/invites/…",
		"/s/SECRET":                      "/s/…",
		"/api/tracks/123/nothing":        "/api/tracks/123/nothing",
		"/api/auth/reset":                "/api/auth/reset",
	} {
		r := httptest.NewRequest(http.MethodDelete, "/", nil)
		r.URL.Path = path
		if got := logPath(r); got != want {
			t.Errorf("%s is logged as %s, want %s", path, got, want)
		}
	}
}

func TestSlowBodyIsCutOff(t *testing.T) {
	oldGrace, oldStall := bodyGrace, bodyStall
	bodyGrace, bodyStall = 300*time.Millisecond, 300*time.Millisecond
	t.Cleanup(func() { bodyGrace, bodyStall = oldGrace, oldStall })
	c, _ := newTestClient(t)
	send := func(body string, length int) string {
		conn, err := net.Dial("tcp", c.srv.Listener.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		defer conn.Close()
		fmt.Fprintf(conn, "POST /api/auth/login HTTP/1.1\r\nHost: x\r\nConnection: close\r\nContent-Length: %d\r\n\r\n%s", length, body)
		_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
		answer, err := io.ReadAll(conn)
		if err != nil {
			t.Fatalf("no answer to a body that stopped: %v", err)
		}
		return string(answer)
	}
	if answer := send(`{"username":`, 100); !strings.Contains(answer, " 400 ") {
		t.Fatalf("answer to half a body: %.80q", answer)
	}
	whole := `{"username":"sam","password":"wrong-password"}`
	if answer := send(whole, len(whole)); !strings.Contains(answer, " 401 ") {
		t.Fatalf("answer to a whole body: %.80q", answer)
	}
	// The handler is done with its JSON, but the client promised more.
	if answer := send(whole, len(whole)+50); !strings.Contains(answer, " 401 ") {
		t.Fatalf("answer to a body with a missing end: %.80q", answer)
	}
}

func TestSlowHandlerOutlivesTheBodyDeadline(t *testing.T) {
	oldGrace, oldStall := bodyGrace, bodyStall
	bodyGrace, bodyStall = 100*time.Millisecond, 100*time.Millisecond
	t.Cleanup(func() { bodyGrace, bodyStall = oldGrace, oldStall })
	_, s := newTestClient(t)
	mux := http.NewServeMux()
	mux.HandleFunc("POST /slow", func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.ReadAll(r.Body)
		select {
		case <-r.Context().Done():
			w.WriteHeader(http.StatusTeapot)
		case <-time.After(400 * time.Millisecond):
			w.WriteHeader(http.StatusOK)
		}
	})
	ts := httptest.NewServer(s.middleware(mux))
	defer ts.Close()
	res, err := http.Post(ts.URL+"/slow", "application/json", strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusOK {
		t.Fatalf("the request was given up while the handler was working: %d", res.StatusCode)
	}
}

func TestOneMemberCantFillTheImportQueue(t *testing.T) {
	old := imports.byID
	imports.byID = map[string]*importJob{}
	drain := func() {
		for len(imports.queue) > 0 {
			<-imports.queue
		}
	}
	t.Cleanup(func() { drain(); imports.byID = old })
	queue := func(user string, i int) error {
		imports.Lock()
		defer imports.Unlock()
		return queueImportLocked(&importJob{PlaylistImport: PlaylistImport{ID: fmt.Sprint(user, i), State: importQueued}, user: &User{ID: user}})
	}
	for i := range maxImportsPerUser {
		if err := queue("greedy", i); err != nil {
			t.Fatalf("import %d: %v", i+1, err)
		}
	}
	if err := queue("greedy", maxImportsPerUser); err == nil {
		t.Fatal("one member could queue more than their share")
	}
	if err := queue("other", 0); err != nil {
		t.Fatalf("another member: %v", err)
	}
}
