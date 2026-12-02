package phonerelay

// Integration tests against a running relay. They are skipped unless
// BDDM_RELAY_URL is set; relay/test.sh starts `wrangler dev` (local
// workerd/miniflare, no Cloudflare account) and sets it.

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"
)

func relayURL(t *testing.T) string {
	u := os.Getenv("BDDM_RELAY_URL")
	if u == "" {
		t.Skip("BDDM_RELAY_URL not set (run relay/test.sh)")
	}
	return u
}

func freshPair(t *testing.T) (phone, pc *Client) {
	t.Helper()
	s, err := NewSecret()
	if err != nil {
		t.Fatal(err)
	}
	k, _ := DeriveKeys(s)
	u := relayURL(t)
	return NewClient(u, k), NewClient(u, k)
}

func apiStatus(err error) int {
	var e *APIError
	if errors.As(err, &e) {
		return e.Status
	}
	return 0
}

func TestRelayEncryptPostFetchDecryptAck(t *testing.T) {
	phone, pc := freshPair(t)
	ctx := context.Background()

	p := NewLink("https://example.com/big.iso")
	p.From = "Test phone"
	r, err := phone.PostPayload(ctx, BoxPC, p)
	if err != nil {
		t.Fatal(err)
	}
	if r.ID == "" || r.ExpiresAt <= time.Now().UnixMilli() {
		t.Fatalf("bad post result %+v", r)
	}
	// Retry with the same id (phone lost the reply): still one copy.
	r2, err := phone.PostPayload(ctx, BoxPC, p)
	if err != nil || !r2.Duplicate || r2.ID != r.ID {
		t.Fatalf("idempotent retry: %v %+v", err, r2)
	}

	msgs, more, err := pc.Fetch(ctx, BoxPC, 10)
	if err != nil || more || len(msgs) != 1 {
		t.Fatalf("fetch: %v more=%v n=%d", err, more, len(msgs))
	}
	if msgs[0].Err != nil {
		t.Fatal(msgs[0].Err)
	}
	got, err := ParsePayload(msgs[0].Plaintext)
	if err != nil || got.URL != p.URL || got.ID != p.ID || got.From != "Test phone" {
		t.Fatalf("decrypted %+v %v", got, err)
	}

	// Not acked yet: still there on the next poll.
	again, _, _ := pc.Fetch(ctx, BoxPC, 10)
	if len(again) != 1 {
		t.Fatalf("message vanished before ack: %d", len(again))
	}
	n, err := pc.Ack(ctx, BoxPC, []string{msgs[0].ID})
	if err != nil || n != 1 {
		t.Fatalf("ack: %v %d", err, n)
	}
	after, _, _ := pc.Fetch(ctx, BoxPC, 10)
	if len(after) != 0 {
		t.Fatalf("message still there after ack: %d", len(after))
	}
	// Acking again is harmless.
	if n, err := pc.Ack(ctx, BoxPC, []string{msgs[0].ID}); err != nil || n != 0 {
		t.Fatalf("re-ack: %v %d", err, n)
	}
}

func TestRelayOfflineQueueOrderAndPaging(t *testing.T) {
	phone, pc := freshPair(t)
	ctx := context.Background()
	for i := 0; i < 7; i++ {
		if _, err := phone.Post(ctx, BoxPC, []byte(fmt.Sprintf("link %d", i)), ""); err != nil {
			t.Fatal(err)
		}
	}
	st, err := phone.Status(ctx)
	if err != nil || st.PC.Queued != 7 || st.PC.Online {
		t.Fatalf("status before PC opens: %v %+v", err, st)
	}
	var seen []string
	for {
		msgs, more, err := pc.Fetch(ctx, BoxPC, 3)
		if err != nil {
			t.Fatal(err)
		}
		var ids []string
		for _, m := range msgs {
			seen = append(seen, string(m.Plaintext))
			ids = append(ids, m.ID)
		}
		if _, err := pc.Ack(ctx, BoxPC, ids); err != nil {
			t.Fatal(err)
		}
		if !more {
			break
		}
	}
	if strings.Join(seen, ",") != "link 0,link 1,link 2,link 3,link 4,link 5,link 6" {
		t.Fatalf("order: %v", seen)
	}
	st, _ = phone.Status(ctx)
	if !st.PC.Online || st.PC.LastSeen == nil || st.PC.Queued != 0 || st.Phone.Online {
		t.Fatalf("status after PC polled: %+v", st)
	}
}

func TestRelayMailboxesAreSeparate(t *testing.T) {
	phone, pc := freshPair(t)
	ctx := context.Background()
	if _, err := pc.Post(ctx, BoxPhone, []byte("to phone"), ""); err != nil {
		t.Fatal(err)
	}
	if msgs, _, _ := pc.Fetch(ctx, BoxPC, 10); len(msgs) != 0 {
		t.Fatal("phone message leaked into pc box")
	}
	msgs, _, err := phone.Fetch(ctx, BoxPhone, 10)
	if err != nil || len(msgs) != 1 || string(msgs[0].Plaintext) != "to phone" {
		t.Fatalf("%v %+v", err, msgs)
	}
	// An id from the phone box can't delete from the pc box.
	if n, _ := pc.Ack(ctx, BoxPC, []string{msgs[0].ID}); n != 0 {
		t.Fatal("cross-box ack deleted something")
	}
}

