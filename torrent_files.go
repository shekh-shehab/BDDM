package main

// torrent_files.go: item 21. Choose which files inside a torrent are
// downloaded, in the Add torrent window and later in Torrent details.
// The files that are not wanted are saved as TorrentInfo.Skip (file
// indexes), so an empty list means every file, as before.

import (
	"errors"
	"sort"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"
)

var errNoFileChosen = errors.New("Choose at least one file to download.")

// normalizeSkip checks file indexes against the number of files: it drops
// duplicates and out-of-range indexes, sorts them, and refuses a list that
// leaves nothing to download.
func normalizeSkip(skip []int, files int) ([]int, error) {
	if files <= 0 {
		return nil, nil
	}
	seen := map[int]bool{}
	var out []int
	for _, i := range skip {
		if i < 0 || i >= files || seen[i] {
			continue
		}
		seen[i] = true
		out = append(out, i)
	}
	if len(out) >= files {
		return nil, errNoFileChosen
	}
	sort.Ints(out)
	return out, nil
}

func skipSet(skip []int) map[int]bool {
	if len(skip) == 0 {
		return nil
	}
	s := make(map[int]bool, len(skip))
	for _, i := range skip {
		s[i] = true
	}
	return s
}

// wantedLength is the total size of the files that will be downloaded.
func wantedLength(info *metainfo.Info, skip []int) int64 {
	if info == nil {
		return 0
	}
	if len(skip) == 0 {
		return info.TotalLength()
	}
	sk := skipSet(skip)
	var n int64
	for i, f := range info.UpvertedFiles() {
		if !sk[i] {
			n += f.Length
		}
	}
	return n
}

func jobSkip(j *Job) []int {
	if j == nil || j.Torrent == nil {
		return nil
	}
	return j.Torrent.Skip
}

// applyTorrentWant tells the library which files to download: wanted files
// get normal priority, the others none. (Before item 21 every piece was
// requested with DownloadAll.)
func applyTorrentWant(t torrentHandle, skip []int) {
	if t == nil || t.Info() == nil {
		return
	}
	sk := skipSet(skip)
	for i, f := range t.Files() {
		if sk[i] {
			f.SetPriority(torrent.PiecePriorityNone)
		} else {
			f.SetPriority(torrent.PiecePriorityNormal)
		}
	}
}

// torrentWantedDone is how much of the wanted files is complete.
func torrentWantedDone(t torrentHandle, skip []int) int64 {
	if t == nil || t.Info() == nil {
		return 0
	}
	if len(skip) == 0 {
		return t.BytesCompleted()
	}
	sk := skipSet(skip)
	var n int64
	for i, f := range t.Files() {
		if !sk[i] {
			n += f.BytesCompleted()
		}
	}
	return n
}

// torrentInfoLocked is the torrent's info: from the running torrent, or the
// saved .torrent file.
func (m *Manager) torrentInfoLocked(j *Job) *metainfo.Info {
	if j.th != nil && j.th.Info() != nil {
		return j.th.Info()
	}
	if j.Torrent != nil && j.Torrent.MetaFile != "" {
		if mi, err := metainfo.LoadFromFile(m.metaPath(j.Torrent.MetaFile)); err == nil {
			if info, err := mi.UnmarshalInfo(); err == nil {
				return &info
			}
		}
	}
	return nil
}

// TorrentFiles lists a torrent's files, whether each is wanted, and how much
// of it is done (-1 when the torrent is not running).
func (m *Manager) TorrentFiles(id string) ([]TorrentFileView, error) {
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return nil, errors.New("torrent not found")
	}
	th := j.th
	info := m.torrentInfoLocked(j)
	sk := skipSet(jobSkip(j))
	m.mu.Unlock()
	if info == nil {
		return []TorrentFileView{}, nil
	}
	out := torrentFileViews(info)
	var files []*torrent.File
	if th != nil && th.Info() != nil {
		files = th.Files()
	}
	for i := range out {
		out[i].Selected = !sk[i]
		out[i].Done = -1
		if i < len(files) {
			out[i].Done = files[i].BytesCompleted()
		}
	}
	return out, nil
}

// SetTorrentFiles changes which files are downloaded. It works while the
// torrent runs (at once) and while it is paused (used when it starts).
func (m *Manager) SetTorrentFiles(id string, skip []int) (JobView, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		return JobView{}, errors.New("torrent not found")
	}
	info := m.torrentInfoLocked(j)
	if info == nil {
		return JobView{}, errors.New("BDDM is still looking up this torrent's files. Please wait a moment.")
	}
	skip, err := normalizeSkip(skip, len(info.UpvertedFiles()))
	if err != nil {
		return JobView{}, err
	}
	if j.Torrent == nil {
		j.Torrent = &TorrentInfo{}
	}
	j.Torrent.Skip = skip
	j.Size = wantedLength(info, skip)
	if j.th != nil {
		applyTorrentWant(j.th, skip)
		if st := j.seq; st != nil {
			st.mu.Lock()
			st.order = nil // rebuilt for the new choice on the next tick
			st.mu.Unlock()
		}
		done := torrentWantedDone(j.th, skip)
		j.done.Store(done)
		if j.Status == StatusSeeding && done < j.Size {
			// More files are wanted now: download them, then seed again.
			j.Status = StatusDownloading
			j.Finished = time.Time{}
		}
	}
	m.saveHistoryLocked()
	return j.viewLocked(), nil
}
