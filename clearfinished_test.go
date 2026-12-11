package main

import (
	"strings"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// Item 193: "Clear finished" removes completed and failed downloads from the
// list, keeps running, waiting and paused downloads, and never deletes files.

func addClearTestJob(m *Manager, id, status, dir, name string, removed bool) *Job {
	j := &Job{ID: id, URL: "https://example.com/" + name, Name: name, Dir: dir, Status: status, Started: time.Now(), Removed: removed}
	j.done.Store(10)
	m.mu.Lock()
	m.jobs = append(m.jobs, j)
	m.mu.Unlock()
	return j
}

func clearTestIDs(list []JobView) map[string]bool {
	ids := map[string]bool{}
	for _, v := range list {
		ids[v.ID] = true
	}
	return ids
}

func writeClearTestFile(t *testing.T, dir, name string) string {
	t.Helper()
	if err := os.MkdirAll(dir, 0755); err != nil {
		t.Fatal(err)
	}
	p := filepath.Join(dir, name)
	if err := os.WriteFile(p, []byte("saved file "+name), 0644); err != nil {
		t.Fatal(err)
	}
	return p
}

func checkClearTestFile(t *testing.T, p, name string) {
	t.Helper()
	data, err := os.ReadFile(p)
	if err != nil {
		t.Errorf("saved file %s should stay on disk: %v", name, err)
		return
	}
	if string(data) != "saved file "+name {
		t.Errorf("saved file %s changed: %q", name, data)
	}
}

func TestClearHistoryKeepsActiveAndFiles(t *testing.T) {
	m, dl := newTestManager(t, 1)
	files := map[string]string{}
	for _, n := range []string{"done.bin", "failed.bin", "down.bin", "paused.bin", "queued.bin", "seed.bin"} {
		files[n] = writeClearTestFile(t, dl, n)
	}
	addClearTestJob(m, "done1", StatusDone, dl, "done.bin", false)
	addClearTestJob(m, "err1", StatusError, dl, "failed.bin", false)
	addClearTestJob(m, "old1", StatusDone, dl, "done.bin", true) // removed from the list earlier, still in history
	addClearTestJob(m, "down1", StatusDownloading, dl, "down.bin", false)
	addClearTestJob(m, "paused1", StatusPaused, dl, "paused.bin", false)
	addClearTestJob(m, "queued1", StatusQueued, dl, "queued.bin", false)
	addClearTestJob(m, "seed1", StatusSeeding, dl, "seed.bin", false)
	addClearTestJob(m, "pend1", StatusPending, dl, "pending.bin", false)

	m.ClearHistory()

	list := clearTestIDs(m.List())
	for _, id := range []string{"done1", "err1"} {
		if list[id] {
			t.Errorf("%s should be removed from the list", id)
		}
	}
	for _, id := range []string{"down1", "paused1", "queued1", "seed1"} {
		if !list[id] {
			t.Errorf("%s should stay in the list", id)
		}
	}
	hist := map[string]bool{}
	for _, v := range m.History("") {
		hist[v.ID] = true
	}
	if hist["done1"] || hist["err1"] || hist["old1"] {
		t.Errorf("finished downloads should be forgotten: %v", hist)
	}
	m.mu.Lock()
	pending := false
	for _, j := range m.jobs {
		if j.ID == "pend1" {
			pending = true
		}
	}
	m.mu.Unlock()
	if !pending {
		t.Error("a download waiting in the Download File Info window should stay")
	}
	for n, p := range files {
		checkClearTestFile(t, p, n)
	}

	// The saved history matches: finished ones are gone after a restart too.
	data, err := os.ReadFile(m.historyPath())
	if err != nil {
		t.Fatal(err)
	}
	var saved []*Job
	if err := json.Unmarshal(data, &saved); err != nil {
		t.Fatal(err)
	}
	for _, j := range saved {
		if j.Status == StatusDone || j.Status == StatusError {
			t.Errorf("saved history still has finished download %s", j.ID)
		}
	}
}

func TestClearHistoryHTTPHandler(t *testing.T) {
	m, dl := newTestManager(t, 1)
	doneFile := writeClearTestFile(t, dl, "movie.mp4")
	pausedFile := writeClearTestFile(t, dl, "archive.iso.bddm")
	addClearTestJob(m, "doneA", StatusDone, dl, "movie.mp4", false)
	addClearTestJob(m, "errA", StatusError, dl, "broken.zip", false)
	addClearTestJob(m, "pausedA", StatusPaused, dl, "archive.iso", false)
	addClearTestJob(m, "queuedA", StatusQueued, dl, "later.pdf", false)
	addClearTestJob(m, "downA", StatusDownloading, dl, "now.rar", false)

	srv := httptest.NewServer(newServer(m, "0", func() {}, nil))
	t.Cleanup(srv.Close)

	res, err := http.Post(srv.URL+"/api/history/clear", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != 200 {
		t.Fatalf("POST /api/history/clear status %d", res.StatusCode)
	}

	lr, err := http.Get(srv.URL + "/api/list")
	if err != nil {
		t.Fatal(err)
	}
	defer lr.Body.Close()
	var body struct {
		Jobs []JobView `json:"jobs"`
	}
	if err := json.NewDecoder(lr.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	ids := clearTestIDs(body.Jobs)
	if ids["doneA"] || ids["errA"] {
		t.Errorf("finished downloads still in /api/list: %v", ids)
	}
	for _, id := range []string{"pausedA", "queuedA", "downA"} {
		if !ids[id] {
			t.Errorf("%s should stay in /api/list", id)
		}
	}
	checkClearTestFile(t, doneFile, "movie.mp4")
	checkClearTestFile(t, pausedFile, "archive.iso.bddm")

	// Calling it again with nothing finished changes nothing.
	res2, err := http.Post(srv.URL+"/api/history/clear", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	res2.Body.Close()
	if n := len(m.List()); n != 3 {
		t.Errorf("second clear should keep the 3 unfinished downloads, list has %d", n)
	}
}

func TestClearFinishedButtonInUI(t *testing.T) {
	index := readUI(t, "index.html")
	for _, want := range []string{
		`id="clearFinished"`,
		`>Clear finished</button>`,
		`api("/api/history/clear", {})`,
		`Your saved files are not deleted.`,
	} {
		if !strings.Contains(index, want) {
			t.Errorf("ui/index.html missing %q", want)
		}
	}
}
