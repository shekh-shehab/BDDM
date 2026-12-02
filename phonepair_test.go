package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"bddm/phonerelay"
)

// fakeRelay is a tiny in-memory copy of the relay's mailbox API (enough for pairing).
type fakeRelay struct {
	mu       sync.Mutex
	boxes    map[string][]fakeMsg // "channel/box"
	next     int
	deleted  []string
	failPost bool
	down     bool
}
type fakeMsg struct {
	id   string
	body []byte
}

func newFakeRelay() (*fakeRelay, *httptest.Server) {
	f := &fakeRelay{boxes: map[string][]fakeMsg{}}
	return f, httptest.NewServer(f)
}

func (f *fakeRelay) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.down {
		http.Error(w, `{"error":"down"}`, 503)
		return
	}
	parts := strings.Split(strings.Trim(r.URL.Path, "/"), "/") // v1 ch box msgs
	if len(parts) < 2 || !strings.HasPrefix(r.Header.Get("Authorization"), "Bearer ") {
		http.Error(w, `{"error":"unauthorized"}`, 401)
		return
	}
	ch := parts[1]
	j := func(v any) { _ = json.NewEncoder(w).Encode(v) }
	switch {
	case r.Method == "DELETE" && len(parts) == 2:
		f.deleted = append(f.deleted, ch)
		for k := range f.boxes {
			if strings.HasPrefix(k, ch+"/") {
				delete(f.boxes, k)
			}
		}
		j(map[string]any{"ok": true})
	case r.Method == "POST" && len(parts) == 4 && parts[3] == "msgs":
		if f.failPost && parts[2] == "phone" {
			http.Error(w, `{"error":"x"}`, 500)
			return
		}
		b, _ := io.ReadAll(r.Body)
		f.next++
		id := strconv.Itoa(f.next)
		f.boxes[ch+"/"+parts[2]] = append(f.boxes[ch+"/"+parts[2]], fakeMsg{id, b})
		w.WriteHeader(201)
		j(map[string]any{"id": id, "expiresAt": 1})
	case r.Method == "GET" && len(parts) == 4 && parts[3] == "msgs":
		var ms []map[string]any
		for _, m := range f.boxes[ch+"/"+parts[2]] {
			ms = append(ms, map[string]any{"id": m.id, "createdAt": 1, "expiresAt": 2, "body": base64.RawURLEncoding.EncodeToString(m.body)})
		}
		j(map[string]any{"messages": ms, "more": false})
	case r.Method == "POST" && len(parts) == 4 && parts[3] == "ack":
		var in struct{ IDs []string }
		_ = json.NewDecoder(r.Body).Decode(&in)
		key := ch + "/" + parts[2]
		var keep []fakeMsg
		for _, m := range f.boxes[key] {
			drop := false
			for _, id := range in.IDs {
				if id == m.id {
					drop = true
				}
			}
			if !drop {
				keep = append(keep, m)
			}
		}
		f.boxes[key] = keep
		j(map[string]any{"deleted": 1})
	default:
		http.NotFound(w, r)
	}
}

func (f *fakeRelay) count(ch, box string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.boxes[ch+"/"+box])
}

func testPairing(t *testing.T, relay string) (*phonePairing, *time.Time) {
	t.Helper()
	p := newPhonePairing(t.TempDir(), relay, "DESK-PC")
	now := time.Unix(1_800_000_000, 0)
	p.now = func() time.Time { return now }
	return p, &now
}

// phoneScan plays the phone: read the QR text, derive keys, send hello.
func phoneScan(t *testing.T, p *phonePairing, from string) (*phonerelay.Client, string) {
	t.Helper()
	p.mu.Lock()
	secret, err := p.secretLocked(p.f)
	relay := p.f.Relay
	p.mu.Unlock()
	if err != nil {
		t.Fatal(err)
	}
	k, _ := phonerelay.DeriveKeys(secret)
	c := phonerelay.NewClient(relay, k)
	pl := phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: typeHello, SentAt: 1, From: from}
	if _, err := c.PostPayload(context.Background(), phonerelay.BoxPC, pl); err != nil {
		t.Fatal(err)
	}
	return c, k.Channel
}

func TestPairQRTextRoundTrip(t *testing.T) {
	secret := bytes.Repeat([]byte{7}, 32)
	txt := pairQRText("https://bddm-relay.example.workers.dev", secret, "Sheikh's PC & more")
	if !strings.HasPrefix(txt, "bddm-pair:1?") {
		t.Fatal(txt)
	}
	q, err := url.ParseQuery(strings.TrimPrefix(txt, "bddm-pair:1?"))
	if err != nil {
		t.Fatal(err)
	}
	if q.Get("r") != "https://bddm-relay.example.workers.dev" || q.Get("n") != "Sheikh's PC & more" {
		t.Fatal(q)
	}
	got, err := phonerelay.DecodeSecret(q.Get("k"))
	if err != nil || !bytes.Equal(got, secret) {
		t.Fatal("secret did not survive the QR text")
	}
	if len(q.Get("k")) != 43 {
		t.Fatalf("secret text should be 43 chars, got %d", len(q.Get("k")))
	}
}

