package server

import (
	"math"
	"net/http"
	"slices"
	"strings"
)

func (s *Server) handleListFavorites(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	rows, err := s.db.Query(trackSelect+`
                JOIN favorites fav ON fav.track_id = t.id AND fav.user_id = ?
                ORDER BY fav.created_at DESC`, append(trackSelectArgs(u.ID), u.ID)...)
	if err != nil {
		s.internalErr(w, "list favorites", err)
		return
	}
	defer rows.Close()

	tracks := []*Track{}
	for rows.Next() {
		t, _, _, err := scanTrack(rows.Scan)
		if err != nil {
			s.internalErr(w, "scan favorite", err)
			return
		}
		tracks = append(tracks, t)
	}
	writeJSON(w, http.StatusOK, tracks)
}

func (s *Server) handleAddFavorite(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	trackID := r.PathValue("trackId")

	if !s.canSeeTrack(w, u.ID, trackID) {
		return
	}
	res, err := s.db.Exec(`INSERT OR IGNORE INTO favorites (user_id, track_id, created_at) VALUES (?,?,?)`,
		u.ID, trackID, nowRFC3339())
	if err != nil {
		s.internalErr(w, "add favorite", err)
		return
	}
	if n, _ := res.RowsAffected(); n > 0 {
		s.noteFavoriteChange(u.ID, trackID)
	}
	writeNoContent(w)
}

func (s *Server) noteFavoriteChange(userID, trackID string) {
	if _, err := s.db.Exec(`INSERT INTO favorite_changes (user_id, track_id, changed_at) VALUES (?, ?, ?)
		ON CONFLICT(user_id, track_id) DO UPDATE SET changed_at = excluded.changed_at`, userID, trackID, nowRFC3339()); err != nil {
		logErr("note favorite change", err)
	}
}

func (s *Server) handleRemoveFavorite(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	trackID := r.PathValue("trackId")
	res, err := s.db.Exec(`DELETE FROM favorites WHERE user_id = ? AND track_id = ?`, u.ID, trackID)
	if err != nil {
		s.internalErr(w, "remove favorite", err)
		return
	}
	if n, _ := res.RowsAffected(); n > 0 {
		s.noteFavoriteChange(u.ID, trackID)
	}
	writeNoContent(w)
}

type Album struct {
	Name          string  `json:"name"`
	Artist        string  `json:"artist"`
	TrackCount    int     `json:"trackCount"`
	TotalDuration float64 `json:"totalDuration"`
	HasCover      bool    `json:"hasCover"`
	CoverTrackID  string  `json:"coverTrackId"`
	ArtistCount   int     `json:"artistCount"`
}

var albumGroupSelect = `
                SELECT
                        COALESCE(NULLIF(t.album, ''), 'Unknown Album') AS album_name,
                        ` + effectiveAlbumArtist + ` AS album_by,
                        COUNT(*),
                        COALESCE(SUM(t.duration), 0),
                        MAX(t.has_cover),
                        -- the oldest track that has a cover, behind its date
                        COALESCE(MIN(CASE WHEN t.has_cover = 1 THEN t.created_at || '|' || t.id END), ''),
                        COUNT(DISTINCT t.artist)
                FROM tracks t
                WHERE ` + visibleTo("t.user_id") + `
                GROUP BY album_name, album_by`

func (s *Server) scanAlbums(w http.ResponseWriter, query string, args ...any) ([]*Album, bool) {
	rows, err := s.db.Query(query, args...)
	if err != nil {
		s.internalErr(w, "list albums", err)
		return nil, false
	}
	defer rows.Close()
	albums := []*Album{}
	for rows.Next() {
		var a Album
		var hasCover int
		var cover string
		if err := rows.Scan(&a.Name, &a.Artist, &a.TrackCount, &a.TotalDuration, &hasCover, &cover, &a.ArtistCount); err != nil {
			s.internalErr(w, "scan album", err)
			return nil, false
		}
		a.HasCover = hasCover == 1
		_, a.CoverTrackID, _ = strings.Cut(cover, "|")
		albums = append(albums, &a)
	}
	if err := rows.Err(); err != nil {
		s.internalErr(w, "iterate albums", err)
		return nil, false
	}
	return albums, true
}

type Artist struct {
	Name          string  `json:"name"`
	TrackCount    int     `json:"trackCount"`
	TotalDuration float64 `json:"totalDuration"`
}

func (s *Server) handleListAlbums(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	albums, ok := s.scanAlbums(w, `SELECT * FROM (`+albumGroupSelect+`) ORDER BY album_name COLLATE NOCASE ASC`, u.ID)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, albums)
}

func (s *Server) handleListArtists(w http.ResponseWriter, r *http.Request) {
	artists, err := s.libraryArtists(userFrom(r).ID, "")
	if err != nil {
		s.internalErr(w, "list artists", err)
		return
	}
	writeJSON(w, http.StatusOK, artists)
}