func TestRelayStrangersLockedOut(t *testing.T) {
	phone, _ := freshPair(t)
	ctx := context.Background()
	if _, err := phone.Post(ctx, BoxPC, []byte("secret link"), ""); err != nil {
		t.Fatal(err)
	}
	// Someone who learned the channel id but not the pairing secret.
	other, _ := NewSecret()
	ok, _ := DeriveKeys(other)
	stranger := NewClient(phone.BaseURL, Keys{Channel: phone.Keys.Channel, Token: ok.Token, Enc: ok.Enc})
	if _, _, err := stranger.Fetch(ctx, BoxPC, 10); apiStatus(err) != 401 {
		t.Fatalf("stranger fetch: %v", err)
	}
	if _, err := stranger.Post(ctx, BoxPC, []byte("spam"), ""); apiStatus(err) != 401 {
		t.Fatalf("stranger post: %v", err)
	}
	if _, err := stranger.Ack(ctx, BoxPC, []string{"1"}); apiStatus(err) != 401 {
		t.Fatalf("stranger ack: %v", err)
	}
	if err := stranger.Unpair(ctx); apiStatus(err) != 401 {
		t.Fatalf("stranger unpair: %v", err)
	}
	// No token at all, malformed channel.
	resp, err := http.Get(phone.BaseURL + "/v1/" + phone.Keys.Channel + "/pc/msgs")
	if err != nil || resp.StatusCode != 401 {
		t.Fatalf("no token: %v %v", err, resp)
	}
	resp.Body.Close()
	resp, _ = http.Get(phone.BaseURL + "/v1/not-a-channel/status")
	if resp.StatusCode != 404 {
		t.Fatalf("bad channel: %d", resp.StatusCode)
	}
	resp.Body.Close()
	// The real pair still works; the relay only ever held ciphertext.
	msgs, _, err := phone.Fetch(ctx, BoxPC, 10)
	if err != nil || len(msgs) != 1 || string(msgs[0].Plaintext) != "secret link" {
		t.Fatalf("%v %+v", err, msgs)
	}
	// Too many wrong tokens: the channel throttles strangers (429).
	got429 := false
	for i := 0; i < 25 && !got429; i++ {
		_, _, err := stranger.Fetch(ctx, BoxPC, 1)
		got429 = apiStatus(err) == 429
	}
	if !got429 {
		t.Fatal("no throttling after repeated wrong tokens")
	}
}

func TestRelayRejectsBadInput(t *testing.T) {
	phone, _ := freshPair(t)
	ctx := context.Background()
	big := bytes.Repeat([]byte("x"), 70*1024)
	if _, err := phone.Post(ctx, BoxPC, big, ""); apiStatus(err) != 413 {
		t.Fatalf("oversize: %v", err)
	}
	// Plaintext (not an envelope) is refused.
	err := phone.do(ctx, http.MethodPost, "/pc/msgs", []byte("https://plain.example/not-encrypted"), nil, nil)
	if apiStatus(err) != 400 {
		t.Fatalf("plaintext body: %v", err)
	}
	if _, err := phone.Post(ctx, BoxPC, []byte("x"), "bad id with spaces"); apiStatus(err) != 400 {
		t.Fatalf("bad msg id: %v", err)
	}
	err = phone.do(ctx, http.MethodGet, "/laptop/msgs", nil, nil, nil)
	if apiStatus(err) != 404 {
		t.Fatalf("bad box: %v", err)
	}
}

func TestRelayUnpairWipes(t *testing.T) {
	phone, pc := freshPair(t)
	ctx := context.Background()
	if _, err := phone.Post(ctx, BoxPC, []byte("x"), ""); err != nil {
		t.Fatal(err)
	}
	if err := pc.Unpair(ctx); err != nil {
		t.Fatal(err)
	}
	st, err := phone.Status(ctx)
	if err != nil || st.PC.Queued != 0 || st.PC.LastSeen != nil {
		t.Fatalf("after unpair: %v %+v", err, st)
	}
}

// Needs the relay started with a short MSG_TTL_SECONDS (relay/test.sh uses 3).
func TestRelayMessagesExpire(t *testing.T) {
	if os.Getenv("BDDM_RELAY_SHORT_TTL") == "" {
		t.Skip("relay not started with a short TTL")
	}
	phone, pc := freshPair(t)
	ctx := context.Background()
	if _, err := phone.Post(ctx, BoxPC, []byte("old"), ""); err != nil {
		t.Fatal(err)
	}
	time.Sleep(4500 * time.Millisecond)
	msgs, _, err := pc.Fetch(ctx, BoxPC, 10)
	if err != nil || len(msgs) != 0 {
		t.Fatalf("expired message delivered: %v %d", err, len(msgs))
	}
	st, _ := phone.Status(ctx)
	if st.PC.Queued != 0 {
		t.Fatalf("expired message counted: %+v", st)
	}
}
