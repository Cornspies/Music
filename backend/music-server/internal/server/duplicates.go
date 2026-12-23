package server

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

const pendingUploadTTL = 30 * time.Minute

type DuplicateMatch struct {
	Track  Track  `json:"track"`
	Reason string `json:"reason"`
}

type DuplicateResponse struct {
	Error     string           `json:"error"`
	PendingID string           `json:"pendingId"`
	Matches   []DuplicateMatch `json:"matches"`
	Upload    struct {
		Title        string  `json:"title"`
		Artist       string  `json:"artist"`
		Album        string  `json:"album"`
		Duration     float64 `json:"duration"`
		FileName     string  `json:"fileName"`
		FileSize     int64   `json:"fileSize"`
		MimeType     string  `json:"mimeType"`
		StorageBytes int64   `json:"storageBytes"`
	} `json:"upload"`
}

func fileSHA256(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func (s *Server) findDuplicates(userID string, up *pendingUpload) DuplicateResponse {
	out := DuplicateResponse{Error: "already in the library"}
	title := trimDefault(up.meta.title, strings.TrimSuffix(up.fileName, filepath.Ext(up.fileName)))
	duration := up.meta.duration
	if duration <= 0 {
		duration = up.clientDur
	}
	if duration <= 0 {
		duration = probeDuration(filepath.Join(s.dataDir, up.savedPath))
	}
	out.Upload.Title, out.Upload.Artist, out.Upload.Album = title, up.meta.artist, up.meta.album
	out.Upload.Duration, out.Upload.FileName, out.Upload.MimeType = duration, up.fileName, up.mimeType
	if fi, err := os.Stat(filepath.Join(s.dataDir, up.savedPath)); err == nil {
		out.Upload.FileSize = fi.Size()
	}
	out.Upload.StorageBytes = out.Upload.FileSize + compatibleCopyBytes(filepath.Ext(up.savedPath), duration)

	seen := map[string]bool{}
	add := func(t *Track, reason string) {
		if t == nil || seen[t.ID] {
			return
		}
		seen[t.ID] = true
		out.Matches = append(out.Matches, DuplicateMatch{Track: *t, Reason: reason})
	}

	if up.hash != "" {
		rows, err := s.db.Query(libraryTrackSelect+` WHERE t.file_hash = ?`, append(trackSelectArgs(userID), up.hash)...)
		if err == nil {
			for rows.Next() {
				if t, _, _, err := scanTrack(rows.Scan); err == nil {
					add(t, "same file")
				}
			}
			rows.Close()
		}
	}

	q := songQuery{
		title:    title,
		artist:   up.meta.artist,
		duration: duration,
		combined: up.meta.title == "" || strings.TrimSpace(up.meta.artist) == "",
	}
	for _, m := range s.findSameSong(userID, q, true) {
		t := m.Track
		add(&t, m.Reason)
	}
	return out
}

var (
	bracketRe = regexp.MustCompile(`\s*[\(\[][^\)\]]*[\)\]]`)
	featRe    = regexp.MustCompile(`(?i)\s+(feat|ft)\.?\s.*$`)
)

func coreTitle(s string) string {
	return normalizeForMatch(featRe.ReplaceAllString(bracketRe.ReplaceAllString(s, ""), ""))
}

var packagingTagPrefixes = []string{"feat", "ft", "featuring", "prod", "produced by", "from", "with", "official"}

var packagingTagWords = map[string]bool{
	"official": true, "music": true, "video": true, "audio": true, "lyric": true, "lyrics": true,
	"visualizer": true, "visualiser": true, "hd": true, "hq": true, "4k": true, "1080p": true, "720p": true,
	"explicit": true, "clean": true, "original": true, "mix": true, "version": true, "mv": true,
	"remaster": true, "remastered": true, "full": true, "song": true, "ost": true, "soundtrack": true,
	"score": true, "theme": true, "album": true, "single": true, "release": true, "ncs": true,
	"monstercat": true, "no": true, "copyright": true, "free": true, "download": true,
}

func isPackagingTag(tag string) bool {
	for _, p := range packagingTagPrefixes {
		if tag == p || strings.HasPrefix(tag, p+" ") {
			return true
		}
	}
	for _, w := range strings.Fields(tag) {
		if !packagingTagWords[w] && !(len(w) == 4 && strings.Trim(w, "0123456789") == "") {
			return false
		}
	}
	return true
}

func titleTags(s string) string {
	var tags []string
	for _, m := range bracketRe.FindAllString(s, -1) {
		if tag := normalizeForMatch(m); tag != "" && !isPackagingTag(tag) {
			tags = append(tags, tag)
		}
	}
	slices.Sort(tags)
	return strings.Join(tags, "|")
}

func sameCoreTitle(a, b string) bool {
	core := coreTitle(a)
	return core != "" && core == coreTitle(b) && titleTags(a) == titleTags(b)
}

func (s *Server) findSameSong(userID string, q songQuery, otherArtists bool) []DuplicateMatch {
	lib, err := s.loadSongLibrary(userID)
	if err != nil {
		logErr("duplicate check", err)
		return nil
	}
	var matches []songMatch
	for _, m := range lib.match(q) {
		if otherArtists || m.relation != artistsDiffer {
			matches = append(matches, m)
		}
	}
	if len(matches) == 0 {
		return nil
	}
	marks := make([]string, len(matches))
	args := trackSelectArgs(userID)
	for i, m := range matches {
		marks[i] = "?"
		args = append(args, m.entry.id)
	}
	rows, err := s.db.Query(libraryTrackSelect+` WHERE t.id IN (`+strings.Join(marks, ",")+`)`, args...)
	if err != nil {
		logErr("duplicate check", err)
		return nil
	}
	defer rows.Close()
	byID := map[string]*Track{}
	for rows.Next() {
		if t, _, _, err := scanTrack(rows.Scan); err == nil {
			byID[t.ID] = t
		}
	}
	out := make([]DuplicateMatch, 0, len(matches))
	for _, m := range matches {
		if t := byID[m.entry.id]; t != nil {
			out = append(out, DuplicateMatch{Track: *t, Reason: m.reason})
		}
	}
	return out
}

func sameSongPair(a, b *Track) (bool, string) {
	if foldForMatch(a.Title) == "" || foldForMatch(b.Title) == "" {
		return false, ""
	}
	exact := foldForMatch(a.Title) == foldForMatch(b.Title)
	if !exact && !sameTitleKeys(a.Title, b.Title) {
		return false, ""
	}
	relation := relateArtists(a.Artist, b.Artist)
	known := a.Duration > 0 && b.Duration > 0
	gap := math.Abs(a.Duration - b.Duration)
	switch {
	case exact && relation == artistsAgree:
		return true, "same title and artist"
	case relation == artistsAgree && (!known || gap <= sameSongSlack):
		return true, "same song"
	case relation == artistsDiffer:
		return false, ""
	case known && gap <= unknownArtistSlack:
		return true, "same title and length"
	}
	return false, ""
}

func swappedPair(a, b *Track) bool {
	return foldForMatch(a.Title) != "" && foldForMatch(a.Title) == foldForMatch(dropPlaceholder(b.Artist, "Unknown Artist")) &&
		foldForMatch(b.Title) == foldForMatch(dropPlaceholder(a.Artist, "Unknown Artist")) &&
		foldForMatch(a.Title) != foldForMatch(b.Title)
}

type DuplicateGroup struct {
	Reason string  `json:"reason"`
	Tracks []Track `json:"tracks"`
}

// Comparing the songs of a large library takes a while, so there is one search
// at a time.
var duplicateScan = make(chan struct{}, 1)

func (s *Server) handleLibraryDuplicates(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	select {
	case duplicateScan <- struct{}{}:
		defer func() { <-duplicateScan }()
	case <-r.Context().Done():
		return
	}
	rows, err := s.db.Query(libraryTrackSelect+` ORDER BY t.created_at ASC`, trackSelectArgs(u.ID)...)
	if err != nil {
		s.internalErr(w, "list tracks", err)
		return
	}
	var tracks []*Track
	for rows.Next() {
		if t, _, _, err := scanTrack(rows.Scan); err == nil {
			tracks = append(tracks, t)
		}
	}
	rows.Close()

	buckets := map[string][]int{}
	for i, t := range tracks {
		if key := foldedCore(t.Title); key != "" {
			buckets[key] = append(buckets[key], i)
		}
	}
	parent := make([]int, len(tracks))
	for i := range parent {
		parent[i] = i
	}
	var find func(int) int
	find = func(i int) int {
		for parent[i] != i {
			parent[i] = parent[parent[i]]
			i = parent[i]
		}
		return i
	}
	reasons := map[int]string{}
	join := func(i, j int, why string) {
		ra, rb := find(i), find(j)
		if ra != rb {
			parent[rb] = ra
			if reasons[ra] == "" {
				reasons[ra] = reasons[rb]
			}
		}
		if reasons[ra] == "" || why == "same title and artist" {
			reasons[ra] = why
		}
	}
	for _, idx := range buckets {
		for x := 0; x < len(idx); x++ {
			if r.Context().Err() != nil {
				return
			}
			for y := x + 1; y < len(idx); y++ {
				if ok, why := sameSongPair(tracks[idx[x]], tracks[idx[y]]); ok {
					join(idx[x], idx[y], why)
				}
			}
		}
	}
	for i, t := range tracks {
		if r.Context().Err() != nil {
			return
		}
		for _, j := range buckets[foldedCore(dropPlaceholder(t.Artist, "Unknown Artist"))] {
			if j > i && swappedPair(t, tracks[j]) {
				join(i, j, "same song, with artist and title swapped")
			}
		}
		q := songQuery{title: t.Title, artist: t.Artist, duration: t.Duration, combined: true}
		guesses := q.guesses()
		for _, g := range guesses[1:] {
			for _, j := range buckets[foldedCore(g.title)] {
				if j == i {
					continue
				}
				other := tracks[j]
				entry := &libraryEntry{id: other.ID, title: other.Title, artist: other.Artist, duration: other.Duration}
				if strength, relation, why := rateMatch(g, q, entry); strength != matchNone && relation != artistsDiffer {
					join(i, j, why)
				}
			}
		}
	}
	groupsByRoot := map[int]*DuplicateGroup{}
	var order []int
	for i, t := range tracks {
		root := find(i)
		if root == i && reasons[i] == "" {
			continue
		}
		g := groupsByRoot[root]
		if g == nil {
			g = &DuplicateGroup{Reason: reasons[root]}
			groupsByRoot[root] = g
			order = append(order, root)
		}
		g.Tracks = append(g.Tracks, *t)
	}
	out := []DuplicateGroup{}
	for _, root := range order {
		if g := groupsByRoot[root]; len(g.Tracks) > 1 {
			if g.Reason == "" {
				g.Reason = "same title"
			}
			out = append(out, *g)
		}
	}
	writeJSON(w, http.StatusOK, out)
}

const maxPendingPerUser = 10

var pendingUploads = struct {
	sync.Mutex
	byID map[string]*pendingUpload
}{byID: map[string]*pendingUpload{}}

func pendingBytesFor(userID string) int64 {
	pendingUploads.Lock()
	defer pendingUploads.Unlock()
	var total int64
	for _, up := range pendingUploads.byID {
		if up.userID == userID && time.Since(up.heldAt) <= pendingUploadTTL {
			total += up.size
		}
	}
	return total
}

func (s *Server) holdUpload(up *pendingUpload) string {
	buf := make([]byte, 12)
	_, _ = rand.Read(buf)
	id := hex.EncodeToString(buf)
	up.heldAt = time.Now()
	// tmp is emptied at every start, when the list of held uploads is gone too.
	held := filepath.Join("tmp", filepath.Base(up.savedPath))
	if err := os.Rename(filepath.Join(s.dataDir, up.savedPath), filepath.Join(s.dataDir, held)); err == nil {
		up.savedPath = held
	} else {
		logErr("hold upload", err)
	}
	var evicted []string
	pendingUploads.Lock()
	for {
		count := 0
		oldestID := ""
		var oldest *pendingUpload
		for k, existing := range pendingUploads.byID {
			if existing.userID != up.userID {
				continue
			}
			count++
			if oldest == nil || existing.heldAt.Before(oldest.heldAt) {
				oldestID, oldest = k, existing
			}
		}
		if count < maxPendingPerUser || oldest == nil {
			break
		}
		delete(pendingUploads.byID, oldestID)
		evicted = append(evicted, filepath.Join(s.dataDir, oldest.savedPath))
	}
	pendingUploads.byID[id] = up
	pendingUploads.Unlock()
	for _, p := range evicted {
		os.Remove(p)
	}
	return id
}

func (s *Server) returnPendingUpload(id string, up *pendingUpload) {
	pendingUploads.Lock()
	pendingUploads.byID[id] = up
	pendingUploads.Unlock()
}

func (s *Server) takePendingUpload(id, userID string) *pendingUpload {
	pendingUploads.Lock()
	defer pendingUploads.Unlock()
	up := pendingUploads.byID[id]
	if up == nil || up.userID != userID {
		return nil
	}
	delete(pendingUploads.byID, id)
	return up
}

func (s *Server) expirePendingUploads() {
	pendingUploads.Lock()
	var stale []*pendingUpload
	for id, up := range pendingUploads.byID {
		if time.Since(up.heldAt) > pendingUploadTTL {
			stale = append(stale, up)
			delete(pendingUploads.byID, id)
		}
	}
	pendingUploads.Unlock()
	for _, up := range stale {
		os.Remove(filepath.Join(s.dataDir, up.savedPath))
	}
}

func (s *Server) startPendingUploadSweeper() {
	go func() {
		for {
			time.Sleep(5 * time.Minute)
			s.expirePendingUploads()
		}
	}()
}

func (s *Server) handleConfirmUpload(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	up := s.takePendingUpload(r.PathValue("id"), u.ID)
	if up == nil {
		writeErr(w, http.StatusNotFound, "that upload is no longer waiting — please upload the file again")
		return
	}
	absPath := filepath.Join(s.dataDir, up.savedPath)
	fi, err := os.Stat(absPath)
	if err != nil {
		writeErr(w, http.StatusNotFound, "that upload is no longer waiting — please upload the file again")
		return
	}
	hold, err := s.holdQuota(u.ID, fi.Size())
	if err != nil {
		os.Remove(absPath)
		s.writeStatusErr(w, "check quota", err)
		return
	}
	defer hold.release()
	rel := filepath.Join("uploads", filepath.Base(up.savedPath))
	if err := os.Rename(absPath, filepath.Join(s.dataDir, rel)); err != nil {
		os.Remove(absPath)
		s.internalErr(w, "store upload", err)
		return
	}
	up.savedPath = rel
	s.finalizeUpload(w, r, up, hold)
}

func (s *Server) handleReplaceWithUpload(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	var body struct {
		TrackID string `json:"trackId"`
	}
	if err := jsonDecodeStrict(r, w, &body); err != nil {
		return
	}
	if body.TrackID == "" {
		writeErr(w, http.StatusBadRequest, "missing trackId")
		return
	}
	pendingID := r.PathValue("id")
	up := s.takePendingUpload(pendingID, u.ID)
	if up == nil {
		writeErr(w, http.StatusNotFound, "that upload is no longer waiting — please upload the file again")
		return
	}
	absPath := filepath.Join(s.dataDir, up.savedPath)
	fi, err := os.Stat(absPath)
	if err != nil {
		writeErr(w, http.StatusNotFound, "that upload is no longer waiting — please upload the file again")
		return
	}
	t, oldRel, _, ok := s.getTrack(w, r, u.ID, body.TrackID)
	if !ok {
		s.returnPendingUpload(pendingID, up)
		return
	}
	if t.UploadedBy.ID != u.ID && !u.IsAdmin() {
		s.returnPendingUpload(pendingID, up)
		writeErr(w, http.StatusForbidden, "only the person who uploaded this track can replace it")
		return
	}
	if quota := userQuotaBytes(); quota > 0 {
		var oldBytes int64
		if t.UploadedBy.ID == u.ID {
			_ = s.db.QueryRow(`SELECT file_size + COALESCE(alt_size, 0) FROM tracks WHERE id = ?`, t.ID).Scan(&oldBytes)
		}
		if used, err := s.bytesUsedBy(u.ID); err == nil && used-oldBytes+fi.Size() > quota {
			os.Remove(absPath)
			writeErr(w, http.StatusInsufficientStorage,
				fmt.Sprintf("this file would exceed your storage limit (%s of %s used)", humanBytes(used), humanBytes(quota)))
			return
		}
	}
	if err := s.replaceTrackAudio(t, oldRel, up); errors.Is(err, errAudioBusy) {
		s.returnPendingUpload(pendingID, up)
		writeErr(w, http.StatusServiceUnavailable, "the server is busy; try again in a moment")
		return
	} else if err != nil {
		s.internalErr(w, "replace track audio", err)
		return
	}
	out, _, _, ok := s.getTrack(w, r, u.ID, t.ID)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, out)
}