func (s *Server) libraryArtists(userID, filter string) ([]*Artist, error) {
	rows, err := s.db.Query(`SELECT t.artist, t.duration FROM tracks t WHERE `+visibleTo("t.user_id"), userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	type tally struct {
		artist   Artist
		spelling map[string]int
	}
	byKey := map[string]*tally{}
	var order []string
	filter = artistKey(filter)
	for rows.Next() {
		var credit string
		var duration float64
		if err := rows.Scan(&credit, &duration); err != nil {
			return nil, err
		}
		for _, ref := range creditedArtists(credit) {
			if filter != "" && !strings.Contains(ref.key, filter) {
				continue
			}
			t := byKey[ref.key]
			if t == nil {
				t = &tally{spelling: map[string]int{}}
				byKey[ref.key] = t
				order = append(order, ref.key)
			}
			t.artist.TrackCount++
			t.artist.TotalDuration += duration
			t.spelling[ref.name]++
		}
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	out := make([]*Artist, 0, len(order))
	for _, key := range order {
		t := byKey[key]
		best := 0
		for name, n := range t.spelling {
			if n > best || n == best && name < t.artist.Name {
				t.artist.Name, best = name, n
			}
		}
		a := t.artist
		out = append(out, &a)
	}
	slices.SortFunc(out, func(a, b *Artist) int {
		return strings.Compare(strings.ToLower(a.Name), strings.ToLower(b.Name))
	})
	return out, nil
}

func creditedArtists(credit string) []artistRef {
	if refs := artistRefs(dropPlaceholder(credit, "Unknown Artist")); len(refs) > 0 {
		return refs
	}
	return artistRefs("Unknown Artist")
}

// artistCount is len(libraryArtists(userID, "")) without building the list.
func (s *Server) artistCount(userID string) (int, error) {
	rows, err := s.db.Query(`SELECT DISTINCT t.artist FROM tracks t WHERE `+visibleTo("t.user_id"), userID)
	if err != nil {
		return 0, err
	}
	defer rows.Close()
	keys := map[string]bool{}
	for rows.Next() {
		var credit string
		if err := rows.Scan(&credit); err != nil {
			return 0, err
		}
		for _, ref := range creditedArtists(credit) {
			keys[ref.key] = true
		}
	}
	return len(keys), rows.Err()
}

// recentlyPlayedIDs returns the ten tracks the listener played last, newest
// first. It reads the plays from the newest back and stops once ten tracks
// are known, instead of grouping the whole history. play_stats is no
// shortcut here: its last_played_at is stamped separately from the play, and
// counts carried over from before the history have no plays behind them.
func (s *Server) recentlyPlayedIDs(userID string) ([]string, error) {
	const limit = 10
	rows, err := s.db.Query(`
                SELECT pe.track_id, pe.played_at
                FROM play_events pe CROSS JOIN tracks t ON t.id = pe.track_id
                WHERE pe.user_id = ? AND `+visibleTo("t.user_id")+`
                ORDER BY pe.played_at DESC`, userID, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	type lastPlay struct{ id, at string }
	var found []lastPlay
	seen := map[string]bool{}
	for rows.Next() {
		var p lastPlay
		if err := rows.Scan(&p.id, &p.at); err != nil {
			return nil, err
		}
		if len(found) >= limit && p.at != found[limit-1].at {
			break
		}
		if !seen[p.id] {
			seen[p.id] = true
			found = append(found, p)
		}
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	// Tracks last played in the same second come out by id, as they did from
	// the grouped query.
	slices.SortFunc(found, func(a, b lastPlay) int {
		if a.at != b.at {
			return strings.Compare(b.at, a.at)
		}
		return strings.Compare(a.id, b.id)
	})
	ids := make([]string, 0, limit)
	for _, p := range found[:min(len(found), limit)] {
		ids = append(ids, p.id)
	}
	return ids, nil
}

func (s *Server) handleSearch(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	q := strings.TrimSpace(r.URL.Query().Get("q"))

	result := map[string]any{"tracks": []*Track{}, "albums": []*Album{}, "artists": []*Artist{}, "playlists": []*Playlist{}}
	if q == "" {
		writeJSON(w, http.StatusOK, result)
		return
	}
	like := "%" + likeEscape(q) + "%"
	match := `(t.title LIKE ? ESCAPE '\' OR t.artist LIKE ? ESCAPE '\' OR t.album LIKE ? ESCAPE '\' OR t.genre LIKE ? ESCAPE '\')`
	limit := 50
	if r.URL.Query().Get("tracks") == "all" {
		limit = math.MaxInt
	}

	// Only what decides the order is read for every match, and everything
	// about a track just for those that are sent.
	rows, err := s.db.Query(`SELECT t.id FROM tracks t
                LEFT JOIN play_stats ps ON ps.track_id = t.id AND ps.user_id = ?
                WHERE `+match+` AND `+visibleTo("t.user_id")+`
                ORDER BY COALESCE(ps.plays, 0) DESC, t.created_at DESC`, u.ID, like, like, like, like, u.ID)
	if err != nil {
		s.internalErr(w, "search tracks", err)
		return
	}
	defer rows.Close()
	var ids []string
	tracksTotal := 0
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			s.internalErr(w, "scan search track", err)
			return
		}
		if tracksTotal++; len(ids) < limit {
			ids = append(ids, id)
		}
	}
	if err := rows.Err(); err != nil {
		s.internalErr(w, "iterate search tracks", err)
		return
	}
	tracks, err := s.tracksByIDs(u.ID, ids)
	if err != nil {
		s.internalErr(w, "load search tracks", err)
		return
	}
	result["tracks"] = tracks
	result["tracksTotal"] = tracksTotal

	albums, ok := s.scanAlbums(w, albumGroupSelect+`
                HAVING album_name LIKE ? ESCAPE '\' OR album_by LIKE ? ESCAPE '\' OR MAX(t.artist LIKE ? ESCAPE '\')
                ORDER BY album_name COLLATE NOCASE ASC LIMIT 25`, u.ID, like, like, like)
	if !ok {
		return
	}
	result["albums"] = albums

	artists, err := s.libraryArtists(u.ID, q)
	if err != nil {
		s.internalErr(w, "search artists", err)
		return
	}
	if len(artists) > 25 {
		artists = artists[:25]
	}
	result["artists"] = artists

	rows4, err := s.db.Query(playlistSelect+`
                WHERE (p.user_id = ? OR p.is_public = 1) AND `+visibleTo("p.user_id")+` AND p.name LIKE ? ESCAPE '\'
                ORDER BY p.created_at DESC LIMIT 25`, append(playlistSelectArgs(u.ID), u.ID, u.ID, like)...)
	if err != nil {
		s.internalErr(w, "search playlists", err)
		return
	}
	defer rows4.Close()
	playlists := []*Playlist{}
	for rows4.Next() {
		p, err := scanPlaylist(rows4.Scan, u.ID)
		if err != nil {
			s.internalErr(w, "scan search playlist", err)
			return
		}
		playlists = append(playlists, p)
	}
	result["playlists"] = playlists

	writeJSON(w, http.StatusOK, result)
}

func (s *Server) handleStats(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)

	stats := map[string]any{}
	var trackCount, artistCount, albumCount, favoriteCount, playlistCount int
	var totalDuration float64

	if err := s.db.QueryRow(`
                SELECT COUNT(*), COALESCE(SUM(t.duration),0), COUNT(DISTINCT COALESCE(NULLIF(t.album,''),'Unknown Album'))
                FROM tracks t WHERE `+visibleTo("t.user_id"), u.ID).
		Scan(&trackCount, &totalDuration, &albumCount); err != nil {
		s.internalErr(w, "stats tracks", err)
		return
	}
	if n, err := s.artistCount(u.ID); err == nil {
		artistCount = n
	}
	if err := s.db.QueryRow(`SELECT COUNT(1) FROM favorites WHERE user_id = ?`, u.ID).Scan(&favoriteCount); err != nil {
		s.internalErr(w, "stats favorites", err)
		return
	}
	if err := s.db.QueryRow(`SELECT COUNT(1) FROM playlists WHERE user_id = ?`, u.ID).Scan(&playlistCount); err != nil {
		s.internalErr(w, "stats playlists", err)
		return
	}

	totals, err := s.playTotals(u.ID, "")
	if err != nil {
		s.internalErr(w, "stats listening", err)
		return
	}
	stats["listenedSeconds"] = totals.seconds
	stats["playCount"] = totals.plays

	stats["trackCount"] = trackCount
	stats["totalDuration"] = totalDuration
	stats["artistCount"] = artistCount
	stats["albumCount"] = albumCount
	stats["favoriteCount"] = favoriteCount
	stats["playlistCount"] = playlistCount

	// Driven from play_stats, whose (user_id, plays DESC) index gives the
	// order. The last two terms spell out the order in which rows equal in
	// the first two used to come out of the scan over tracks.
	rows, err := s.db.Query(strings.Replace(trackSelect, "\nFROM tracks t", "\nFROM play_stats top CROSS JOIN tracks t ON t.id = top.track_id", 1)+`
                WHERE top.user_id = ? AND top.plays > 0
                ORDER BY top.plays DESC, t.created_at DESC, t.user_id, t.rowid LIMIT 10`, append(trackSelectArgs(u.ID), u.ID)...)
	if err != nil {
		s.internalErr(w, "stats most played", err)
		return
	}
	defer rows.Close()
	mostPlayed := []*Track{}
	for rows.Next() {
		t, _, _, err := scanTrack(rows.Scan)
		if err != nil {
			s.internalErr(w, "scan most played", err)
			return
		}
		mostPlayed = append(mostPlayed, t)
	}
	stats["mostPlayed"] = mostPlayed

	recentIDs, err := s.recentlyPlayedIDs(u.ID)
	if err != nil {
		s.internalErr(w, "stats recently played", err)
		return
	}
	recentlyPlayed, err := s.tracksByIDs(u.ID, recentIDs)
	if err != nil {
		s.internalErr(w, "scan recently played", err)
		return
	}
	stats["recentlyPlayed"] = recentlyPlayed

	writeJSON(w, http.StatusOK, stats)
}
