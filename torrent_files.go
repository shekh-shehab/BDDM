package main

// torrent_files.go: item 21. Choose which files inside a torrent are
// downloaded, in the Add torrent window and later in Torrent details.
// The files that are not wanted are saved as TorrentInfo.Skip (file
// indexes), so an empty list means every file, as before.
// Item 214: Delete a single file inside a multi-file torrent while keeping
// the remaining selected files seeding.

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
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

func jobDeleted(j *Job) []int {
	if j == nil || j.Torrent == nil {
		return nil
	}
	return j.Torrent.Deleted
}

// applyTorrentWant tells the library which files to download: wanted files
// get normal priority, the others none. For files deleted from disk (item 214),
// any piece overlapping a deleted file (including boundary pieces shared with
// an adjacent file) is set to PiecePriorityNone so the deleted file is never
// re-created on disk.
func applyTorrentWant(t torrentHandle, skip, deleted []int) {
	if t == nil || t.Info() == nil {
		return
	}
	sk := skipSet(skip)
	del := skipSet(deleted)
	files := t.Files()
	for i, f := range files {
		if sk[i] || del[i] {
			f.SetPriority(torrent.PiecePriorityNone)
		} else {
			f.SetPriority(torrent.PiecePriorityNormal)
		}
	}
	if len(del) > 0 {
		numP := t.NumPieces()
		for i, f := range files {
			if !del[i] {
				continue
			}
			start, end := f.BeginPieceIndex(), f.EndPieceIndex()
			if start < 0 {
				start = 0
			}
			if end > numP {
				end = numP
			}
			for p := start; p < end; p++ {
				t.Piece(p).SetPriority(torrent.PiecePriorityNone)
			}
		}
	}
}

