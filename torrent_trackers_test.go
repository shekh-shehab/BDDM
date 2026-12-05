package main

import (
	"bytes"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
)

func TestParseTrackerStatusLine(t *testing.T) {
	for _, c := range []struct {
		in     string
		status string
		peers  int
		msg    string
		next   string
	}{
		{"next ann: anytime, last ann: never", trackerStatusNotYet, -1, "", ""},
		{"next ann: 29m0s, last ann: 12 peers", trackerStatusWorking, 12, "", "29m0s"},
		{"next ann: 1m0s, last ann: 0 peers", trackerStatusWorking, 0, "", "1m0s"},
		{"next ann: anytime, last ann: announcing: dial tcp: connection refused", trackerStatusError, -1, "announcing: dial tcp: connection refused", ""},
		{"{Dials:1 Errors:0}", trackerStatusConnected, -1, "", ""},
	} {
		got := parseTrackerStatusLine(c.in)
		if got.Status != c.status || got.Peers != c.peers || got.Message != c.msg || got.Next != c.next {
			t.Errorf("%q: got %+v", c.in, got)
		}
	}
}

func TestParseClientTrackerStatusReport(t *testing.T) {
	report := strings.Join([]string{
		"Listen port: 6881",
		"# Torrents: 2 (1 incomplete)",
		"",
		"first",
		"Infohash: AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		"Enabled trackers:",
		`    URL                              Extra`,
		`    "udp://tracker.example:1337/a"   next ann: 29m0s, last ann: 7 peers`,
		`    "http://bad.example/announce"    next ann: anytime, last ann: tracker error`,
		"DHT Announces: 0",
		"",
		"second",
		"Infohash: bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
		"Enabled trackers:",
		`    URL  Extra`,
		"DHT Announces: 1",
	}, "\n")
	got := parseClientTrackerStatus(report)
	a := got[strings.Repeat("a", 40)]
	if a["udp://tracker.example:1337/a"].Status != trackerStatusWorking || a["udp://tracker.example:1337/a"].Peers != 7 {
		t.Fatalf("first tracker: %+v", a)
	}
	if a["http://bad.example/announce"].Status != trackerStatusError || a["http://bad.example/announce"].Message != "tracker error" {
		t.Fatalf("second tracker: %+v", a)
	}
	if len(got[strings.Repeat("b", 40)]) != 0 {
		t.Fatalf("second torrent should have no trackers: %+v", got)
	}
}

func TestSplitTrackerText(t *testing.T) {
	urls, bad := splitTrackerText("udp://tracker.opentrackr.org:1337/announce\n\nhttps://tracker.example/announce, udp://tracker.opentrackr.org:1337/announce\r\nwss://tracker.webtorrent.dev")
	if len(bad) != 0 || len(urls) != 3 {
		t.Fatalf("urls=%v bad=%v", urls, bad)
	}
	_, bad = splitTrackerText("udp://no-port.example/announce ftp://x.example/a hello")
	if len(bad) != 3 {
		t.Fatalf("expected 3 bad entries, got %v", bad)
	}
}

func TestWithUserTrackers(t *testing.T) {
	list := [][]string{{"udp://a:1/x"}, {"udp://b:1/x"}}
	got := withUserTrackers(list, []string{"udp://b:1/x", "udp://c:1/x"})
	if len(got) != 3 || len(got[2]) != 1 || got[2][0] != "udp://c:1/x" {
		t.Fatalf("got %v", got)
	}
	if same := withUserTrackers(list, []string{"udp://a:1/x"}); len(same) != 2 {
		t.Fatalf("no new tier expected: %v", same)
	}
}

