package main

import (
	"bytes"
	"log/slog"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
)

// lsdTestConfig is the real BDDM client config (not the test loopback one)
// with only trackers, DHT, PEX and port forwarding turned off, so local
// discovery is the only way the two clients can find each other.
func lsdTestConfig(t *testing.T, m *Manager, dataDir string) *torrent.ClientConfig {
	t.Helper()
	old := testTorrentLoopback
	testTorrentLoopback = false
	m.tLoopback = false
	cfg := m.newTorrentConfig()
	testTorrentLoopback = old
	cfg.ListenPort = 0
	cfg.NoDHT, cfg.DisableTrackers, cfg.DisablePEX, cfg.NoDefaultPortForwarding = true, true, true, true
	cfg.DisableUTP = true
	cfg.DataDir = dataDir
	cfg.DefaultStorage = nil
	cfg.Slogger = slog.New(slog.DiscardHandler)
	return cfg
}

func TestLocalPeersSettingTurnsOnLSD(t *testing.T) {
	m, err := NewManager(t.TempDir(), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()
	if !m.Settings().LocalPeers {
		t.Fatal("Find torrent peers on my local network should be on by default")
	}
	cfg := lsdTestConfig(t, m, t.TempDir())
	if cfg.LocalServiceDiscovery == nil || !m.tLSD {
		t.Fatal("local service discovery should be on")
	}
	s := m.Settings()
	s.LocalPeers = false
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
	if cfg := lsdTestConfig(t, m, t.TempDir()); cfg.LocalServiceDiscovery != nil || m.tLSD {
		t.Fatal("local service discovery should be off when the setting is off")
	}
	// The test loopback client never multicasts.
	m.tLoopback = true
	if cfg := m.newTorrentConfig(); cfg.LocalServiceDiscovery != nil {
		t.Fatal("loopback test client must not use local discovery")
	}
}

// Two real clients that can only meet through Local Service Discovery
// (multicast on this machine's network). Needs multicast, so it only runs
// with BDDM_LSD_TEST=1.
func TestLocalPeerDiscoveryFindsPeer(t *testing.T) {
	if os.Getenv("BDDM_LSD_TEST") == "" {
		t.Skip("set BDDM_LSD_TEST=1 to test local peer discovery over multicast")
	}
	data := bytes.Repeat([]byte("LSD-LOCAL-PEER-"), 20000)
	tmp := t.TempDir()
	_, mi, srcDir := writeTestTorrent(t, tmp, "lsd.bin", data)

	m, err := NewManager(filepath.Join(tmp, "cfg"), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()
	seedCfg := lsdTestConfig(t, m, srcDir)
	seedCfg.Seed = true
	seeder, err := torrent.NewClient(seedCfg)
	if err != nil {
		t.Fatal(err)
	}
	defer seeder.Close()
	st, err := seeder.AddTorrent(mi)
	if err != nil {
		t.Fatal(err)
	}
	<-st.GotInfo()
	st.VerifyData()

	leechDir := filepath.Join(tmp, "leech")
	os.MkdirAll(leechDir, 0755)
	leecher, err := torrent.NewClient(lsdTestConfig(t, m, leechDir))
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
	deadline := time.Now().Add(60 * time.Second)
	sources := map[torrent.PeerSource]bool{}
	for time.Now().Before(deadline) {
		for _, pc := range lt.PeerConns() {
			sources[pc.Discovery] = true
		}
		if lt.BytesCompleted() == lt.Length() {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	if lt.BytesCompleted() != lt.Length() {
		t.Fatalf("leecher did not finish through local discovery: %d / %d", lt.BytesCompleted(), lt.Length())
	}
	got, _ := os.ReadFile(filepath.Join(leechDir, "lsd.bin"))
	if !bytes.Equal(got, data) {
		t.Fatal("data mismatch")
	}
	t.Logf("downloaded %d bytes from a peer found on the local network (peer sources seen: %v; L = local discovery, I = the seeder found us and connected)", len(data), sources)
}
