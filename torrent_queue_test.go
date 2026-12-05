package main

import (
	"bytes"
	"path/filepath"
	"testing"
	"time"
)

func queueTestTorrent(t *testing.T, m *Manager, name string, data []byte) (id string, srcDir string) {
	t.Helper()
	meta, _, src := writeTestTorrent(t, t.TempDir(), name, data)
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	return job.ID, src
}

func setMaxTorrents(t *testing.T, m *Manager, n int) {
	t.Helper()
	s := m.Settings()
	s.MaxTorrents = n
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
}

func listView(t *testing.T, m *Manager, id string) JobView {
	t.Helper()
	for _, v := range m.List() {
		if v.ID == id {
			return v
		}
	}
	t.Fatalf("%s not in the list", id)
	return JobView{}
}

func TestMaxTorrentsSetting(t *testing.T) {
	s := defaultSettings()
	if s.MaxTorrents != 3 {
		t.Fatalf("default %d", s.MaxTorrents)
	}
	s.MaxTorrents = 0
	s.fix()
	if s.MaxTorrents != 3 {
		t.Fatalf("0 (old settings file) should become 3, got %d", s.MaxTorrents)
	}
	s.MaxTorrents = 40
	s.fix()
	if s.MaxTorrents != 10 {
		t.Fatalf("max 10, got %d", s.MaxTorrents)
	}
}

func TestTorrentQueueStartsNextWhenPlaceFrees(t *testing.T) {
	m, dl := torrentTestManager(t)
	setMaxTorrents(t, m, 1)
	a, _ := queueTestTorrent(t, m, "qa.bin", bytes.Repeat([]byte("QUEUE-A-"), 5000))
	b, _ := queueTestTorrent(t, m, "qb.bin", bytes.Repeat([]byte("QUEUE-B-"), 5000))
	c, _ := queueTestTorrent(t, m, "qc.bin", bytes.Repeat([]byte("QUEUE-C-"), 5000))
	for _, id := range []string{a, b, c} {
		if _, err := m.StartTorrent(id, dl); err != nil {
			t.Fatal(err)
		}
	}
	if v := listView(t, m, a); v.Status != StatusDownloading {
		t.Fatalf("a: %s", v.Status)
	}
	vb, vc := listView(t, m, b), listView(t, m, c)
	if vb.Status != StatusQueued || vb.QueuePos != 1 || vb.QueueLen != 2 || vc.QueuePos != 2 {
		t.Fatalf("queue: b=%s %d/%d c=%s %d", vb.Status, vb.QueuePos, vb.QueueLen, vc.Status, vc.QueuePos)
	}
	// Move c to the front: it starts next.
	if err := m.Move(c, "first"); err != nil {
		t.Fatal(err)
	}
	if err := m.Pause(a); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, c, StatusDownloading, 5*time.Second)
	if v := listView(t, m, b); v.Status != StatusQueued {
		t.Fatalf("b should still wait: %s", v.Status)
	}
	// Resume a: no place is free, so it waits. It keeps its old place in
	// the queue (added first), like other downloads.
	if err := m.Resume(a); err != nil {
		t.Fatal(err)
	}
	if v := listView(t, m, a); v.Status != StatusQueued || v.QueuePos != 1 {
		t.Fatalf("resumed a should wait first in line: %s %d", v.Status, v.QueuePos)
	}
	// Removing the running torrent starts the next one.
	if err := m.Delete(c, false); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, a, StatusDownloading, 5*time.Second)
	if v := listView(t, m, b); v.Status != StatusQueued {
		t.Fatalf("b should still wait: %s", v.Status)
	}
	// A higher limit starts the rest at once.
	setMaxTorrents(t, m, 3)
	waitTorrentStatus(t, m, b, StatusDownloading, 5*time.Second)

	// After a restart the queue is kept: with a limit of 1, one downloads
	// and the other waits; a user-paused torrent stays paused.
	setMaxTorrents(t, m, 1)
	cfg := m.configDir
	m.Shutdown()
	m2 := reopenTorrentManager(t, cfg, dl, true)
	setMaxTorrents(t, m2, 1)
	running, waiting := 0, 0
	for _, id := range []string{a, b} {
		switch listView(t, m2, id).Status {
		case StatusDownloading:
			running++
		case StatusQueued:
			waiting++
		}
	}
	if running != 1 || waiting != 1 {
		t.Fatalf("after restart: %d downloading, %d queued", running, waiting)
	}
}

func TestTorrentQueueSeedingTakesNoPlace(t *testing.T) {
	m, dl := torrentTestManager(t)
	setMaxTorrents(t, m, 1)
	data := bytes.Repeat([]byte("ALREADY-HERE-"), 5000)
	seedID, src := queueTestTorrent(t, m, "seed.bin", data)
	if err := copyFileIfMissing(filepath.Join(src, "seed.bin"), filepath.Join(dl, "seed.bin")); err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrent(seedID, dl); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, seedID, StatusSeeding, 10*time.Second)
	dlID, _ := queueTestTorrent(t, m, "down.bin", bytes.Repeat([]byte("NOT-HERE-"), 5000))
	if _, err := m.StartTorrent(dlID, dl); err != nil {
		t.Fatal(err)
	}
	if v := listView(t, m, dlID); v.Status != StatusDownloading {
		t.Fatalf("a seeding torrent should not take the only place: %s", v.Status)
	}
}

// When the downloading torrent completes, the queued one starts.
func TestTorrentQueueNextStartsWhenDone(t *testing.T) {
	data := bytes.Repeat([]byte("QUEUE-DONE-"), 6000)
	tmp := t.TempDir()
	meta, mi, srcDir := writeTestTorrent(t, tmp, "first.bin", data)
	seeder := startTestSeeder(t, mi, srcDir)
	m, dl := torrentTestManager(t)
	setMaxTorrents(t, m, 1)
	first, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrent(first.ID, dl); err != nil {
		t.Fatal(err)
	}
	second, _ := queueTestTorrent(t, m, "second.bin", bytes.Repeat([]byte("SECOND-"), 5000))
	if _, err := m.StartTorrent(second, dl); err != nil {
		t.Fatal(err)
	}
	if v := listView(t, m, second); v.Status != StatusQueued {
		t.Fatalf("second should wait: %s", v.Status)
	}
	time.Sleep(200 * time.Millisecond)
	if err := m.addTorrentClientPeer(first.ID, seeder); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, first.ID, StatusSeeding, 20*time.Second)
	waitTorrentStatus(t, m, second, StatusDownloading, 5*time.Second)
}