// The status shown is the library's own announce result, read from its
// status report: check the real report of a real client against a local
// HTTP tracker that works and one that refuses connections.
func TestTrackerStatusFromRealClient(t *testing.T) {
	var hits int
	tr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		w.Write([]byte("d8:intervali1800e5:peers0:e"))
	}))
	defer tr.Close()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	deadURL := "http://" + ln.Addr().String() + "/announce"
	ln.Close()

	data := bytes.Repeat([]byte("TRACKER-STATUS-"), 1000)
	tmp := t.TempDir()
	_, mi, _ := writeTestTorrent(t, tmp, "trk.bin", data)
	mi.AnnounceList = [][]string{{tr.URL + "/announce"}, {deadURL}}

	cfg := torrent.NewDefaultClientConfig()
	cfg.DataDir = t.TempDir()
	cfg.Slogger = slog.New(slog.DiscardHandler)
	cfg.ListenHost = func(string) string { return "127.0.0.1" }
	cfg.ListenPort = 0
	cfg.NoDHT, cfg.DisablePEX, cfg.NoDefaultPortForwarding, cfg.DisableIPv6, cfg.DisableUTP = true, true, true, true, true
	cl, err := torrent.NewClient(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	th, err := cl.AddTorrent(mi)
	if err != nil {
		t.Fatal(err)
	}
	th.DownloadAll()
	hash := strings.ToLower(th.InfoHash().HexString())
	deadline := time.Now().Add(20 * time.Second)
	var st map[string]trackerLine
	for time.Now().Before(deadline) {
		var buf bytes.Buffer
		cl.WriteStatus(&buf)
		st = parseClientTrackerStatus(buf.String())[hash]
		if st[tr.URL+"/announce"].Status == trackerStatusWorking && st[deadURL].Status == trackerStatusError {
			if st[tr.URL+"/announce"].Peers != 0 {
				t.Fatalf("peers: %+v", st)
			}
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	t.Fatalf("tracker status not as expected (hits=%d): %+v", hits, st)
}

func TestAddTorrentTrackersSavedAndUsed(t *testing.T) {
	m, dl := torrentTestManager(t)
	data := bytes.Repeat([]byte("ADD-TRACKERS-"), 3000)
	meta, _, _ := writeTestTorrent(t, t.TempDir(), "addtrk.bin", data)
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.StartTorrent(job.ID, dl); err != nil {
		t.Fatal(err)
	}
	if _, err := m.AddTorrentTrackers(job.ID, "not a tracker"); err == nil {
		t.Fatal("expected an error for a bad address")
	}
	n, err := m.AddTorrentTrackers(job.ID, "udp://tracker.example.org:1337/announce\nhttps://tracker.example.net/announce")
	if err != nil || n != 2 {
		t.Fatalf("add: n=%d err=%v", n, err)
	}
	if _, err := m.AddTorrentTrackers(job.ID, "udp://tracker.example.org:1337/announce"); err == nil {
		t.Fatal("adding the same tracker again should say it is already there")
	}
	jj := torrentJob(m, job.ID)
	m.mu.Lock()
	th := jj.th
	m.mu.Unlock()
	live := liveAnnounceList(th)
	if !announceListHas(live, "udp://tracker.example.org:1337/announce") || !announceListHas(live, "https://tracker.example.net/announce") {
		t.Fatalf("running torrent did not get the trackers: %v", live)
	}
	list, err := m.TorrentTrackers(job.ID)
	if err != nil {
		t.Fatal(err)
	}
	added := 0
	kinds := map[string]bool{}
	for _, v := range list {
		kinds[v.Kind] = true
		if v.Added {
			added++
		}
	}
	if added != 2 || !kinds["dht"] || !kinds["pex"] {
		t.Fatalf("trackers view: %+v", list)
	}

	// After a restart the added trackers are still there and used again.
	cfg := m.configDir
	m.Shutdown()
	m2 := reopenTorrentManager(t, cfg, dl, true)
	waitTorrentStatus(t, m2, job.ID, StatusDownloading, 10*time.Second)
	j2 := torrentJob(m2, job.ID)
	m2.mu.Lock()
	th = j2.th
	m2.mu.Unlock()
	live = liveAnnounceList(th)
	if !announceListHas(live, "udp://tracker.example.org:1337/announce") {
		t.Fatalf("added tracker lost after restart: %v", live)
	}
}
