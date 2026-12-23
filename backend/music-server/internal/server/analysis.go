package server

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"music-server/internal/config"
)

const (
	waveformBuckets    = 200
	waveformSampleRate = 4000
	waveformBlock      = 16 // samples
	analysisTimeout    = 5 * time.Minute
	analysisQueueDepth = 4096
)

var analysisQueue = make(chan string, analysisQueueDepth)

func (s *Server) queueAnalysis(trackID string) {
	s.queueAudioInfo(trackID)
	if config.Flag("MUSIC_DISABLE_ANALYSIS") {
		return
	}
	select {
	case analysisQueue <- trackID:
	default:
		log.Printf("analysis: queue full, deferring track %s to next start", trackID)
	}
}

func (s *Server) StartBackgroundWork() {
	s.initDiscoverSources()
	s.startImportWorker()
	s.startShareCleanup()
	s.startListenSweeper()
	go s.backfillCoverColors()
	s.startMetadataWorker()
	s.startPendingUploadSweeper()
	go s.repairMissingCovers()
	go s.backfillCompatibleCopies()
	s.startAudioInfoWorker()
	if config.Flag("MUSIC_DISABLE_ANALYSIS") {
		log.Printf("music-server analysis: disabled")
		return
	}
	if !TranscodingAvailable() {
		log.Printf("music-server analysis: ffmpeg not found, loudness/waveform analysis is off")
		return
	}
	go s.analysisWorker()
	go s.backfillAnalysis()
	if autoTrimEnabled() {
		go s.backfillEdgeChecks()
	}
}

func (s *Server) backfillEdgeChecks() {
	defer logPanic("silence trim backfill")
	rows, err := s.db.Query(`SELECT id FROM tracks WHERE edges_checked = 0 AND COALESCE(analyzed_at, '') <> '' ORDER BY created_at ASC`)
	if err != nil {
		logErr("silence trim backfill", err)
		return
	}
	var ids []string
	for rows.Next() {
		var id string
		if rows.Scan(&id) == nil {
			ids = append(ids, id)
		}
	}
	rows.Close()
	if len(ids) == 0 {
		return
	}
	log.Printf("trim: checking %d track(s) for silence at the start and end, in the background", len(ids))
	feedAnalysis(ids)
}

func (s *Server) analysisWorker() {
	for id := range analysisQueue {
		func() {
			defer logPanic("analysis of track " + id)
			ctx, cancel := context.WithTimeout(context.Background(), analysisTimeout)
			release, ok := waitForAudio(ctx, id)
			cancel()
			if !ok {
				return
			}
			defer release()
			transcodeSlots <- struct{}{}
			defer func() { <-transcodeSlots }()
			setAnalysing(id)
			defer setAnalysing("")
			s.analyzeTrack(id)
		}()
	}
}

func (s *Server) backfillAnalysis() {
	rows, err := s.db.Query(`SELECT id FROM tracks WHERE COALESCE(analyzed_at, '') = '' ORDER BY created_at ASC`)
	if err != nil {
		logErr("analysis backfill", err)
		return
	}
	var ids []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err == nil {
			ids = append(ids, id)
		}
	}
	rows.Close()
	if len(ids) == 0 {
		return
	}
	log.Printf("analysis: %d track(s) to analyse in the background", len(ids))
	feedAnalysis(ids)
}

// audioInUse holds the tracks whose file is being analysed, cut or replaced.
// Two of these at once would cut at the wrong times, or put an old file in the
// place of a new one.
var audioInUse sync.Map

// waitForAudio reserves a track's file once nothing else is working on it.
func waitForAudio(ctx context.Context, trackID string) (release func(), ok bool) {
	for {
		if _, busy := audioInUse.LoadOrStore(trackID, true); !busy {
			return func() { audioInUse.Delete(trackID) }, true
		}
		select {
		case <-time.After(100 * time.Millisecond):
		case <-ctx.Done():
			return nil, false
		}
	}
}

