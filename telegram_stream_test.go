package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const sampleTelegramWebKRaw = `https://web.telegram.org/k/stream/{"dcId":5,"location":{"_":"inputDocumentFileLocation","id":"6289457560307114078","access_hash":"1331171242454721451","file_reference":[5,0,0,0,0,221,76,115,182,0,0,2,191,107,41,225,206,227,246,11,30,118,86,233,92,121,128,133,136,138,221,53,64]},"size":151900402,"mimeType":"video/mp4","fileName":"class 5"}`

func TestIsTelegramStreamURL(t *testing.T) {
	encoded := "https://web.telegram.org/k/stream/" + url.PathEscape(`{"dcId":5,"location":{"id":"6289457560307114078"},"size":151900402,"mimeType":"video/mp4","fileName":"class 5"}`)
	yes := []string{
		sampleTelegramWebKRaw,
		encoded,
		"https://web.telegram.org/a/progressive/document501234567890",
		"https://web.telegram.org/z/progressive/msg-1-2",
		"https://webk.telegram.org/stream/%7B%22size%22%3A100%7D",
		"https://weba.telegram.org/progressive/doc123",
		"https://web.telegram.org/k/hls/" + url.PathEscape(`{"dcId":5,"size":100,"mimeType":"video/mp4","fileName":"clip"}`),
		"https://web.telegram.org/k/hls_quality_file/%7B%22docId%22%3A%221%22%7D",
		"https://web.telegram.org/k/hls_stream/%7B%22size%22%3A100%7D",
	}
	for _, u := range yes {
		if !isTelegramStreamURL(u) {
			t.Errorf("expected isTelegramStreamURL(%q) = true", u)
		}
	}
	no := []string{
		"https://web.telegram.org/k/#-100123456789",
		"https://t.me/somechannel/123",
		"https://example.com/k/stream/123",
		"https://example.com/a/progressive/123",
		"",
	}
	for _, u := range no {
		if isTelegramStreamURL(u) {
			t.Errorf("expected isTelegramStreamURL(%q) = false", u)
		}
	}
}

func TestParseTelegramStreamMeta(t *testing.T) {
	name, size, mimeType, ok := parseTelegramStreamMeta(sampleTelegramWebKRaw)
	if !ok {
		t.Fatal("expected ok=true")
	}
	if name != "class 5.mp4" {
		t.Errorf("name = %q, want %q", name, "class 5.mp4")
	}
	if size != 151900402 {
		t.Errorf("size = %d, want 151900402", size)
	}
	if mimeType != "video/mp4" {
		t.Errorf("mimeType = %q, want video/mp4", mimeType)
	}

	// Already has .mp4 extension -> should not double-append.
	u2 := "https://web.telegram.org/k/stream/" + url.PathEscape(`{"size":42,"mimeType":"video/mp4","fileName":"lecture 1.mp4"}`)
	name2, _, _, ok2 := parseTelegramStreamMeta(u2)
	if !ok2 || name2 != "lecture 1.mp4" {
		t.Errorf("got (%q, %v), want (%q, true)", name2, ok2, "lecture 1.mp4")
	}

	// Web A progressive URL with query params.
	u3 := "https://web.telegram.org/a/progressive/document999?fileName=demo&mimeType=video/webm&size=12345"
	name3, size3, mime3, ok3 := parseTelegramStreamMeta(u3)
	if !ok3 || name3 != "demo.webm" || size3 != 12345 || mime3 != "video/webm" {
		t.Errorf("Web A got (%q, %d, %q, %v)", name3, size3, mime3, ok3)
	}
}

