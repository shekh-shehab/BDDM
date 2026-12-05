package main

import (
	"bytes"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
)

func TestTorrentRatioMath(t *testing.T) {
	if r := torrentRatio(150, 100); r != 1.5 {
		t.Fatalf("ratio %v", r)
	}
	if r := torrentRatio(10, 0); r != 0 {
		t.Fatalf("no size: %v", r)
	}
	if ratioReached(0, 1000, 10) {
		t.Fatal("0 means no limit")
	}
	if !ratioReached(1, 100, 100) || ratioReached(1, 99, 100) {
		t.Fatal("limit 1.0")
	}
	for in, want := range map[float64]float64{-1: 0, 0: 0, 1.234: 1.23, 500: 100} {
		if got := fixSeedRatio(in); got != want {
			t.Errorf("fixSeedRatio(%v) = %v, want %v", in, got, want)
		}
	}
	s := defaultSettings()
	if s.SeedRatio != 0 {
		t.Fatal("seeding should not stop by default")
	}
}

// Uploaded is kept across restarts (the library only counts the current
// run), the row shows the ratio, and seeding stops at the ratio limit.
func TestTorrentUploadRatioAndStop(t *testing.T) {
	data := bytes.Repeat([]byte("RATIO-SEED-DATA-"), 4096) // 64 KiB
	tmp := t.TempDir()
	meta, mi, srcDir := writeTestTorrent(t, tmp, "ratio.bin", data)
	m, dl := torrentTestManager(t)
	// BDDM already has the file, so it seeds at once.
	if err := copyFileIfMissing(srcDir+"/ratio.bin", dl+"/ratio.bin"); err != nil {
		t.Fatal(err)
	}
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrent(job.ID, dl); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, job.ID, StatusSeeding, 10*time.Second)
	// Pretend 0.5x was uploaded in an earlier run.
	j := torrentJob(m, job.ID)
	m.mu.Lock()
	j.Torrent.Uploaded = int64(len(data)) / 2
	j.tUpBase = j.Torrent.Uploaded
	m.mu.Unlock()

	// Set the limit to 1.0, then let a leecher download the whole file.
	s := m.Settings()
	s.SeedRatio = 1
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
	lcfg := torrent.NewDefaultClientConfig()
	lcfg.DataDir = t.TempDir()
	lcfg.ListenHost = func(string) string { return "127.0.0.1" }
	lcfg.ListenPort = 0
	lcfg.NoDHT, lcfg.DisableTrackers, lcfg.DisablePEX = true, true, true
	lcfg.NoDefaultPortForwarding, lcfg.DisableIPv6, lcfg.DisableUTP = true, true, true
	leecher, err := torrent.NewClient(lcfg)
	if err != nil {
		t.Fatal(err)
	}
	defer leecher.Close()
	lt, err := leecher.AddTorrent(mi)
	if err != nil {
		t.Fatal(err)
	}
	<-lt.GotInfo()
	lt.DownloadAll()
	m.mu.Lock()
	cl := m.tClient
	m.mu.Unlock()
	if lt.AddClientPeer(cl) == 0 {
		t.Fatal("could not connect the leecher")
	}
	view := waitTorrentStatus(t, m, job.ID, StatusDone, 20*time.Second)
	if view.Uploaded < int64(len(data)) {
		t.Fatalf("uploaded %d should include the earlier run (want >= %d)", view.Uploaded, len(data))
	}
	if view.Ratio < 1 {
		t.Fatalf("ratio %v", view.Ratio)
	}
	m.mu.Lock()
	running := j.th != nil
	m.mu.Unlock()
	if running {
		t.Fatal("the torrent should have stopped seeding")
	}

	// After a restart the uploaded total and the Done state are kept.
	cfg := m.configDir
	m.Shutdown()
	m2 := reopenTorrentManager(t, cfg, dl, true)
	v2, err := m2.View(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if v2.Status != StatusDone || v2.Uploaded != view.Uploaded {
		t.Fatalf("after restart: status %s uploaded %d (want Done, %d)", v2.Status, v2.Uploaded, view.Uploaded)
	}
}

// Without a limit the uploaded total keeps growing across runs.
func TestTorrentUploadedKeptAcrossRuns(t *testing.T) {
	data := bytes.Repeat([]byte("UPLOADED-KEPT-"), 4096)
	tmp := t.TempDir()
	meta, _, srcDir := writeTestTorrent(t, tmp, "kept.bin", data)
	m, dl := torrentTestManager(t)
	if err := copyFileIfMissing(srcDir+"/kept.bin", dl+"/kept.bin"); err != nil {
		t.Fatal(err)
	}
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrent(job.ID, dl); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, job.ID, StatusSeeding, 10*time.Second)
	j := torrentJob(m, job.ID)
	m.mu.Lock()
	j.Torrent.Uploaded = 12345 // as if saved from an earlier run
	m.mu.Unlock()
	cfg := m.configDir
	m.Shutdown()
	m2 := reopenTorrentManager(t, cfg, dl, true)
	waitTorrentStatus(t, m2, job.ID, StatusSeeding, 10*time.Second)
	time.Sleep(1500 * time.Millisecond) // a few ticks of the running torrent
	v, err := m2.View(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if v.Uploaded < 12345 {
		t.Fatalf("uploaded total was reset by the new run: %d", v.Uploaded)
	}
}
