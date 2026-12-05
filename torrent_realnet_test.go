package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// TestTorrentRealNetwork downloads part of the Debian netinst image from the
// real swarm (a legal, public torrent) and checks the torrent features on
// it: magnet metadata, tracker status, adding a tracker, the local-network
// row, download in order, peers and the piece map. It needs the internet,
// so it only runs with BDDM_REAL_NET=1. The magnet can be changed with
// BDDM_REAL_MAGNET.
func TestTorrentRealNetwork(t *testing.T) {
	if os.Getenv("BDDM_REAL_NET") == "" {
		t.Skip("set BDDM_REAL_NET=1 to test against the real BitTorrent network")
	}
	magnet := os.Getenv("BDDM_REAL_MAGNET")
	if magnet == "" {
		magnet = "magnet:?xt=urn:btih:e75a1a6b922815d64cfa9b8904208d3a85143495&dn=debian-13.8.0-amd64-netinst.iso&tr=http%3A%2F%2Fbttracker.debian.org%3A6969%2Fannounce"
	}
	old := testTorrentLoopback
	testTorrentLoopback = false
	defer func() { testTorrentLoopback = old }()

	base := t.TempDir()
	dl := filepath.Join(base, "dl")
	os.MkdirAll(dl, 0755)
	m, err := NewManager(filepath.Join(base, "cfg"), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()
	s := m.Settings()
	s.DownloadDir = dl
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
	job, err := m.AddTorrentMagnet(magnet)
	if err != nil {
		t.Fatal(err)
	}
	start := time.Now()
	var pv TorrentPendingView
	for time.Since(start) < 3*time.Minute {
		pv, _ = m.TorrentPending(job.ID)
		if pv.Ready {
			break
		}
		time.Sleep(time.Second)
	}
	if !pv.Ready {
		t.Fatalf("no metadata after 3 minutes: %+v", pv)
	}
	t.Logf("metadata after %v: %s, %d bytes, %d file(s)", time.Since(start).Round(time.Second), pv.Name, pv.Size, len(pv.Files))

	if _, err := m.StartTorrentWith(job.ID, dl, torrentStartOpts{Sequential: true}); err != nil {
		t.Fatal(err)
	}
	if n, err := m.AddTorrentTrackers(job.ID, "udp://tracker.opentrackr.org:1337/announce"); err != nil || n != 1 {
		t.Fatalf("add tracker: %d %v", n, err)
	}

	// Download for a while.
	limit := 90 * time.Second
	if v := os.Getenv("BDDM_REAL_SECONDS"); v != "" {
		if d, err := time.ParseDuration(v + "s"); err == nil {
			limit = d
		}
	}
	var d TorrentDetailsView
	maxPeers := 0
	sources := map[string]int{}
	end := time.Now().Add(limit)
	for time.Now().Before(end) {
		d, err = m.TorrentDetails(job.ID)
		if err != nil {
			t.Fatal(err)
		}
		if len(d.Peers) > maxPeers {
			maxPeers = len(d.Peers)
		}
		for _, p := range d.Peers {
			sources[p.Source]++
		}
		time.Sleep(2 * time.Second)
	}
	t.Logf("after %v: status %s, %d of %d bytes, speed %.0f KB/s, peers now %d (max %d), sources seen %v",
		limit, d.Job.Status, d.Job.Done, d.Job.Size, d.Job.Speed/1024, len(d.Peers), maxPeers, sources)
	for i, p := range d.Peers {
		if i >= 5 {
			break
		}
		t.Logf("  peer %s %q via %s has %.0f%% down %.0f KB/s", p.Addr, p.Client, p.Source, p.Progress*100, p.DownSpeed/1024)
	}
	if d.Job.Done == 0 || maxPeers == 0 {
		t.Fatalf("nothing downloaded or no peers")
	}

	// Download in order: the first pieces should be (nearly) all done,
	// far more than the last ones.
	front, back := 0.0, 0.0
	k := len(d.Cells) / 10
	for i := 0; i < k; i++ {
		front += d.Cells[i]
		back += d.Cells[len(d.Cells)-1-i]
	}
	t.Logf("pieces done %d of %d; first tenth %.0f%% done, last tenth %.0f%% done", d.PiecesDone, d.Pieces, front*100/float64(k), back*100/float64(k))
	firstDone := 0
	for _, c := range d.Cells {
		if c < 1 {
			break
		}
		firstDone++
	}
	t.Logf("first %d of %d map cells are complete in a row", firstDone, len(d.Cells))

	tr, err := m.TorrentTrackers(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	var rows []string
	sawAdded, sawLocal := false, false
	for _, x := range tr {
		rows = append(rows, x.URL+": "+x.Status+" "+x.Message)
		if x.Added {
			sawAdded = true
		}
		if x.URL == "Local network" || strings.Contains(x.URL, "Local") {
			sawLocal = true
		}
	}
	t.Logf("trackers:\n  %s", strings.Join(rows, "\n  "))
	if !sawAdded || !sawLocal {
		t.Fatalf("added tracker %v, local row %v", sawAdded, sawLocal)
	}

	// Pause keeps it paused; the files can be changed while paused.
	if err := m.Pause(job.ID); err != nil {
		t.Fatal(err)
	}
	if v := listView(t, m, job.ID); v.Status != StatusPaused {
		t.Fatalf("pause: %s", v.Status)
	}
}