func (s *Server) analyzeTrack(trackID string) {
	var rel, analyzedAt, hash string
	var edgesChecked int
	if err := s.db.QueryRow(`SELECT file_path, COALESCE(analyzed_at, ''), edges_checked, file_hash FROM tracks WHERE id = ?`, trackID).
		Scan(&rel, &analyzedAt, &edgesChecked, &hash); err != nil {
		return
	}
	trim := edgesChecked == 0 && autoTrimEnabled()
	if analyzedAt != "" && !trim {
		// Queued twice, e.g. by a re-check started while one was running.
		return
	}
	abs := filepath.Join(s.dataDir, rel)

	ctx, cancel := context.WithTimeout(context.Background(), analysisTimeout)
	defer cancel()

	bin := ffmpegBinary()
	var scan *audioScan
	if trim {
		var trimmed bool
		var err error
		if analyzedAt != "" {
			trimmed, err = s.trimSilentEdges(ctx, trackID, rel)
		} else {
			scan, trimmed, err = s.scanAndTrim(ctx, bin, trackID, rel)
		}
		if err != nil {
			logErr("trim silence", fmt.Errorf("track %s (checked again at the next start): %w", trackID, err))
		} else {
			_, _ = s.db.Exec(`UPDATE tracks SET edges_checked = 1 WHERE id = ?`, trackID)
		}
		if !trimmed && analyzedAt != "" {
			return
		}
		if trimmed {
			scan = nil
		}
	}
	if scan == nil {
		fresh := scanAudio(ctx, bin, abs, nil, 0)
		scan = &fresh
	}

	var loudness *float64
	if scan.loudnessErr == nil {
		loudness = &scan.loudness
	} else {
		logErr("analysis loudness", fmt.Errorf("track %s: %w", trackID, scan.loudnessErr))
	}
	peaksJSON := ""
	if scan.peaksErr == nil {
		if b, err := json.Marshal(scan.peaks); err == nil {
			peaksJSON = string(b)
		}
	} else {
		logErr("analysis waveform", fmt.Errorf("track %s: %w", trackID, scan.peaksErr))
	}

	now := nowRFC3339()
	var loud any
	if loudness != nil {
		loud = *loudness
	}
	res, err := s.db.Exec(`UPDATE tracks SET loudness = ?, waveform_json = ?, analyzed_at = ?, updated_at = ? WHERE id = ? AND file_path = ? AND file_hash = ?`,
		loud, peaksJSON, now, now, trackID, rel, hash)
	if err != nil {
		logErr("analysis record", err)
		return
	}
	if n, _ := res.RowsAffected(); n == 1 && (loudness != nil || peaksJSON != "") {
		l := "n/a"
		if loudness != nil {
			l = fmt.Sprintf("%.1f LUFS", *loudness)
		}
		log.Printf("analysis: track %s done (loudness %s, waveform %v)", trackID, l, peaksJSON != "")
	}
}

var integratedLoudnessRE = regexp.MustCompile(`I:\s+(-?[0-9]+(?:\.[0-9]+)?)\s+LUFS`)

type silenceParams struct {
	noise, minSeconds string
}

type audioScan struct {
	silence     SilenceInfo
	silenceErr  error
	loudness    float64
	loudnessErr error
	peaks       []int
	peaksErr    error
}

func scanAudio(ctx context.Context, bin, abs string, silence *silenceParams, duration float64) audioScan {
	graph := "[0:a:0]asplit=2[e][w];[e]ebur128=framelog=quiet[eo]"
	args := []string{"-nostdin", "-hide_banner", "-nostats", "-i", abs}
	if silence != nil {
		graph = "[0:a:0]asplit=3[s][e][w];[s]silencedetect=noise=" + silence.noise + ":d=" + silence.minSeconds +
			"[so];[e]ebur128=framelog=quiet[eo]"
	}
	args = append(args, "-filter_complex", graph)
	if silence != nil {
		args = append(args, "-map", "[so]", "-f", "null", "-")
	}
	args = append(args, "-map", "[eo]", "-f", "null", "-",
		"-map", "[w]", "-ac", "1", "-ar", strconv.Itoa(waveformSampleRate), "-f", "s16le", "pipe:1")

	failed := func(err error) audioScan {
		return audioScan{silenceErr: err, loudnessErr: err, peaksErr: err}
	}
	cmd := exec.CommandContext(ctx, bin, args...)
	var stderr ffmpegLog
	cmd.Stderr = &stderr
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return failed(err)
	}
	if err := cmd.Start(); err != nil {
		return failed(err)
	}
	var wave waveform
	_, readErr := io.Copy(&wave, stdout)
	waitErr := cmd.Wait()
	out := stderr.String()

	var scan audioScan
	if silence != nil {
		scan.silence, scan.silenceErr = parseSilence(out, duration), waitErr
	}
	if waitErr != nil {
		scan.loudnessErr = fmt.Errorf("ffmpeg: %v: %s", waitErr, lastLine(out))
	} else {
		scan.loudness, scan.loudnessErr = parseLoudness(out)
	}
	switch {
	case readErr != nil:
		scan.peaksErr = readErr
	case waitErr != nil && wave.samples == 0:
		scan.peaksErr = fmt.Errorf("ffmpeg: %v: %s", waitErr, lastLine(out))
	default:
		scan.peaks, scan.peaksErr = wave.peaks()
	}
	return scan
}