func TestPairFullFlow(t *testing.T) {
	fr, srv := newFakeRelay()
	defer srv.Close()
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()

	if st := p.Status(ctx); st.State != pairNone || st.PCName != "DESK-PC" {
		t.Fatalf("fresh state: %+v", st)
	}
	if _, err := p.QRPNG(); err == nil {
		t.Fatal("no QR before Start")
	}
	st, err := p.Start(ctx)
	if err != nil || st.State != pairWaiting {
		t.Fatalf("start: %+v %v", st, err)
	}
	png, err := p.QRPNG()
	if err != nil || len(png) < 100 || string(png[1:4]) != "PNG" {
		t.Fatalf("QR is not a PNG: %v", err)
	}

	// Nothing scanned yet.
	*now = now.Add(3 * time.Second)
	if st := p.Status(ctx); st.State != pairWaiting {
		t.Fatalf("still waiting: %+v", st)
	}

	phone, ch := phoneScan(t, p, "Pixel 8")
	// A link sent early must be left alone (that is item 63).
	link := phonerelay.NewLink("https://example.com/a.zip")
	if _, err := phone.PostPayload(ctx, phonerelay.BoxPC, link); err != nil {
		t.Fatal(err)
	}
	*now = now.Add(3 * time.Second)
	st = p.Status(ctx)
	if st.State != pairPaired || st.PhoneName != "Pixel 8" || st.PairedAt == 0 {
		t.Fatalf("after hello: %+v", st)
	}
	if fr.count(ch, "pc") != 1 {
		t.Fatalf("hello should be acked and the link kept, pc box has %d", fr.count(ch, "pc"))
	}
	// The phone got a confirmation it can read.
	msgs, _, err := phone.Fetch(ctx, phonerelay.BoxPhone, 10)
	if err != nil || len(msgs) != 1 || msgs[0].Err != nil {
		t.Fatalf("phone box: %v %+v", err, msgs)
	}
	pl, _ := phonerelay.ParsePayload(msgs[0].Plaintext)
	if pl.Type != typeHelloAck || pl.From != "DESK-PC" {
		t.Fatalf("ack payload: %+v", pl)
	}
	// Once paired the QR is gone.
	if _, err := p.QRPNG(); err == nil {
		t.Fatal("QR must not be shown once paired")
	}

	// Survives a restart.
	p2 := newPhonePairing(strings.TrimSuffix(p.path, "phone-pairing.json"), srv.URL, "DESK-PC")
	if st := p2.Status(ctx); st.State != pairPaired || st.PhoneName != "Pixel 8" {
		t.Fatalf("after restart: %+v", st)
	}

	// Unpair wipes the relay channel and the file.
	if st := p.Unpair(ctx); st.State != pairNone {
		t.Fatalf("unpair: %+v", st)
	}
	if len(fr.deleted) != 1 || fr.deleted[0] != ch {
		t.Fatalf("relay channel not wiped: %v", fr.deleted)
	}
	if _, err := os.Stat(p.path); !os.IsNotExist(err) {
		t.Fatal("pairing file should be gone")
	}
}

func TestPairNewQRReplacesSecret(t *testing.T) {
	fr, srv := newFakeRelay()
	defer srv.Close()
	p, _ := testPairing(t, srv.URL)
	ctx := context.Background()
	p.Start(ctx)
	_, ch1 := phoneScan(t, p, "Old")
	p.Start(ctx)
	_, ch2 := phoneScan(t, p, "New")
	if ch1 == ch2 {
		t.Fatal("a new QR code must use a new secret")
	}
	if len(fr.deleted) != 1 || fr.deleted[0] != ch1 {
		t.Fatalf("old channel should be wiped: %v", fr.deleted)
	}
}

func TestPairDropsGarbageAndForeignMessages(t *testing.T) {
	fr, srv := newFakeRelay()
	defer srv.Close()
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()
	p.Start(ctx)
	_, ch := phoneScan(t, p, "x")
	fr.mu.Lock()
	fr.boxes[ch+"/pc"] = append([]fakeMsg{{"g1", []byte("not an envelope")}}, fr.boxes[ch+"/pc"]...)
	fr.mu.Unlock()
	*now = now.Add(3 * time.Second)
	if st := p.Status(ctx); st.State != pairPaired {
		t.Fatalf("%+v", st)
	}
	if fr.count(ch, "pc") != 0 {
		t.Fatal("garbage and hello should both be acked")
	}
}

func TestPairLostAckIsRetried(t *testing.T) {
	fr, srv := newFakeRelay()
	defer srv.Close()
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()
	p.Start(ctx)
	phone, ch := phoneScan(t, p, "Pixel")
	fr.mu.Lock()
	fr.failPost = true
	fr.mu.Unlock()
	*now = now.Add(3 * time.Second)
	if st := p.Status(ctx); st.State != pairPaired {
		t.Fatalf("%+v", st)
	}
	if fr.count(ch, "phone") != 0 {
		t.Fatal("ack should have failed")
	}
	fr.mu.Lock()
	fr.failPost = false
	fr.mu.Unlock()
	*now = now.Add(3 * time.Second)
	p.Status(ctx)
	msgs, _, _ := phone.Fetch(ctx, phonerelay.BoxPhone, 10)
	if len(msgs) != 1 {
		t.Fatalf("ack not retried: %d", len(msgs))
	}
	// And not sent a third time.
	*now = now.Add(3 * time.Second)
	p.Status(ctx)
	if fr.count(ch, "phone") != 1 {
		t.Fatal("ack must be sent once")
	}
}