func TestTelegramStreamDirectPasteAndVideoGuard(t *testing.T) {
	dir := t.TempDir()
	m, err := NewManager(dir, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()

	encoded := "https://web.telegram.org/k/stream/" + url.PathEscape(`{"size":151900402,"mimeType":"video/mp4","fileName":"class 5"}`)

	if _, err := m.AddVideoPending(AddRequest{URL: encoded}); err == nil || !strings.Contains(err.Error(), "Telegram Web") {
		t.Fatalf("AddVideoPending error = %v, want Telegram Web explanation", err)
	}

	h := newServer(m, "9614", nil, nil)

	for _, ep := range []string{"/api/add", "/add"} {
		body, _ := json.Marshal(map[string]any{"url": encoded})
		req := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:9614"+ep, bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		if ep == "/add" {
			req.Header.Set("Origin", "chrome-extension://testext")
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != 400 {
			t.Errorf("%s status = %d, want 400 (body=%s)", ep, rec.Code, rec.Body.String())
		}
		if !strings.Contains(rec.Body.String(), "Telegram Web") {
			t.Errorf("%s body = %s, want Telegram Web message", ep, rec.Body.String())
		}
	}
}

func TestBrowserStreamEndToEndSHA256(t *testing.T) {
	cfgDir := t.TempDir()
	dlDir := filepath.Join(t.TempDir(), "Downloads")
	m, err := NewManager(cfgDir, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()

	set := m.Settings()
	set.DownloadDir = dlDir
	set.AskCaptured = false
	if _, err := m.SetSettings(set); err != nil {
		t.Fatal(err)
	}

	h := newServer(m, "9614", nil, nil)

	// Build a deterministic 3.5 MB payload.
	const totalSize = 3*1024*1024 + 512*1024
	payload := make([]byte, totalSize)
	for i := range payload {
		payload[i] = byte((i*31 + (i >> 8)*17) & 0xff)
	}
	wantHash := sha256.Sum256(payload)

	// 1. Start stream.
	startBody, _ := json.Marshal(StreamStartRequest{
		URL:      sampleTelegramWebKRaw,
		Name:     "class 5.mp4",
		Size:     totalSize,
		MimeType: "video/mp4",
		Referer:  "https://web.telegram.org/k/",
	})
	req := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:9614/ext/stream/start", bytes.NewReader(startBody))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "chrome-extension://testext")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("start status = %d: %s", rec.Code, rec.Body.String())
	}
	var startResp struct {
		OK      bool   `json:"ok"`
		ID      string `json:"id"`
		Pending bool   `json:"pending"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &startResp); err != nil || !startResp.OK || startResp.ID == "" {
		t.Fatalf("bad start response: %s", rec.Body.String())
	}
	if startResp.Pending {
		t.Fatal("expected pending=false when AskCaptured=false")
	}

	// 2. Upload irregular chunks (simulating Service Worker clamping) plus one retried duplicate chunk.
	chunkSizes := []int{512 * 1024, 700 * 1024, 1024 * 1024, 300 * 1024, 1024 * 1024}
	offset := 0
	retriedOnce := false
	for idx := 0; offset < totalSize; idx++ {
		sz := chunkSizes[idx%len(chunkSizes)]
		if offset+sz > totalSize {
			sz = totalSize - offset
		}
		chunk := payload[offset : offset+sz]
		u := fmt.Sprintf("http://127.0.0.1:9614/ext/stream/%s/chunk?offset=%d&total=%d", startResp.ID, offset, totalSize)
		creq := httptest.NewRequest(http.MethodPost, u, bytes.NewReader(chunk))
		creq.Header.Set("Content-Type", "application/octet-stream")
		creq.Header.Set("Origin", "chrome-extension://testext")
		crec := httptest.NewRecorder()
		h.ServeHTTP(crec, creq)
		if crec.Code != 200 {
			t.Fatalf("chunk at %d status = %d: %s", offset, crec.Code, crec.Body.String())
		}
		// Simulate an idempotent retry of the same chunk once.
		if !retriedOnce && offset > 0 {
			retriedOnce = true
			creq2 := httptest.NewRequest(http.MethodPost, u, bytes.NewReader(chunk))
			creq2.Header.Set("Content-Type", "application/octet-stream")
			creq2.Header.Set("Origin", "chrome-extension://testext")
			crec2 := httptest.NewRecorder()
			h.ServeHTTP(crec2, creq2)
			if crec2.Code != 200 {
				t.Fatalf("retried chunk status = %d: %s", crec2.Code, crec2.Body.String())
			}
		}
		offset += sz
	}

	// 3. Finish stream.
	finBody, _ := json.Marshal(map[string]any{"size": totalSize})
	freq := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:9614/ext/stream/"+startResp.ID+"/finish", bytes.NewReader(finBody))
	freq.Header.Set("Content-Type", "application/json")
	freq.Header.Set("Origin", "chrome-extension://testext")
	frec := httptest.NewRecorder()
	h.ServeHTTP(frec, freq)
	if frec.Code != 200 {
		t.Fatalf("finish status = %d: %s", frec.Code, frec.Body.String())
	}

	// 4. Verify SHA-256 of written file, no leftover .part file, and job Done.
	outPath := filepath.Join(dlDir, "class 5.mp4")
	gotBytes, err := os.ReadFile(outPath)
	if err != nil {
		t.Fatalf("read output file: %v", err)
	}
	if len(gotBytes) != totalSize {
		t.Fatalf("output size = %d, want %d", len(gotBytes), totalSize)
	}
	gotHash := sha256.Sum256(gotBytes)
	if gotHash != wantHash {
		t.Fatalf("SHA-256 mismatch: got %x, want %x", gotHash, wantHash)
	}
	partPath := filepath.Join(dlDir, fmt.Sprintf(".bddm-stream-%s.part", startResp.ID))
	if _, err := os.Stat(partPath); !os.IsNotExist(err) {
		t.Fatalf("expected .part file %s to be gone", partPath)
	}
	v, err := m.View(startResp.ID)
	if err != nil {
		t.Fatal(err)
	}
	if v.Status != StatusDone || v.Size != totalSize || v.Done != totalSize {
		t.Fatalf("job view = %+v, want Done with size=%d", v, totalSize)
	}
}

func TestBrowserStreamPendingAndCancelCleanup(t *testing.T) {
	cfgDir := t.TempDir()
	dlDir := filepath.Join(t.TempDir(), "DefaultDL")
	customDir := filepath.Join(t.TempDir(), "CustomVideos")
	m, err := NewManager(cfgDir, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Shutdown()

	set := m.Settings()
	set.DownloadDir = dlDir
	set.AskCaptured = true
	if _, err := m.SetSettings(set); err != nil {
		t.Fatal(err)
	}

	// Start with AskCaptured=true -> should be Pending.
	job, pending, err := m.StreamStart(StreamStartRequest{
		URL:      sampleTelegramWebKRaw,
		Name:     "class 5.mp4",
		Size:     1024,
		MimeType: "video/mp4",
	})
	if err != nil || !pending || job.Status != StatusPending {
		t.Fatalf("StreamStart got (pending=%v, status=%q, err=%v)", pending, job.Status, err)
	}

	// Later=true must be rejected cleanly.
	if _, err := m.StartPending(job.ID, "", customDir, true, "", false); err == nil {
		t.Fatal("expected error for later=true on browser stream")
	}

	// Confirm dialog Start with custom folder & name.
	started, err := m.StartPending(job.ID, "my_class.mp4", customDir, false, "", false)
	if err != nil || started.Status != StatusDownloading {
		t.Fatalf("StartPending got (status=%q, err=%v)", started.Status, err)
	}

	st, err := m.StreamState(job.ID)
	if err != nil || st.Status != "downloading" || st.Cancelled {
		t.Fatalf("StreamState = %+v, err=%v", st, err)
	}

	// Write one chunk, then Delete (cancel) from BDDM UI.
	if _, cancelled, err := m.StreamChunk(job.ID, 0, 1024, make([]byte, 256)); err != nil || cancelled {
		t.Fatalf("StreamChunk got (cancelled=%v, err=%v)", cancelled, err)
	}
	partPath := filepath.Join(customDir, fmt.Sprintf(".bddm-stream-%s.part", job.ID))
	if _, err := os.Stat(partPath); err != nil {
		t.Fatalf("expected .part file to exist before cancel: %v", err)
	}

	if err := m.Delete(job.ID, true); err != nil {
		t.Fatal(err)
	}
	// .part file must be cleaned up immediately.
	if _, err := os.Stat(partPath); !os.IsNotExist(err) {
		t.Fatalf("expected .part file to be removed after Delete")
	}
	// Next chunk upload must report cancelled=true.
	if _, cancelled, _ := m.StreamChunk(job.ID, 256, 1024, make([]byte, 256)); !cancelled {
		t.Fatal("expected StreamChunk after Delete to report cancelled=true")
	}
}
