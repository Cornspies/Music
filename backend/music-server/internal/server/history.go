package server

import (
	"net/http"
	"strconv"
	"strings"
)

type PlayEvent struct {
	Track    Track  `json:"track"`
	PlayedAt string `json:"playedAt"`
}

type HistoryResponse struct {
	Events          []PlayEvent `json:"events"`
	ListenedSeconds float64     `json:"listenedSeconds"`
	PlayCount       int         `json:"playCount"`
	TrackCount      int         `json:"trackCount"`
	Next            string      `json:"next,omitempty"`
}

func (s *Server) recordPlay(userID, trackID string) {
	if _, err := s.db.Exec(`INSERT INTO play_events (user_id, track_id, played_at, listened_seconds) VALUES (?, ?, ?, 0)`,
		userID, trackID, nowRFC3339()); err != nil {
		logErr("record play", err)
		return
	}
	playsTotal.Inc()
}

const maxListenReport = 15 * 60

func (s *Server) handleTrackListened(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	id := r.PathValue("id")
	var body struct {
		Seconds float64 `json:"seconds"`
	}
	if err := jsonDecodeStrict(r, w, &body); err != nil {
		return
	}
	if body.Seconds <= 0 || body.Seconds > maxListenReport {
		writeNoContent(w)
		return
	}
	if _, err := s.db.Exec(`
		UPDATE play_events SET listened_seconds = listened_seconds + ?
		WHERE id = (SELECT id FROM play_events WHERE user_id = ? AND track_id = ? ORDER BY played_at DESC, id DESC LIMIT 1)`,
		body.Seconds, u.ID, id); err != nil {
		s.internalErr(w, "record listening", err)
		return
	}
	writeNoContent(w)
}

type playTotals struct {
	plays, tracks int
	seconds       float64
}

// playTotals adds up what someone played since a time, or ever when that is
// "". The plays are grouped first, so that each track is looked up only once.
func (s *Server) playTotals(userID, since string) (out playTotals, err error) {
	err = s.db.QueryRow(`
		SELECT COALESCE(SUM(pe.plays), 0), COUNT(1), COALESCE(SUM(pe.seconds), 0)
		FROM (SELECT track_id, COUNT(1) AS plays, SUM(listened_seconds) AS seconds
		      FROM play_events WHERE user_id = ? AND played_at > ? GROUP BY track_id) pe
		JOIN tracks t ON t.id = pe.track_id
		WHERE `+visibleTo("t.user_id"), userID, since, userID).Scan(&out.plays, &out.tracks, &out.seconds)
	return out, err
}

func (s *Server) handleHistory(w http.ResponseWriter, r *http.Request) {
	u := userFrom(r)
	q := r.URL.Query()

	limit := 50
	if n, err := strconv.Atoi(strings.TrimSpace(q.Get("limit"))); err == nil && n > 0 {
		limit = min(n, 500)
	}
	since := strings.TrimSpace(q.Get("since"))
	distinct := q.Get("distinct") == "1" || strings.EqualFold(q.Get("distinct"), "true")

	var totals playTotals
	beforeAt, beforeKey, _ := strings.Cut(strings.TrimSpace(q.Get("before")), "|")
	if beforeAt == "" {
		var err error
		if totals, err = s.playTotals(u.ID, since); err != nil {
			s.internalErr(w, "history totals", err)
			return
		}
	}
	var query string
	var args []any
	if distinct {
		query = trackSelect + `
			JOIN (SELECT track_id, MAX(played_at) AS played_at FROM play_events
			      WHERE user_id = ? AND played_at > ? GROUP BY track_id) pe ON pe.track_id = t.id
			WHERE ? = '' OR pe.played_at < ? OR (pe.played_at = ? AND t.id < ?)
			ORDER BY pe.played_at DESC, t.id DESC LIMIT ?`
		query = strings.Replace(query, "\nFROM tracks t", ",\n       pe.played_at, t.id\nFROM tracks t", 1)
		args = append(trackSelectArgs(u.ID), u.ID, since, beforeAt, beforeAt, beforeAt, beforeKey, limit)
	} else {
		eventID, _ := strconv.ParseInt(beforeKey, 10, 64)
		query = trackSelect + `
			WHERE pe.user_id = ? AND pe.played_at > ?
			  AND (? = '' OR pe.played_at < ? OR (pe.played_at = ? AND pe.id < ?))
			ORDER BY pe.played_at DESC, pe.id DESC LIMIT ?`
		query = strings.Replace(query, "\nFROM tracks t",
			",\n       pe.played_at, CAST(pe.id AS TEXT)\nFROM play_events pe CROSS JOIN tracks t ON t.id = pe.track_id", 1)
		args = append(trackSelectArgs(u.ID), u.ID, since, beforeAt, beforeAt, beforeAt, eventID, limit)
	}

	rows, err := s.db.Query(query, args...)
	if err != nil {
		s.internalErr(w, "list history", err)
		return
	}
	defer rows.Close()

	events := []PlayEvent{}
	next := ""
	for rows.Next() {
		var playedAt, key string
		t, _, _, err := scanTrackWith(rows.Scan, &playedAt, &key)
		if err != nil {
			s.internalErr(w, "scan history", err)
			return
		}
		events = append(events, PlayEvent{Track: *t, PlayedAt: playedAt})
		next = playedAt + "|" + key
	}
	if err := rows.Err(); err != nil {
		s.internalErr(w, "iterate history", err)
		return
	}
	if len(events) < limit {
		next = ""
	}
	writeJSON(w, http.StatusOK, HistoryResponse{
		Events: events, ListenedSeconds: totals.seconds, PlayCount: totals.plays, TrackCount: totals.tracks, Next: next,
	})
}

func scanTrackWith(scan func(dest ...any) error, extra ...any) (*Track, string, string, error) {
	return scanTrack(func(dest ...any) error {
		return scan(append(dest, extra...)...)
	})
}
