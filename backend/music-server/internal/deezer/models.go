package deezer

import "strings"

const (
	QualityFLAC    = "FLAC"
	QualityMP3_320 = "MP3_320"
	QualityMP3_256 = "MP3_256"
	QualityMP3_128 = "MP3_128"
)

type UserInfo struct {
	Name          string `json:"name"`
	IsFreeAccount bool   `json:"isFreeAccount"`
}

type Track struct {
	ID            int64   `json:"id"`
	Title         string  `json:"title"`
	Artist        string  `json:"artist"`
	Album         string  `json:"album"`
	Duration      float64 `json:"duration"`
	TrackPosition int     `json:"trackPosition,omitempty"`
	DiskNumber    int     `json:"diskNumber,omitempty"`
	ReleaseDate   string  `json:"releaseDate,omitempty"`
	Genre         string  `json:"genre,omitempty"`
	CoverSmall    string  `json:"coverSmall,omitempty"`
	CoverMedium   string  `json:"coverMedium,omitempty"`
	CoverBig      string  `json:"coverBig,omitempty"`
	CoverXL       string  `json:"coverXl,omitempty"`
	Link          string  `json:"link,omitempty"`
	Preview       string  `json:"preview,omitempty"`
}

func (t *Track) BestCoverURL() string {
	if t.CoverXL != "" {
		return t.CoverXL
	}
	if t.CoverBig != "" {
		return t.CoverBig
	}
	if t.CoverMedium != "" {
		return t.CoverMedium
	}
	return t.CoverSmall
}

type Album struct {
	Title       string  `json:"title"`
	Artist      string  `json:"artist"`
	CoverSmall  string  `json:"coverSmall,omitempty"`
	CoverMedium string  `json:"coverMedium,omitempty"`
	CoverBig    string  `json:"coverBig,omitempty"`
	CoverXL     string  `json:"coverXl,omitempty"`
	ReleaseDate string  `json:"releaseDate,omitempty"`
	Genre       string  `json:"genre,omitempty"`
	NbTracks    int     `json:"nbTracks,omitempty"`
	Tracks      []Track `json:"tracks,omitempty"`
}

type Playlist struct {
	Title    string  `json:"title"`
	NbTracks int     `json:"nbTracks,omitempty"`
	Tracks   []Track `json:"tracks,omitempty"`
}

func IsKnownQuality(quality string) bool {
	switch strings.ToUpper(strings.TrimSpace(quality)) {
	case QualityFLAC, QualityMP3_320, QualityMP3_256, QualityMP3_128:
		return true
	}
	return false
}

func QualityCode(quality string) int {
	switch strings.ToUpper(quality) {
	case QualityFLAC:
		return 9
	case QualityMP3_320:
		return 3
	case QualityMP3_256:
		return 5
	case QualityMP3_128:
		return 1
	default:
		return 3
	}
}

func QualityExt(quality string) string {
	switch strings.ToUpper(quality) {
	case QualityFLAC:
		return ".flac"
	default:
		return ".mp3"
	}
}

func FallbackQualities(quality string) []string {
	switch strings.ToUpper(quality) {
	case QualityFLAC:
		return []string{QualityMP3_320, QualityMP3_128}
	case QualityMP3_320:
		return []string{QualityMP3_128}
	case QualityMP3_256:
		return []string{QualityMP3_128}
	default:
		return nil
	}
}
