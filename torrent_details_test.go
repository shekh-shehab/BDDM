package main

import (
	"bytes"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"
	"golang.org/x/time/rate"
)

func TestPieceCells(t *testing.T) {
	done := []float64{1, 1, 0.5, 0, 0, 1}
	want := []bool{true, true, true, true, false, false}
	got := pieceCells(done, want, 10)
	exp := []float64{1, 1, 0.5, 0, -1, -1}
	if len(got) != len(exp) {
		t.Fatalf("cells %v", got)
	}
	for i := range exp {
		if got[i] != exp[i] {
			t.Fatalf("cells %v, want %v", got, exp)
		}
	}
	// Grouped: 6 pieces in 3 cells; unwanted pieces do not count.
	got = pieceCells(done, want, 3)
	if len(got) != 3 || got[0] != 1 || got[1] != 0.25 || got[2] != -1 {
		t.Fatalf("grouped cells %v", got)
	}
	// Many pieces never give more than the limit.
	big := make([]float64, 10000)
	if n := len(pieceCells(big, nil, pieceMapCells)); n != pieceMapCells {
		t.Fatalf("big torrent: %d cells", n)
	}
	if n := len(pieceCells(nil, nil, 5)); n != 0 {
		t.Fatalf("empty: %d", n)
	}
}

func TestPeerSourceName(t *testing.T) {
	cases := map[torrent.PeerSource]string{
		torrent.PeerSourceTracker: "Tracker", torrent.PeerSourceDhtGetPeers: "DHT",
		torrent.PeerSourceDhtAnnouncePeer: "DHT", torrent.PeerSourcePex: "Peer exchange",
		torrent.PeerSourceLPD: "Local network", torrent.PeerSourceIncoming: "Incoming",
		torrent.PeerSourceDirect: "Added by hand", "": "Unknown", "Zz": "Other",
	}
	for in, want := range cases {
		if got := peerSourceName(in); got != want {
			t.Errorf("%q: %q, want %q", in, got, want)
		}
	}
	if r := byteRate(100, 300, 2*time.Second); r != 100 {
		t.Fatalf("rate %v", r)
	}
	if r := byteRate(300, 100, time.Second); r != 0 {
		t.Fatalf("rate after a reconnect %v", r)
	}
}

