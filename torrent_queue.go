package main

// torrent_queue.go: item 17. At most "Torrents downloading at the same
// time" (Settings) torrents download at once; the others wait as Queued and
// start by themselves, in queue order, when one finishes, is paused or is
// removed. Seeding torrents do not take a place. The order can be changed
// with the same arrows as other downloads (Move).

import (
	"log"
	"sort"
)

const defaultMaxTorrents = 3

// queuedTorrentsLocked returns the waiting torrents in the order they start.
func (m *Manager) queuedTorrentsLocked() []*Job {
	type kj struct {
		k int64
		j *Job
	}
	var list []kj
	for i, j := range m.jobs {
		if j.Status == StatusQueued && !j.Removed && j.Kind == kindTorrent {
			list = append(list, kj{queueKey(j, i), j})
		}
	}
	sort.SliceStable(list, func(a, b int) bool { return list[a].k < list[b].k })
	out := make([]*Job, len(list))
	for i, x := range list {
		out[i] = x.j
	}
	return out
}

// activeTorrentDownloadsLocked counts torrents that are downloading now.
func (m *Manager) activeTorrentDownloadsLocked() int {
	n := 0
	for _, j := range m.jobs {
		if j.Kind == kindTorrent && !j.Removed && j.th != nil && j.Status == StatusDownloading {
			n++
		}
	}
	return n
}

func (m *Manager) maxTorrentsLocked() int {
	if n := m.settings.MaxTorrents; n > 0 {
		return n
	}
	return defaultMaxTorrents
}

// torrentLooksComplete: the files were complete when last seen, so starting
// it only seeds and does not need a place in the queue.
func torrentLooksComplete(j *Job) bool {
	return j.Size > 0 && j.done.Load() >= j.Size
}

// queueTorrentLocked starts a torrent now if a place is free (or it only
// seeds), or puts it in the queue. m.mu must be held.
func (m *Manager) queueTorrentLocked(j *Job) error {
	if torrentLooksComplete(j) && j.Status != StatusQueued {
		return m.startTorrentLocked(j)
	}
	j.Status = StatusQueued
	m.scheduleTorrentsLocked()
	if j.Status == StatusError {
		return errorString(j.Error)
	}
	return nil
}

type errorString string

func (e errorString) Error() string { return string(e) }

// scheduleTorrentsLocked starts queued torrents while places are free.
// m.mu must be held.
func (m *Manager) scheduleTorrentsLocked() {
	if m.closing || m.tScheduling {
		return
	}
	m.tScheduling = true
	defer func() { m.tScheduling = false }()
	for _, j := range m.queuedTorrentsLocked() {
		if m.closing {
			return
		}
		if m.activeTorrentDownloadsLocked() >= m.maxTorrentsLocked() {
			return
		}
		if j.Status != StatusQueued || j.Removed || j.th != nil {
			continue
		}
		if err := m.startTorrentLocked(j); err != nil {
			j.Status = StatusError
			j.Error = err.Error()
			log.Printf("[%s] could not start torrent: %v", j.displayName(), err)
		}
		m.dirty = true
	}
}
