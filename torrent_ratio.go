package main

// torrent_ratio.go: item 20. The amount uploaded is kept across restarts,
// the share ratio (uploaded / size of the chosen files) is shown on each
// torrent row, and seeding can stop by itself at a ratio set in Settings.

import (
	"log"
	"math"
	"strconv"
)

// torrentRatio is uploaded divided by the size of the downloaded files.
func torrentRatio(uploaded, size int64) float64 {
	if size <= 0 || uploaded <= 0 {
		return 0
	}
	return float64(uploaded) / float64(size)
}

// fixSeedRatio keeps the setting between 0 (no limit) and 100, rounded to
// two decimals.
func fixSeedRatio(r float64) float64 {
	if math.IsNaN(r) || math.IsInf(r, 0) || r <= 0 {
		return 0
	}
	if r > 100 {
		r = 100
	}
	return math.Round(r*100) / 100
}

// ratioReached reports whether a seeding torrent should stop.
func ratioReached(limit float64, uploaded, size int64) bool {
	return limit > 0 && size > 0 && torrentRatio(uploaded, size) >= limit
}

// checkSeedRatioLocked stops a seeding torrent that reached the share ratio
// limit. m.mu must be held.
func (m *Manager) checkSeedRatioLocked(j *Job) bool {
	if j.Status != StatusSeeding || j.Torrent == nil || j.stopReason != "" {
		return false
	}
	limit := m.settings.SeedRatio
	if !ratioReached(limit, j.Torrent.Uploaded, j.Size) {
		return false
	}
	log.Printf("[%s] share ratio %.2f reached (limit %s); seeding stops", j.displayName(), torrentRatio(j.Torrent.Uploaded, j.Size), strconv.FormatFloat(limit, 'f', -1, 64))
	m.stopTorrentLocked(j, "ratio")
	return true
}