func parseLoudness(ffmpegOutput string) (float64, error) {
	matches := integratedLoudnessRE.FindAllStringSubmatch(ffmpegOutput, -1)
	if len(matches) == 0 {
		return 0, fmt.Errorf("no loudness in ffmpeg output")
	}
	v, err := strconv.ParseFloat(matches[len(matches)-1][1], 64)
	if err != nil || math.IsNaN(v) || math.IsInf(v, 0) {
		return 0, fmt.Errorf("unparseable loudness")
	}
	if v <= -69.9 {
		return 0, fmt.Errorf("track is silent")
	}
	return v, nil
}

// waveform takes 16-bit samples as they come in and only keeps the loudest of
// each block, so an hour-long mix doesn't have to fit in memory.
type waveform struct {
	blocks  []uint16
	samples int
	loudest uint16
	low     byte
	half    bool // low holds the first byte of a sample
}

func (w *waveform) Write(p []byte) (int, error) {
	n := len(p)
	if w.half && len(p) > 0 {
		w.add(w.low, p[0])
		w.half, p = false, p[1:]
	}
	for ; len(p) >= 2; p = p[2:] {
		w.add(p[0], p[1])
	}
	if len(p) == 1 {
		w.half, w.low = true, p[0]
	}
	return n, nil
}

func (w *waveform) add(low, high byte) {
	v := int32(int16(uint16(low) | uint16(high)<<8))
	w.loudest = max(w.loudest, uint16(max(v, -v)))
	if w.samples++; w.samples%waveformBlock == 0 {
		w.blocks = append(w.blocks, w.loudest)
		w.loudest = 0
	}
}

func (w *waveform) peaks() ([]int, error) {
	if len(w.blocks) < waveformBuckets {
		return nil, fmt.Errorf("too short to draw")
	}
	peaks := make([]float64, waveformBuckets)
	for b := range peaks {
		start, end := b*len(w.blocks)/waveformBuckets, (b+1)*len(w.blocks)/waveformBuckets
		peaks[b] = float64(slices.Max(w.blocks[start:end])) / 32768
	}
	var top float64
	for _, p := range peaks {
		if p > top {
			top = p
		}
	}
	out := make([]int, waveformBuckets)
	for i, p := range peaks {
		if top > 0 {
			p /= top
		}
		out[i] = int(math.Round(math.Pow(p, 0.7) * 100))
	}
	return out, nil
}

func lastLine(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.LastIndex(s, "\n"); i >= 0 {
		return s[i+1:]
	}
	return s
}

func (s *Server) handleTrackWaveform(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var raw, updatedAt string
	err := s.db.QueryRow(`SELECT COALESCE(t.waveform_json, ''), COALESCE(t.updated_at, '') FROM tracks t
		WHERE t.id = ? AND `+visibleTo("t.user_id"), id, userFrom(r).ID).
		Scan(&raw, &updatedAt)
	if err != nil || raw == "" {
		writeErr(w, http.StatusNotFound, "no waveform for this track")
		return
	}
	etag := `"wave-` + id + `-` + updatedAt + `"`
	w.Header().Set("Cache-Control", "private, no-cache")
	w.Header().Set("ETag", etag)
	if r.Header.Get("If-None-Match") == etag {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(`{"peaks":` + raw + `}`))
}