func TestPairRelayDownReportsError(t *testing.T) {
	fr, srv := newFakeRelay()
	defer srv.Close()
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()
	p.Start(ctx)
	fr.mu.Lock()
	fr.down = true
	fr.mu.Unlock()
	*now = now.Add(3 * time.Second)
	st := p.Status(ctx)
	if st.State != pairWaiting || st.Error == "" {
		t.Fatalf("%+v", st)
	}
	fr.mu.Lock()
	fr.down = false
	fr.mu.Unlock()
	*now = now.Add(3 * time.Second)
	if st := p.Status(ctx); st.Error != "" {
		t.Fatalf("error should clear: %+v", st)
	}
}

func TestPairPollIsRateLimited(t *testing.T) {
	var hits int
	var mu sync.Mutex
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		hits++
		mu.Unlock()
		_, _ = w.Write([]byte(`{"messages":[],"more":false}`))
	}))
	defer srv.Close()
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()
	p.Start(ctx)
	*now = now.Add(3 * time.Second)
	for i := 0; i < 5; i++ {
		p.Status(ctx)
	}
	mu.Lock()
	defer mu.Unlock()
	if hits != 1 {
		t.Fatalf("5 quick status calls should poll once, polled %d", hits)
	}
}

func TestPairSecretNotInStatusOrSettings(t *testing.T) {
	_, srv := newFakeRelay()
	defer srv.Close()
	p, _ := testPairing(t, srv.URL)
	p.Start(context.Background())
	p.mu.Lock()
	secret, _ := p.secretLocked(p.f)
	p.mu.Unlock()
	enc := phonerelay.EncodeSecret(secret)
	b, _ := json.Marshal(p.Status(context.Background()))
	if strings.Contains(string(b), enc) {
		t.Fatal("status leaks the secret")
	}
	if info, err := os.Stat(p.path); err != nil || info.Mode().Perm()&0o077 != 0 && os.PathSeparator == '/' {
		t.Fatalf("pairing file must be private: %v %v", info, err)
	}
}

func TestPairBrokenFileStartsClean(t *testing.T) {
	dir := t.TempDir()
	_ = os.WriteFile(dir+"/phone-pairing.json", []byte(`{"state":"paired","secret":"!!!","protection":"plain"}`), 0600)
	p := newPhonePairing(dir, "https://x.example", "PC")
	if st := p.Status(context.Background()); st.State != pairNone {
		t.Fatalf("%+v", st)
	}
}

func TestCleanDeviceName(t *testing.T) {
	if cleanDeviceName("  Pixel\n8\x00 ", "x") != "Pixel8" {
		t.Fatal(cleanDeviceName("  Pixel\n8\x00 ", "x"))
	}
	if cleanDeviceName("", "Fallback") != "Fallback" {
		t.Fatal("fallback")
	}
	if n := len([]rune(cleanDeviceName(strings.Repeat("ab", 50), "x"))); n != 40 {
		t.Fatal(n)
	}
}

// The settings page talks to these local endpoints; none may return the secret as text.
func TestPhoneAPIEndpoints(t *testing.T) {
	_, relay := newFakeRelay()
	defer relay.Close()
	t.Setenv("BDDM_RELAY_URL", relay.URL)
	m, _ := newTestManager(t, 1)
	srv := httptest.NewServer(newServer(m, "0", func() {}, nil))
	defer srv.Close()

	call := func(method, path string) (int, map[string]any) {
		var body io.Reader
		if method == "POST" {
			body = strings.NewReader("{}")
		}
		req, _ := http.NewRequest(method, srv.URL+path, body)
		if method == "POST" {
			req.Header.Set("Content-Type", "application/json")
		}
		r, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer r.Body.Close()
		var out map[string]any
		_ = json.NewDecoder(r.Body).Decode(&out)
		return r.StatusCode, out
	}
	if _, st := call("GET", "/api/phone"); st["state"] != "none" {
		t.Fatalf("%v", st)
	}
	if code, out := call("POST", "/api/phone/qr"); code != 400 {
		t.Fatalf("qr before start must fail: %d %v", code, out)
	}
	if _, st := call("POST", "/api/phone/start"); st["state"] != "waiting" || st["relay"] != relay.URL {
		t.Fatalf("%v", st)
	}
	code, qr := call("POST", "/api/phone/qr")
	if s, _ := qr["png"].(string); code != 200 || !strings.HasPrefix(s, "data:image/png;base64,") {
		t.Fatalf("qr: %d", code)
	}
	if _, st := call("POST", "/api/phone/unpair"); st["state"] != "none" {
		t.Fatalf("%v", st)
	}
}
