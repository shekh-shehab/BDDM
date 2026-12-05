package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
)

func TestSeqWindowSize(t *testing.T) {
	if n := seqWindowSize(4 << 20); n != 4 {
		t.Fatalf("4 MB pieces: %d", n)
	}
	if n := seqWindowSize(256 << 10); n != 64 {
		t.Fatalf("256 KB pieces: %d", n)
	}
	if n := seqWindowSize(1 << 20); n != 16 {
		t.Fatalf("1 MB pieces: %d", n)
	}
}

func TestSeqPieceOrderAndWindow(t *testing.T) {
	// Three files; piece 3 is shared by files 0 and 1, piece 6 by 1 and 2.
	ranges := [][2]int{{0, 4}, {3, 7}, {6, 10}}
	order := seqPieceOrder(ranges, []int{1})
	want := []int{0, 1, 2, 3, 6, 7, 8, 9}
	if len(order) != len(want) {
		t.Fatalf("order %v", order)
	}
	for i := range want {
		if order[i] != want[i] {
			t.Fatalf("order %v, want %v", order, want)
		}
	}
	done := map[int]bool{0: true, 1: true, 3: true, 7: true}
	win, next := seqWindow(order, 0, func(p int) bool { return done[p] }, 3)
	if next != 2 || len(win) != 3 || win[0] != 2 || win[1] != 6 || win[2] != 8 {
		t.Fatalf("window %v next %d", win, next)
	}
	done[2], done[6], done[8], done[9] = true, true, true, true
	win, next = seqWindow(order, next, func(p int) bool { return done[p] }, 3)
	if len(win) != 0 || next != len(order) {
		t.Fatalf("all done: window %v next %d", win, next)
	}
}

// With sequential download on, the first missing pieces of the chosen
// files are at high priority, the others normal, skipped files none; turning
// it off puts every piece back to its file priority.
func TestSequentialSetsPiecePriorities(t *testing.T) {
	old := seqWindowTest
	seqWindowTest = 3
	defer func() { seqWindowTest = old }()
	names := []string{"a.bin", "b.mkv"}
	files := map[string][]byte{
		"a.bin": bytes.Repeat([]byte("SEQ-A-"), 20000), // ~120 KB, skipped
		"b.mkv": bytes.Repeat([]byte("SEQ-B-"), 60000), // ~360 KB
	}
	meta, _, _ := writeTestTorrentDir(t, t.TempDir(), "seqtest", names, files)
	m, dl := torrentTestManager(t)
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrentWith(job.ID, dl, torrentStartOpts{Skip: []int{0}, Sequential: true}); err != nil {
		t.Fatal(err)
	}
	j := torrentJob(m, job.ID)
	m.mu.Lock()
	th := j.th
	seqOn := j.Torrent.Sequential
	m.mu.Unlock()
	if !seqOn {
		t.Fatal("sequential choice from the Add torrent window was not kept")
	}
	fb := th.Files()[1]
	begin, end := fb.BeginPieceIndex(), fb.EndPieceIndex()
	// Wait until the library knows every piece's completion (it checks
	// the folder at start; pieces being checked report no priority).
	settle := time.Now().Add(10 * time.Second)
	for time.Now().Before(settle) {
		ready := true
		for p := 0; p < th.NumPieces(); p++ {
			if ps := th.PieceState(p); !ps.Ok || ps.Checking || ps.Marking {
				ready = false
			}
		}
		if ready {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	m.updateSequential(j, th)
	for p := begin; p < end; p++ {
		got := th.PieceState(p).Priority
		want := torrent.PiecePriorityNormal
		if p < begin+3 {
			want = torrent.PiecePriorityHigh
			if p < begin+seqUrgent {
				want = torrent.PiecePriorityNow
			}
		}
		if got != want {
			t.Fatalf("piece %d priority %v, want %v (file b pieces %d-%d)", p, got, want, begin, end)
		}
	}
	if got := th.PieceState(0).Priority; got != torrent.PiecePriorityNone {
		t.Fatalf("skipped file piece 0 priority %v", got)
	}
	if _, err := m.SetTorrentSequential(job.ID, false); err != nil {
		t.Fatal(err)
	}
	for p := begin; p < end; p++ {
		if got := th.PieceState(p).Priority; got != torrent.PiecePriorityNormal {
			t.Fatalf("after turning it off, piece %d priority %v", p, got)
		}
	}
}

// A real download with sequential on: pieces arrive from the front. Pieces
// inside the window may arrive in any order (several are requested at
// once), so the check is: when half the pieces are complete, nearly all of
// them are in the front half (plus the window). Without sequential the
// library fetches pieces spread over the whole file.
func TestSequentialDownloadInOrder(t *testing.T) {
	data := bytes.Repeat([]byte("SEQUENTIAL-VIDEO-DATA-"), 300000) // ~6.6 MB, 202 pieces of 32 KB
	win := seqWindowSize(32 << 10)
	tmp := t.TempDir()
	meta, mi, srcDir := writeTestTorrent(t, tmp, "movie.mkv", data)
	seeder := startTestSeeder(t, mi, srcDir)
	m, dl := torrentTestManager(t)
	// Slow the download so the order can be watched.
	s := m.Settings()
	s.TorrentDownloadLimit = 2 << 20
	s.YieldToOther = false
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrentWith(job.ID, dl, torrentStartOpts{Sequential: true}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if err := m.addTorrentClientPeer(job.ID, seeder); err != nil {
		t.Fatal(err)
	}
	j := torrentJob(m, job.ID)
	m.mu.Lock()
	th := j.th
	m.mu.Unlock()
	n := th.NumPieces()
	deadline := time.Now().Add(40 * time.Second)
	checked := false
	for time.Now().Before(deadline) && !checked {
		var done []int
		for p := 0; p < n; p++ {
			if th.PieceState(p).Complete {
				done = append(done, p)
			}
		}
		if len(done) >= n/2 {
			// done is sorted: its middle entry is the median piece index.
			// From the front it is about a quarter of the way in; spread
			// over the file it would be about half way.
			median := done[len(done)/2]
			front := 0
			for _, p := range done {
				if p < len(done)+win {
					front++
				}
			}
			t.Logf("%d of %d pieces complete; median piece %d; %d of them in the first %d (window %d)", len(done), n, median, front, len(done)+win, win)
			if median > n*3/8 || front*10 < len(done)*9 {
				t.Fatalf("pieces not downloaded from the front: %v", done)
			}
			checked = true
		}
		time.Sleep(10 * time.Millisecond)
	}
	if !checked {
		t.Fatal("download did not reach half way")
	}
	waitTorrentStatus(t, m, job.ID, StatusSeeding, 30*time.Second)
	got, err := os.ReadFile(filepath.Join(dl, "movie.mkv"))
	if err != nil || !bytes.Equal(got, data) {
		t.Fatalf("file not complete after a sequential download: %v", err)
	}
	// Once seeding, no piece is left raised.
	m.mu.Lock()
	st := j.seq
	m.mu.Unlock()
	m.updateSequential(j, th)
	st.mu.Lock()
	raised := len(st.raised)
	st.mu.Unlock()
	if raised != 0 {
		t.Fatalf("%d pieces still raised after the download finished", raised)
	}
}
