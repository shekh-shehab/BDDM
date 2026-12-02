package main

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"bddm/phonerelay"
)

// pairedForLinks pairs a phonePairing with a fake phone and returns both.
func pairedForLinks(t *testing.T) (*fakeRelay, *httptest.Server, *phonePairing, *phonerelay.Client, string) {
	t.Helper()
	fr, srv := newFakeRelay()
	t.Cleanup(srv.Close)
	p, now := testPairing(t, srv.URL)
	ctx := context.Background()
	if _, err := p.Start(ctx); err != nil {
		t.Fatal(err)
	}
	phone, ch := phoneScan(t, p, "Pixel 8")
	*now = now.Add(3 * time.Second)
	if st := p.Status(ctx); st.State != pairPaired {
		t.Fatalf("%+v", st)
	}
	// Drop the hello-ack so the phone box holds only receipts from here on.
	msgs, _, _ := phone.Fetch(ctx, phonerelay.BoxPhone, 10)
	var ids []string
	for _, m := range msgs {
		ids = append(ids, m.ID)
	}
	_, _ = phone.Ack(ctx, phonerelay.BoxPhone, ids)
	return fr, srv, p, phone, ch
}

type linkRecorder struct {
	mu    sync.Mutex
	got   []phonerelay.Payload
	phone string
	retry bool
}

func (r *linkRecorder) handle(pl phonerelay.Payload, phone string) phoneLinkResult {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.got = append(r.got, pl)
	r.phone = phone
	return phoneLinkResult{Retry: r.retry}
}

func (r *linkRecorder) count() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.got)
}

func receipts(t *testing.T, phone *phonerelay.Client) []string {
	t.Helper()
	msgs, _, err := phone.Fetch(context.Background(), phonerelay.BoxPhone, 50)
	if err != nil {
		t.Fatal(err)
	}
	var refs, ids []string
	for _, m := range msgs {
		ids = append(ids, m.ID)
		pl, _ := phonerelay.ParsePayload(m.Plaintext)
		if pl.Type == typeDelivered {
			refs = append(refs, pl.Refs...)
		}
	}
	_, _ = phone.Ack(context.Background(), phonerelay.BoxPhone, ids)
	return refs
}

func TestPhoneLinkIsAddedAckedAndReceipted(t *testing.T) {
	fr, _, p, phone, ch := pairedForLinks(t)
	rec := &linkRecorder{}
	p.handle = rec.handle
	ctx := context.Background()

	link := phonerelay.NewLink("https://example.com/big.iso")
	link.Referer, link.Filename = "https://example.com/", "big.iso"
	if _, err := phone.PostPayload(ctx, phonerelay.BoxPC, link); err != nil {
		t.Fatal(err)
	}
	if _, err := p.pollOnce(ctx); err != nil {
		t.Fatal(err)
	}
	if rec.count() != 1 || rec.got[0].URL != "https://example.com/big.iso" || rec.got[0].Filename != "big.iso" || rec.phone != "Pixel 8" {
		t.Fatalf("handler got %+v from %q", rec.got, rec.phone)
	}
	if fr.count(ch, "pc") != 0 {
		t.Fatal("the link must be acked after it was added")
	}
	if refs := receipts(t, phone); len(refs) != 1 || refs[0] != link.ID {
		t.Fatalf("receipt refs %v", refs)
	}
	st := p.Status(ctx)
	if st.LinksReceived != 1 || st.LastLinkAt == 0 || st.LastCheck == 0 {
		t.Fatalf("%+v", st)
	}

	// The ack got lost and the relay delivers it again: added only once, but receipted again.
	if _, err := phone.PostPayload(ctx, phonerelay.BoxPC, link); err != nil {
		t.Fatal(err)
	}
	p.pollOnce(ctx)
	if rec.count() != 1 {
		t.Fatal("a re-delivered link must not start a second download")
	}
	if fr.count(ch, "pc") != 0 {
		t.Fatal("duplicate must be acked")
	}
	if refs := receipts(t, phone); len(refs) != 1 || refs[0] != link.ID {
		t.Fatalf("receipt for duplicate %v", refs)
	}

	// Dedupe survives a restart.
	p2 := newPhonePairing(strings.TrimSuffix(p.path, "phone-pairing.json"), p.relay, "DESK-PC")
	p2.handle = rec.handle
	phone.PostPayload(ctx, phonerelay.BoxPC, link)
	p2.pollOnce(ctx)
	if rec.count() != 1 {
		t.Fatal("dedupe must survive a restart")
	}
}

func TestPhoneLinkRetryStaysOnRelay(t *testing.T) {
	fr, _, p, phone, ch := pairedForLinks(t)
	rec := &linkRecorder{retry: true}
	p.handle = rec.handle
	ctx := context.Background()
	link := phonerelay.NewLink("https://example.com/a.zip")
	phone.PostPayload(ctx, phonerelay.BoxPC, link)
	p.pollOnce(ctx)
	if fr.count(ch, "pc") != 1 {
		t.Fatal("a passing problem must leave the link on the relay")
	}
	if len(receipts(t, phone)) != 0 {
		t.Fatal("no receipt before it was added")
	}
	rec.retry = false
	p.pollOnce(ctx)
	if rec.count() != 2 || fr.count(ch, "pc") != 0 {
		t.Fatalf("retried link: handled %d, left %d", rec.count(), fr.count(ch, "pc"))
	}
}

