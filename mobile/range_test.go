package mobile

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func rangePayload(n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte((i * 31) ^ (i >> 9))
	}
	return b
}

func runToDone(t *testing.T, url string) (JobView, []byte) {
	t.Helper()
	dir := t.TempDir()
	e, err := New(filepath.Join(dir, "cfg"), filepath.Join(dir, "dl"))
	if err != nil {
		t.Fatal(err)
	}
	defer e.Close()
	id, err := e.Add(url, "", "")
	if err != nil {
		t.Fatal(err)
	}
	v := waitStatus(t, e, id, "end", 20*time.Second)
	if v.Status != StatusDone {
		t.Fatalf("status=%s err=%s", v.Status, v.Error)
	}
	path, err := e.FilePath(id)
	if err != nil {
		t.Fatal(err)
	}
	got, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return v, got
}

// Item 141: a Range-capable server gets several parallel connections and the
// file is byte-identical.
func TestParallelRangeConnections(t *testing.T) {
	payload := rangePayload(4_000_000)
	var inFlight, maxInFlight, ranged atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if rg := r.Header.Get("Range"); rg != "" && rg != "bytes=0-0" {
			ranged.Add(1)
			n := inFlight.Add(1)
			defer inFlight.Add(-1)
			for {
				m := maxInFlight.Load()
				if n <= m || maxInFlight.CompareAndSwap(m, n) {
					break
				}
			}
			time.Sleep(150 * time.Millisecond) // let the parts overlap
		}
		w.Header().Set("Accept-Ranges", "bytes")
		http.ServeContent(w, r, "par.bin", time.Unix(0, 0), strings.NewReader(string(payload)))
	}))
	defer srv.Close()
	v, got := runToDone(t, srv.URL+"/par.bin")
	if string(got) != string(payload) {
		t.Fatalf("contents differ (%d vs %d bytes)", len(got), len(payload))
	}
	if v.Size != int64(len(payload)) {
		t.Fatalf("size=%d", v.Size)
	}
	if ranged.Load() < 2 || maxInFlight.Load() < 2 {
		t.Fatalf("expected parallel ranged requests, got ranged=%d maxInFlight=%d", ranged.Load(), maxInFlight.Load())
	}
}

// Item 141: the probe looks Range-capable but the server then ignores Range
// on the real requests (HTTP 200 with the whole file). The engine must fall
// back to one connection and not corrupt the file.
func TestRangeIgnoredFallsBackToSingle(t *testing.T) {
	payload := rangePayload(3_000_000)
	var fullAnswers atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Range") == "bytes=0-0" {
			w.Header().Set("Content-Range", "bytes 0-0/"+strconv.Itoa(len(payload)))
			w.Header().Set("Content-Length", "1")
			w.WriteHeader(http.StatusPartialContent)
			_, _ = w.Write(payload[:1])
			return
		}
		fullAnswers.Add(1)
		w.Header().Set("Content-Length", strconv.Itoa(len(payload)))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(payload)
	}))
	defer srv.Close()
	v, got := runToDone(t, srv.URL+"/liar.bin")
	if string(got) != string(payload) {
		t.Fatalf("file corrupted: %d bytes, want %d", len(got), len(payload))
	}
	if v.Done != int64(len(payload)) {
		t.Fatalf("done=%d", v.Done)
	}
	if fullAnswers.Load() < 1 {
		t.Fatal("server was never asked for the file")
	}
}

// Item 141: no Range support at all -> one connection, correct file.
func TestNoRangeSupportSingleConnection(t *testing.T) {
	payload := rangePayload(2_500_000)
	var mu sync.Mutex
	var ranges []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		ranges = append(ranges, r.Header.Get("Range"))
		mu.Unlock()
		w.Header().Set("Content-Length", strconv.Itoa(len(payload)))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(payload)
	}))
	defer srv.Close()
	_, got := runToDone(t, srv.URL+"/plain.bin")
	if string(got) != string(payload) {
		t.Fatalf("contents differ (%d bytes)", len(got))
	}
	mu.Lock()
	defer mu.Unlock()
	whole := "bytes=0-" + strconv.Itoa(len(payload)-1)
	n := 0
	for _, rg := range ranges {
		if rg == "bytes=0-0" {
			continue
		}
		n++
		if rg != "" && rg != whole {
			t.Fatalf("unexpected ranged part request %q (requests: %v)", rg, ranges)
		}
	}
	if n != 1 {
		t.Fatalf("expected one download connection, got %d (%v)", n, ranges)
	}
}

func TestWholeFileOK(t *testing.T) {
	cases := []struct {
		from, to, size int64
		want           bool
	}{
		{0, 99, 100, true},
		{0, -1, 0, true},
		{0, 49, 100, false},
		{50, 99, 100, false},
		{10, -1, 0, false},
	}
	for _, c := range cases {
		if got := wholeFileOK(c.from, c.to, c.size); got != c.want {
			t.Errorf("wholeFileOK(%d,%d,%d)=%v want %v", c.from, c.to, c.size, got, c.want)
		}
	}
}