// torrentWantedComplete reports whether every piece that belongs to a selected
// file and does not overlap a deleted file is complete. This allows a torrent
// to stay in Seeding after deleting one file from disk even when a boundary
// piece was shared with the deleted file.
func torrentWantedComplete(t torrentHandle, skip, deleted []int) bool {
	if t == nil || t.Info() == nil {
		return false
	}
	numP := t.NumPieces()
	if numP <= 0 {
		return false
	}
	sk := skipSet(skip)
	del := skipSet(deleted)
	files := t.Files()
	blocked := make([]bool, numP)
	for i, f := range files {
		if !del[i] {
			continue
		}
		start, end := f.BeginPieceIndex(), f.EndPieceIndex()
		if start < 0 {
			start = 0
		}
		if end > numP {
			end = numP
		}
		for p := start; p < end; p++ {
			blocked[p] = true
		}
	}
	wanted := make([]bool, numP)
	anyWanted := false
	for i, f := range files {
		if sk[i] || del[i] {
			continue
		}
		start, end := f.BeginPieceIndex(), f.EndPieceIndex()
		if start < 0 {
			start = 0
		}
		if end > numP {
			end = numP
		}
		for p := start; p < end; p++ {
			if !blocked[p] {
				wanted[p] = true
				anyWanted = true
			}
		}
	}
	if !anyWanted {
		return false
	}
	for p := 0; p < numP; p++ {
		if wanted[p] && !t.PieceState(p).Complete {
			return false
		}
	}
	return true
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

// torrentFileDiskPath resolves the on-disk path for file index inside a
// multi-file torrent and verifies it stays strictly inside the torrent's
// save folder.
func torrentFileDiskPath(baseDir string, info *metainfo.Info, index int) (string, error) {
	if strings.TrimSpace(baseDir) == "" || info == nil {
		return "", errors.New("torrent save folder is not available")
	}
	files := info.UpvertedFiles()
	if index < 0 || index >= len(files) {
		return "", errors.New("Invalid file index.")
	}
	cleanBase := filepath.Clean(baseDir)
	f := files[index]
	parts := []string{cleanBase}
	if info.IsDir() {
		rootName := info.BestName()
		if rootName == "" || rootName == "." || rootName == ".." {
			return "", errors.New("Invalid torrent folder name.")
		}
		parts = append(parts, rootName)
		parts = append(parts, f.BestPath()...)
	} else {
		name := info.BestName()
		if name == "" || name == "." || name == ".." {
			return "", errors.New("Invalid torrent file name.")
		}
		parts = append(parts, name)
	}
	target := filepath.Clean(filepath.Join(parts...))

	root := cleanBase
	if info.IsDir() {
		root = filepath.Clean(filepath.Join(cleanBase, info.BestName()))
		relRoot, err := filepath.Rel(cleanBase, root)
		if err != nil || relRoot == "." || relRoot == ".." || strings.HasPrefix(relRoot, ".."+string(filepath.Separator)) || filepath.IsAbs(relRoot) {
			return "", errors.New("Invalid torrent folder path.")
		}
	}
	rel, err := filepath.Rel(root, target)
	if err != nil || rel == "" || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return "", errors.New("Invalid file path inside torrent.")
	}
	return target, nil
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
	dir := j.Dir
	if dir == "" {
		dir = m.settings.DownloadDir
	}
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
		if p, err := torrentFileDiskPath(dir, info, i); err == nil {
			if st, err := os.Stat(p); err == nil && !st.IsDir() {
				out[i].OnDisk = true
			} else if st, err := os.Stat(p + ".part"); err == nil && !st.IsDir() {
				out[i].OnDisk = true
			}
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
	if len(j.Torrent.Deleted) > 0 {
		sk := skipSet(skip)
		var kept []int
		for _, idx := range j.Torrent.Deleted {
			if sk[idx] {
				kept = append(kept, idx)
			}
		}
		j.Torrent.Deleted = kept
	}
	j.Size = wantedLength(info, skip)
	if j.th != nil {
		applyTorrentWant(j.th, skip, jobDeleted(j))
		if st := j.seq; st != nil {
			st.mu.Lock()
			st.order = nil // rebuilt for the new choice on the next tick
			st.mu.Unlock()
		}
		done := torrentWantedDone(j.th, skip)
		isDone := j.Size > 0 && (done >= j.Size || torrentWantedComplete(j.th, skip, jobDeleted(j)))
		if isDone {
			j.done.Store(j.Size)
		} else {
			j.done.Store(done)
		}
		if j.Status == StatusSeeding && !isDone {
			// More files are wanted now: download them, then seed again.
			j.Status = StatusDownloading
			j.Finished = time.Time{}
		}
	}
	m.saveHistoryLocked()
	return j.viewLocked(), nil
}

// DeleteTorrentFile deletes one file from a multi-file torrent on disk, marks
// it skipped, and keeps the remaining selected files seeding/running.
// On Windows an active torrent holds file handles open, so when the torrent is
// running we cleanly drop the handle first, delete the single file, and then
// restart the torrent with the updated Skip list.
func (m *Manager) DeleteTorrentFile(id string, index int) (JobView, error) {
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return JobView{}, errors.New("torrent not found")
	}
	info := m.torrentInfoLocked(j)
	if info == nil {
		m.mu.Unlock()
		return JobView{}, errors.New("BDDM is still looking up this torrent's files. Please wait a moment.")
	}
	files := info.UpvertedFiles()
	if index < 0 || index >= len(files) {
		m.mu.Unlock()
		return JobView{}, errors.New("Invalid file index.")
	}
	if len(files) <= 1 {
		m.mu.Unlock()
		return JobView{}, errors.New("This torrent has only one file. Use Delete on the main list to remove it.")
	}
	nextSkip := append(append([]int(nil), jobSkip(j)...), index)
	normalized, err := normalizeSkip(nextSkip, len(files))
	if err != nil {
		m.mu.Unlock()
		if errors.Is(err, errNoFileChosen) {
			return JobView{}, errors.New("At least one file must stay selected to keep seeding. Use Delete on the main list to remove the torrent instead.")
		}
		return JobView{}, err
	}
	dir := j.Dir
	if dir == "" {
		dir = m.settings.DownloadDir
	}
	target, err := torrentFileDiskPath(dir, info, index)
	if err != nil {
		m.mu.Unlock()
		return JobView{}, err
	}

	wasRunning := j.th != nil
	var waitCh chan struct{}
	if wasRunning {
		waitCh = j.finished
		m.stopTorrentLocked(j, "reconfigure")
	}
	m.mu.Unlock()

	// Wait for runTorrent to drop j.th so all OS file handles are released
	// (critical on Windows where open handles block os.Remove).
	if waitCh != nil {
		<-waitCh
	}

	rmErr := os.Remove(target)
	if rmErr == nil || errors.Is(rmErr, os.ErrNotExist) {
		partErr := os.Remove(target + ".part")
		if partErr != nil && !errors.Is(partErr, os.ErrNotExist) {
			rmErr = partErr
		} else {
			rmErr = nil
		}
	}
	if rmErr != nil && !errors.Is(rmErr, os.ErrNotExist) {
		// If removing failed, resume the torrent if it was running.
		m.mu.Lock()
		if !m.closing && wasRunning && m.findLocked(id) == j && j.th == nil {
			_ = m.startTorrentLocked(j)
		}
		m.mu.Unlock()
		return JobView{}, fmt.Errorf("could not delete file from disk: %w", rmErr)
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if m.closing || m.findLocked(id) != j {
		return JobView{}, errors.New("torrent is no longer available")
	}
	if j.Torrent == nil {
		j.Torrent = &TorrentInfo{}
	}
	j.Torrent.Skip = normalized
	if !skipSet(j.Torrent.Deleted)[index] {
		j.Torrent.Deleted = append(j.Torrent.Deleted, index)
		sort.Ints(j.Torrent.Deleted)
	}
	j.Size = wantedLength(info, normalized)
	if j.done.Load() > j.Size {
		j.done.Store(j.Size)
	}
	if wasRunning && j.th == nil {
		if err := m.startTorrentLocked(j); err != nil {
			m.saveHistoryLocked()
			return j.viewLocked(), fmt.Errorf("file deleted, but could not resume seeding: %w", err)
		}
	}
	m.saveHistoryLocked()
	return j.viewLocked(), nil
}