// A real swarm: BDDM downloads, then seeds to a leecher. The details show
// the full piece map, the leecher as a peer with its progress and the
// bytes sent to it, and the overview numbers. The HTTP route returns them.
func TestTorrentDetailsRealSwarm(t *testing.T) {
	data := bytes.Repeat([]byte("DETAILS-SWARM-01"), 1<<14) // 256 KiB
	tmp := t.TempDir()
	meta, mi, srcDir := writeTestTorrent(t, tmp, "details.bin", data)
	seeder := startTestSeeder(t, mi, srcDir)
	m, dl := torrentTestManager(t)
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}

	// Before it starts: no piece map, no peers, but the size of the pieces.
	d, err := m.TorrentDetails(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if d.Running || len(d.Peers) != 0 || d.InfoHash == "" {
		t.Fatalf("not started: %+v", d)
	}

	if _, err := m.StartTorrent(job.ID, dl); err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if err := m.addTorrentClientPeer(job.ID, seeder); err != nil {
		t.Fatal(err)
	}
	waitTorrentStatus(t, m, job.ID, StatusSeeding, 20*time.Second)
	d, err = m.TorrentDetails(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if !d.Running || d.Pieces == 0 || d.PiecesDone != d.Pieces || d.PieceLength != pieceLen(t, mi) {
		t.Fatalf("pieces after download: running=%v %d/%d len=%d", d.Running, d.PiecesDone, d.Pieces, d.PieceLength)
	}
	for i, c := range d.Cells {
		if c != 1 {
			t.Fatalf("cell %d is %v after the download", i, c)
		}
	}
	if d.Job.Status != StatusSeeding || d.Job.Done != int64(len(data)) {
		t.Fatalf("overview: %+v", d.Job)
	}

	// A slow leecher (64 KB/s) stays connected long enough to be listed.
	lcfg := torrent.NewDefaultClientConfig()
	lcfg.DataDir = t.TempDir()
	lcfg.Slogger = slog.New(slog.DiscardHandler)
	lcfg.ListenHost = func(string) string { return "127.0.0.1" }
	lcfg.ListenPort = 0
	lcfg.NoDHT, lcfg.DisableTrackers, lcfg.DisablePEX = true, true, true
	lcfg.NoDefaultPortForwarding, lcfg.DisableIPv6, lcfg.DisableUTP = true, true, true
	lcfg.DownloadRateLimiter = rate.NewLimiter(64<<10, 16<<10)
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
	if err := m.addTorrentClientPeer(job.ID, leecher); err != nil {
		t.Fatal(err)
	}
	// Sample a few times: the second sample gives a speed.
	var peer TorrentPeerView
	sawSpeed := false
	deadline := time.Now().Add(10 * time.Second)
	lastAdd := time.Now()
	for time.Now().Before(deadline) {
		if time.Since(lastAdd) > 2*time.Second && len(d.Peers) == 0 {
			// Dial the other way too, in case the first dial was lost.
			m.mu.Lock()
			cl := m.tClient
			m.mu.Unlock()
			lt.AddClientPeer(cl)
			lastAdd = time.Now()
		}
		d, _ = m.TorrentDetails(job.ID)
		for _, p := range d.Peers {
			if p.Progress >= 0 && p.Progress < 1 {
				peer = p
				if p.UpSpeed > 0 && p.Uploaded > 0 {
					sawSpeed = true
				}
			}
		}
		if sawSpeed {
			break
		}
		time.Sleep(300 * time.Millisecond)
	}
	if peer.Addr == "" || !strings.HasPrefix(peer.Addr, "127.0.0.1:") {
		t.Fatalf("leecher not listed as a peer: %+v", d.Peers)
	}
	// BDDM dialled it (AddClientPeer gives no source: "Unknown"), or the
	// leecher dialled BDDM ("Incoming").
	if peer.Source != "Unknown" && peer.Source != "Incoming" {
		t.Fatalf("source %q", peer.Source)
	}
	if !sawSpeed {
		t.Fatalf("no upload speed for the leecher: %+v", peer)
	}
	select {
	case <-lt.Complete().On():
	case <-time.After(20 * time.Second):
		t.Fatal("leecher did not finish")
	}

	// The HTTP route.
	s := &server{m: m, port: "0"}
	req := httptest.NewRequest(http.MethodGet, "/api/torrent/"+job.ID+"/details", nil)
	req.SetPathValue("id", job.ID)
	rec := httptest.NewRecorder()
	s.handleTorrentDetails(rec, req)
	if rec.Code != 200 {
		t.Fatalf("route: %d %s", rec.Code, rec.Body.String())
	}
	var out struct {
		OK      bool               `json:"ok"`
		Details TorrentDetailsView `json:"details"`
	}
	body, _ := io.ReadAll(rec.Body)
	if err := json.Unmarshal(body, &out); err != nil || !out.OK || out.Details.Pieces != d.Pieces {
		t.Fatalf("route body: %v %s", err, body)
	}
	if !strings.Contains(string(body), `"infoHash"`) || !strings.Contains(string(body), `"cells"`) {
		t.Fatalf("route body fields: %s", body)
	}
	bad := httptest.NewRequest(http.MethodGet, "/api/torrent/nope/details", nil)
	bad.SetPathValue("id", "nope")
	rec = httptest.NewRecorder()
	s.handleTorrentDetails(rec, bad)
	if rec.Code != 404 {
		t.Fatalf("unknown id: %d", rec.Code)
	}
	got, _ := os.ReadFile(filepath.Join(dl, "details.bin"))
	if !bytes.Equal(got, data) {
		t.Fatal("data mismatch")
	}
}

func pieceLen(t *testing.T, mi *metainfo.MetaInfo) int64 {
	t.Helper()
	info, err := mi.UnmarshalInfo()
	if err != nil {
		t.Fatal(err)
	}
	return info.PieceLength
}
