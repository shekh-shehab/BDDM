package main

// torrent_seq.go: item 22. Sequential download: the pieces of the chosen
// files are fetched from the start of the first file onwards, so a video can
// be played while it downloads.
//
// The library orders piece requests by priority first, then by partly
// downloaded pieces, availability and piece index. BDDM keeps a small
// window of the next missing pieces (in file order) at high priority and the
// rest at normal priority. As pieces complete, the window moves forward.

import (
	"errors"
	"fmt"
	"sync"

	"github.com/anacrolix/torrent"
)

const (
	seqWindowBytes = 16 << 20 // about 16 MB ahead of the first missing piece
	seqWindowMin   = 4
	seqWindowMax   = 64
	seqUrgent      = 2 // pieces at the front of the window with the top priority
)

// seqState is the runtime state of sequential download for one job.
type seqState struct {
	mu     sync.Mutex
	key    string                        // the file choice the order was built for
	order  []int                         // wanted pieces in file order
	cursor int                           // order[:cursor] are known complete
	raised map[int]torrent.PiecePriority // pieces BDDM raised, and to what
}

// seqWindowTest overrides the window size in tests.
var seqWindowTest int

// seqWindowSize is how many pieces are kept at high priority.
func seqWindowSize(pieceLen int64) int {
	if seqWindowTest > 0 {
		return seqWindowTest
	}
	if pieceLen <= 0 {
		return seqWindowMin
	}
	n := int(seqWindowBytes / pieceLen)
	if n < seqWindowMin {
		n = seqWindowMin
	}
	if n > seqWindowMax {
		n = seqWindowMax
	}
	return n
}

// seqPieceOrder lists the pieces of the wanted files, first file first,
// each piece once. fileRanges holds [begin, end) piece indexes per file.
func seqPieceOrder(fileRanges [][2]int, skip []int) []int {
	sk := skipSet(skip)
	seen := map[int]bool{}
	var out []int
	for i, r := range fileRanges {
		if sk[i] {
			continue
		}
		for p := r[0]; p < r[1]; p++ {
			if !seen[p] {
				seen[p] = true
				out = append(out, p)
			}
		}
	}
	return out
}

// seqWindow returns the next k missing pieces in order, starting the search
// at from, and the new start (the first missing piece).
func seqWindow(order []int, from int, complete func(int) bool, k int) (window []int, next int) {
	if from < 0 || from > len(order) {
		from = 0
	}
	next = from
	for next < len(order) && complete(order[next]) {
		next++
	}
	for i := next; i < len(order) && len(window) < k; i++ {
		if !complete(order[i]) {
			window = append(window, order[i])
		}
	}
	return window, next
}

// updateSequential moves the high-priority window of a running torrent, or
// clears it when sequential download is off.
func (m *Manager) updateSequential(j *Job, th torrentHandle) {
	if th == nil || th.Info() == nil {
		return
	}
	m.mu.Lock()
	on, skip, st := seqInputsLocked(j)
	m.mu.Unlock()
	st.apply(th, on, skip)
}

// updateSequentialLocked is updateSequential with m.mu already held (used
// right after a torrent starts, so the first requests already go in order).
func (m *Manager) updateSequentialLocked(j *Job, th torrentHandle) {
	if th == nil || th.Info() == nil {
		return
	}
	on, skip, st := seqInputsLocked(j)
	st.apply(th, on, skip)
}

func seqInputsLocked(j *Job) (on bool, skip []int, st *seqState) {
	on = j.Torrent != nil && j.Torrent.Sequential && j.Status == StatusDownloading
	skip = jobSkip(j)
	if j.seq == nil {
		j.seq = &seqState{}
	}
	return on, skip, j.seq
}

func (st *seqState) apply(th torrentHandle, on bool, skip []int) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !on {
		for p := range st.raised {
			th.Piece(p).SetPriority(torrent.PiecePriorityNone)
		}
		st.raised = nil
		st.cursor = 0
		return
	}
	key := fmt.Sprint(skip)
	if st.order == nil || st.key != key {
		var ranges [][2]int
		for _, f := range th.Files() {
			ranges = append(ranges, [2]int{f.BeginPieceIndex(), f.EndPieceIndex()})
		}
		st.order = seqPieceOrder(ranges, skip)
		st.key = key
		st.cursor = 0
	}
	complete := func(p int) bool { return th.PieceState(p).Complete }
	window, next := seqWindow(st.order, st.cursor, complete, seqWindowSize(th.Info().PieceLength))
	st.cursor = next
	want := make(map[int]bool, len(window))
	for _, p := range window {
		want[p] = true
	}
	for p := range st.raised {
		if !want[p] {
			th.Piece(p).SetPriority(torrent.PiecePriorityNone)
			delete(st.raised, p)
		}
	}
	if st.raised == nil {
		st.raised = map[int]torrent.PiecePriority{}
	}
	for i, p := range window {
		prio := torrent.PiecePriorityHigh
		if i < seqUrgent {
			// The very next pieces (what a player needs now) are the
			// most urgent, so they are not left behind the rest.
			prio = torrent.PiecePriorityNow
		}
		if st.raised[p] != prio {
			th.Piece(p).SetPriority(prio)
			st.raised[p] = prio
		}
	}
}

// SetTorrentSequential turns sequential download on or off for a torrent.
func (m *Manager) SetTorrentSequential(id string, on bool) (JobView, error) {
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return JobView{}, errors.New("torrent not found")
	}
	if j.Torrent == nil {
		j.Torrent = &TorrentInfo{}
	}
	j.Torrent.Sequential = on
	th := j.th
	m.saveHistoryLocked()
	m.mu.Unlock()
	if th != nil {
		m.updateSequential(j, th)
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return j.viewLocked(), nil
}
