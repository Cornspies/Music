package server

import "net/http"

// libraryOwner tells which library an account (a row of users) belongs to: a
// demo account has its own, everyone else shares one.
func libraryOwner(users string) string {
	return `CASE WHEN ` + users + `.role = '` + roleDemo + `' THEN ` + users + `.id ELSE '' END`
}

// sameLibrary and visibleTo list the accounts that qualify once per query,
// rather than looking up the owner of every row. The + stops SQLite from
// walking an index owner by owner instead, which would lose the row order.
func sameLibrary() string {
	return `+t.user_id IN (SELECT o.id FROM users o LEFT JOIN users v ON v.id = ?
		WHERE ` + libraryOwner("o") + ` = ` + libraryOwner("v") + `)`
}

func visibleTo(ownerCol string) string {
	return `+` + ownerCol + ` IN (SELECT o.id FROM users o JOIN users v ON v.id = ?
		WHERE v.role = '` + roleAdmin + `' OR ` + libraryOwner("o") + ` = ` + libraryOwner("v") + `)`
}

func (s *Server) canSeeTrack(w http.ResponseWriter, viewerID, trackID string) bool {
	var n int
	if err := s.db.QueryRow(`SELECT COUNT(1) FROM tracks t WHERE t.id = ? AND `+visibleTo("t.user_id"),
		trackID, viewerID).Scan(&n); err != nil {
		s.internalErr(w, "check track", err)
		return false
	}
	if n == 0 {
		writeErr(w, http.StatusNotFound, "track not found")
		return false
	}
	return true
}