var errAudioBusy = errors.New("the track's file is in use")

func (s *Server) replaceTrackAudio(t *Track, oldRel string, up *pendingUpload) error {
	id := t.ID
	ctx, cancel := context.WithTimeout(context.Background(), trimTimeout)
	defer cancel()
	release, ok := waitForAudio(ctx, id)
	if !ok {
		return errAudioBusy
	}
	defer release()
	stopCompatibleCopy(id)
	altRel := s.altPathFor(id)
	pendingAbs := filepath.Join(s.dataDir, up.savedPath)
	newRel := filepath.Join("uploads", id+strings.ToLower(filepath.Ext(up.savedPath)))
	newAbs := filepath.Join(s.dataDir, newRel)
	oldAbs := filepath.Join(s.dataDir, oldRel)

	var size int64
	if fi, err := os.Stat(pendingAbs); err == nil {
		size = fi.Size()
	}
	duration := up.meta.duration
	if duration <= 0 {
		duration = up.clientDur
	}
	if duration <= 0 {
		duration = probeDuration(pendingAbs)
	}
	if duration <= 0 {
		duration = t.Duration
	}

	if err := os.Rename(pendingAbs, newAbs); err != nil {
		os.Remove(pendingAbs)
		return err
	}
	_, err := s.db.Exec(`UPDATE tracks SET file_name = ?, file_path = ?, mime_type = ?, file_size = ?, file_hash = ?, duration = ?,
                alt_path = '', alt_mime = '', alt_size = 0, loudness = NULL, waveform_json = '', analyzed_at = '',
                edges_checked = 0, codec = '', updated_at = ? WHERE id = ?`,
		up.fileName, newRel, up.mimeType, size, up.hash, duration, nowRFC3339(), id)
	if err != nil {
		if newRel != oldRel {
			os.Remove(newAbs)
		}
		return err
	}

	if oldRel != newRel {
		os.Remove(oldAbs)
	}
	if altRel != "" && altRel != newRel {
		os.Remove(filepath.Join(s.dataDir, altRel))
	}
	s.lyricsForNewAudio(id, newAbs)

	if !t.HasCover && len(up.meta.picture) > 0 && safeCoverBytes(up.meta.picture) {
		if err := os.WriteFile(s.coverPath(id), shrinkCover(up.meta.picture), 0o644); err == nil {
			s.removeThumbnails(id)
			_, _ = s.db.Exec(`UPDATE tracks SET has_cover = 1, cover_source = ? WHERE id = ?`, coverFromFile, id)
			go s.updateCoverColor(id)
		} else {
			logErr("save cover", err)
		}
	}

	s.startCompatibleCopy(id, newRel)
	s.queueAnalysis(id)
	return nil
}

func (s *Server) handleDiscardUpload(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	if up := s.takePendingUpload(r.PathValue("id"), u.ID); up != nil {
		os.Remove(filepath.Join(s.dataDir, up.savedPath))
	}
	writeNoContent(w)
}