func TestPhoneUnknownAndGarbageAreAckedWhenPaired(t *testing.T) {
	fr, _, p, phone, ch := pairedForLinks(t)
	rec := &linkRecorder{}
	p.handle = rec.handle
	ctx := context.Background()
	phone.PostPayload(ctx, phonerelay.BoxPC, phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: "future-thing"})
	phone.Post(ctx, phonerelay.BoxPC, []byte("not json"), "")
	fr.mu.Lock()
	fr.boxes[ch+"/pc"] = append(fr.boxes[ch+"/pc"], fakeMsg{"zz", []byte("garbage")})
	fr.mu.Unlock()
	p.pollOnce(ctx)
	if fr.count(ch, "pc") != 0 || rec.count() != 0 {
		t.Fatalf("left %d, handled %d", fr.count(ch, "pc"), rec.count())
	}
}

func TestPhoneHelloAgainIsAnsweredAgain(t *testing.T) {
	_, _, p, phone, _ := pairedForLinks(t)
	ctx := context.Background()
	phone.PostPayload(ctx, phonerelay.BoxPC, phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: typeHello, From: "Pixel 8 Pro"})
	p.pollOnce(ctx)
	msgs, _, _ := phone.Fetch(ctx, phonerelay.BoxPhone, 10)
	if len(msgs) != 1 {
		t.Fatalf("want one hello-ack, got %d", len(msgs))
	}
	if pl, _ := phonerelay.ParsePayload(msgs[0].Plaintext); pl.Type != typeHelloAck {
		t.Fatal(pl.Type)
	}
	if st := p.Status(ctx); st.PhoneName != "Pixel 8 Pro" {
		t.Fatal(st.PhoneName)
	}
}

func TestPhoneSeenListIsCapped(t *testing.T) {
	p := &phonePairing{}
	for i := 0; i < maxSeenIDs+50; i++ {
		p.markSeenLocked(fmt.Sprint(i))
	}
	if len(p.f.Seen) != maxSeenIDs || p.seenLocked("0") || !p.seenLocked(fmt.Sprint(maxSeenIDs+49)) {
		t.Fatal("seen list must keep the newest ids")
	}
}

func TestPhoneRunLoopPicksUpLinks(t *testing.T) {
	_, _, p, phone, _ := pairedForLinks(t)
	rec := &linkRecorder{}
	p.handle = rec.handle
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	phone.PostPayload(ctx, phonerelay.BoxPC, phonerelay.NewLink("https://example.com/x.bin"))
	go func() { p.Run(ctx); close(done) }()
	deadline := time.Now().Add(5 * time.Second)
	for rec.count() == 0 && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	cancel()
	<-done
	if rec.count() != 1 {
		t.Fatal("Run should check the mailbox right away")
	}
}

func TestPhoneRunBacksOffOn429(t *testing.T) {
	var mu sync.Mutex
	hits := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		hits++
		mu.Unlock()
		w.Header().Set("Retry-After", "3600")
		w.WriteHeader(429)
		w.Write([]byte(`{"error":"rate_limited"}`))
	}))
	defer srv.Close()
	p, _ := testPairing(t, srv.URL)
	p.Start(context.Background())
	p.mu.Lock()
	p.f.State = pairPaired
	p.mu.Unlock()
	ctx, cancel := context.WithCancel(context.Background())
	go p.Run(ctx)
	time.Sleep(300 * time.Millisecond)
	p.wakeUp()
	time.Sleep(300 * time.Millisecond)
	cancel()
	mu.Lock()
	defer mu.Unlock()
	if hits > 2 { // the first try, and at most the explicit wake-up
		t.Fatalf("must honour Retry-After, got %d calls", hits)
	}
}

func TestPhoneURLAllowed(t *testing.T) {
	for _, ok := range []string{"https://example.com/a.zip", "http://x.example/v", "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"} {
		if !phoneURLAllowed(ok) {
			t.Fatal(ok)
		}
	}
	for _, bad := range []string{"", "file:///C:/Windows/win.ini", "javascript:alert(1)", "ftp://x.example/a", "https://", "C:\\x.torrent", "https://x.example/" + strings.Repeat("a", 9000)} {
		if phoneURLAllowed(bad) {
			t.Fatal(bad)
		}
	}
}

// End to end on the PC: a phone link becomes a real download through the paste path, with a notice.
func TestAddFromPhoneUsesPastePath(t *testing.T) {
	files := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Length", "5")
		if r.Method != http.MethodHead {
			w.Write([]byte("hello"))
		}
	}))
	defer files.Close()
	m, _ := newTestManager(t, 1)
	s := &server{m: m, port: "0"}
	_, seq := m.Events(-1)

	r := s.addFromPhone(phonerelay.Payload{V: 1, ID: "a", Type: "link", URL: files.URL + "/report.pdf"}, "Pixel 8")
	if r.Retry || r.Kind != "ok" || !strings.Contains(r.Title, "Pixel 8") {
		t.Fatalf("%+v", r)
	}
	found := false
	for _, j := range m.List() {
		if strings.Contains(j.URL, "/report.pdf") {
			found = true
		}
	}
	if !found {
		t.Fatal("the link was not added as a download")
	}
	ev, _ := m.Events(seq)
	if len(ev) == 0 || !strings.Contains(ev[len(ev)-1].Title, "from Pixel 8") {
		t.Fatalf("no notice shown: %+v", ev)
	}

	bad := s.addFromPhone(phonerelay.Payload{V: 1, ID: "b", Type: "link", URL: "file:///etc/passwd"}, "Pixel 8")
	if bad.Kind != "bad" || bad.Retry {
		t.Fatalf("%+v", bad)
	}
	if n := len(m.List()); n != 1 {
		t.Fatalf("a refused link must not be added, have %d jobs", n)
	}
}
