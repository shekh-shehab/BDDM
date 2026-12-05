package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/anacrolix/torrent/bencode"
	"github.com/anacrolix/torrent/metainfo"
)

// writeTestTorrentDir makes a multi-file torrent from files (name -> data)
// inside a folder called dirName.
func writeTestTorrentDir(t *testing.T, base, dirName string, names []string, files map[string][]byte) (metaPath string, mi *metainfo.MetaInfo, srcDir string) {
	t.Helper()
	srcDir = filepath.Join(base, "src")
	root := filepath.Join(srcDir, dirName)
	if err := os.MkdirAll(root, 0755); err != nil {
		t.Fatal(err)
	}
	for _, n := range names {
		if err := os.WriteFile(filepath.Join(root, n), files[n], 0644); err != nil {
			t.Fatal(err)
		}
	}
	info := metainfo.Info{PieceLength: 32 * 1024}
	if err := info.BuildFromFilePath(root); err != nil {
		t.Fatal(err)
	}
	mi = &metainfo.MetaInfo{}
	mi.SetDefaults()
	var err error
	if mi.InfoBytes, err = bencode.Marshal(&info); err != nil {
		t.Fatal(err)
	}
	metaPath = filepath.Join(base, dirName+".torrent")
	f, err := os.Create(metaPath)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if err := mi.Write(f); err != nil {
		t.Fatal(err)
	}
	return metaPath, mi, srcDir
}

func TestNormalizeSkip(t *testing.T) {
	got, err := normalizeSkip([]int{3, 1, 1, -1, 9}, 4)
	if err != nil || len(got) != 2 || got[0] != 1 || got[1] != 3 {
		t.Fatalf("got %v %v", got, err)
	}
	if _, err := normalizeSkip([]int{0, 1, 2}, 3); err != errNoFileChosen {
		t.Fatalf("skipping every file should be refused, got %v", err)
	}
	if got, err := normalizeSkip(nil, 3); err != nil || len(got) != 0 {
		t.Fatalf("nil: %v %v", got, err)
	}
}

func TestWantedLength(t *testing.T) {
	info := &metainfo.Info{Name: "d", PieceLength: 16, Files: []metainfo.FileInfo{
		{Length: 10, Path: []string{"a"}}, {Length: 20, Path: []string{"b"}}, {Length: 30, Path: []string{"c"}},
	}}
	if n := wantedLength(info, nil); n != 60 {
		t.Fatalf("all: %d", n)
	}
	if n := wantedLength(info, []int{1}); n != 40 {
		t.Fatalf("skip b: %d", n)
	}
}

func TestTorrentFileSelection(t *testing.T) {
	names := []string{"a-keep.bin", "b-skip.bin", "c-keep.bin"}
	files := map[string][]byte{
		"a-keep.bin": bytes.Repeat([]byte("A-KEEP-"), 10000), // ~70 KB
		"b-skip.bin": bytes.Repeat([]byte("B-SKIP-"), 60000), // ~420 KB
		"c-keep.bin": bytes.Repeat([]byte("C-KEEP-"), 10000), // ~70 KB
	}
	tmp := t.TempDir()
	meta, mi, srcDir := writeTestTorrentDir(t, tmp, "multi", names, files)
	seeder := startTestSeeder(t, mi, srcDir)

	m, dl := torrentTestManager(t)
	job, err := m.AddTorrentFile(meta, nil)
	if err != nil {
		t.Fatal(err)
	}
	pend, err := m.TorrentPending(job.ID)
	if err != nil || len(pend.Files) != 3 || !pend.Files[1].Selected || pend.Files[1].Index != 1 {
		t.Fatalf("pending files: %+v %v", pend.Files, err)
	}
	if _, err := m.StartTorrentWith(job.ID, dl, torrentStartOpts{Skip: []int{0, 1, 2}}); err == nil {
		t.Fatal("starting with no file chosen should be refused")
	}
	if _, err := m.StartTorrentWith(job.ID, dl, torrentStartOpts{Skip: []int{1}}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if err := m.addTorrentClientPeer(job.ID, seeder); err != nil {
		t.Fatal(err)
	}
	want := int64(len(files["a-keep.bin"]) + len(files["c-keep.bin"]))
	view := waitTorrentStatus(t, m, job.ID, StatusSeeding, 20*time.Second)
	if view.Size != want || view.Done != want {
		t.Fatalf("size/done should be the chosen files: %+v (want %d)", view, want)
	}
	for _, n := range []string{"a-keep.bin", "c-keep.bin"} {
		got, err := os.ReadFile(filepath.Join(dl, "multi", n))
		if err != nil || !bytes.Equal(got, files[n]) {
			t.Fatalf("%s not downloaded correctly: %v", n, err)
		}
	}
	list, err := m.TorrentFiles(job.ID)
	if err != nil || len(list) != 3 || list[1].Selected || !list[0].Selected {
		t.Fatalf("files view: %+v %v", list, err)
	}
	if list[1].Done >= list[1].Size {
		t.Fatalf("the skipped file should not be complete: %+v", list[1])
	}

	// Change the choice later: the skipped file is downloaded too.
	if _, err := m.SetTorrentFiles(job.ID, []int{0, 1, 2}); err == nil {
		t.Fatal("unticking every file should be refused")
	}
	v, err := m.SetTorrentFiles(job.ID, nil)
	if err != nil {
		t.Fatal(err)
	}
	if v.Status != StatusDownloading {
		t.Fatalf("after adding a file the torrent should download again, got %s", v.Status)
	}
	if err := m.addTorrentClientPeer(job.ID, seeder); err != nil {
		t.Fatal(err)
	}
	view = waitTorrentStatus(t, m, job.ID, StatusSeeding, 20*time.Second)
	if total := int64(len(files["a-keep.bin"]) + len(files["b-skip.bin"]) + len(files["c-keep.bin"])); view.Size != total || view.Done != total {
		t.Fatalf("after choosing every file: %+v (want %d)", view, total)
	}
	got, err := os.ReadFile(filepath.Join(dl, "multi", "b-skip.bin"))
	if err != nil || !bytes.Equal(got, files["b-skip.bin"]) {
		t.Fatalf("b-skip.bin should be downloaded after choosing it: %v", err)
	}

	// The choice is saved: skip c, restart, and it is still skipped.
	if _, err := m.SetTorrentFiles(job.ID, []int{2}); err != nil {
		t.Fatal(err)
	}
	cfg := m.configDir
	m.Shutdown()
	m2 := reopenTorrentManager(t, cfg, dl, true)
	list, err = m2.TorrentFiles(job.ID)
	if err != nil || list[2].Selected || !list[1].Selected {
		t.Fatalf("file choice lost after restart: %+v %v", list, err)
	}
}
