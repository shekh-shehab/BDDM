package main

// phonepair.go: item 62, pairing this PC with the BDDM Android app by QR code.
//
// The PC makes a random 32-byte pairing secret and shows it as a QR code
// (relay address + secret + this PC's name). The phone scans it, keeps the
// same secret, and sends one encrypted "hello" through the relay. When the PC
// opens that hello it knows the right phone is paired, and answers with an
// encrypted "hello-ack" so the phone can show that the PC confirmed too.
// Receiving links (item 63) and sending links (item 64) are NOT here.
//
// The secret is stored with Windows DPAPI (current user only) in
// phone-pairing.json inside the BDDM data folder. It is never logged, never
// returned by the local API and never written into settings.json.

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"bddm/phonerelay"

	qrcode "github.com/skip2/go-qrcode"
)

// defaultRelayURL is the user's own relay (item 61). BDDM_RELAY_URL overrides it (tests, self-hosting).
const defaultRelayURL = "https://bddm-relay.shekhshehab98.workers.dev"

const (
	pairNone    = "none"    // not paired, no QR made yet
	pairWaiting = "waiting" // QR is ready, no phone has confirmed yet
	pairPaired  = "paired"

	pairPollEvery = 2 * time.Second
	typeHello     = "hello"
	typeHelloAck  = "hello-ack"
)

// pairFile is what is saved on disk.
type pairFile struct {
	State      string `json:"state"`
	Secret     string `json:"secret"` // base64url of the protected secret
	Protection string `json:"protection"`
	Relay      string `json:"relay"`
	PhoneName  string `json:"phoneName,omitempty"`
	PairedAt   int64  `json:"pairedAt,omitempty"` // unix ms
	AckPending bool   `json:"ackPending,omitempty"`
}

// pairStatus is what the settings page may see. It never holds the secret.
type pairStatus struct {
	State     string `json:"state"`
	PCName    string `json:"pcName"`
	PhoneName string `json:"phoneName,omitempty"`
	PairedAt  int64  `json:"pairedAt,omitempty"`
	Relay     string `json:"relay"`
	Error     string `json:"error,omitempty"`
}

type phonePairing struct {
	mu       sync.Mutex
	path     string
	relay    string
	pcName   string
	f        pairFile
	lastPoll time.Time
	lastErr  string
	now      func() time.Time
	newClnt  func(base string, k phonerelay.Keys) *phonerelay.Client
}

func newPhonePairing(configDir, relay, pcName string) *phonePairing {
	p := &phonePairing{
		path:    filepath.Join(configDir, "phone-pairing.json"),
		relay:   strings.TrimRight(relay, "/"),
		pcName:  cleanDeviceName(pcName, "This PC"),
		now:     time.Now,
		newClnt: phonerelay.NewClient,
	}
	p.load()
	return p
}

// pcDisplayName is the PC name shown on the phone.
func pcDisplayName() string {
	n, _ := os.Hostname()
	return cleanDeviceName(n, "This PC")
}

func relayURLFromEnv() string {
	if u := strings.TrimSpace(os.Getenv("BDDM_RELAY_URL")); u != "" {
		return u
	}
	return defaultRelayURL
}

// cleanDeviceName drops control characters and caps the length.
func cleanDeviceName(s, fallback string) string {
	var b strings.Builder
	for _, r := range strings.TrimSpace(s) {
		if r < 0x20 || r == 0x7f {
			continue
		}
		b.WriteRune(r)
	}
	out := strings.TrimSpace(b.String())
	if rs := []rune(out); len(rs) > 40 {
		out = string(rs[:40])
	}
	if out == "" {
		return fallback
	}
	return out
}

func (p *phonePairing) load() {
	data, err := os.ReadFile(p.path)
	if err != nil {
		p.f = pairFile{State: pairNone}
		return
	}
	var f pairFile
	if json.Unmarshal(data, &f) != nil || (f.State != pairWaiting && f.State != pairPaired) || f.Secret == "" {
		p.f = pairFile{State: pairNone}
		return
	}
	if _, err := p.secretLocked(f); err != nil { // e.g. the file came from another Windows user
		log.Printf("phone pairing: saved pairing cannot be read, starting clean: %v", err)
		p.f = pairFile{State: pairNone}
		return
	}
	p.f = f
}

func (p *phonePairing) save() error {
	data, err := json.MarshalIndent(p.f, "", "  ")
	if err != nil {
		return err
	}
	tmp := p.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0600); err != nil {
		return err
	}
	return os.Rename(tmp, p.path)
}

func (p *phonePairing) secretLocked(f pairFile) ([]byte, error) {
	raw, err := base64.RawURLEncoding.DecodeString(f.Secret)
	if err != nil {
		return nil, err
	}
	s, err := unprotectSecret(raw, f.Protection)
	if err != nil {
		return nil, err
	}
	if len(s) != phonerelay.SecretSize {
		return nil, phonerelay.ErrBadSecret
	}
	return s, nil
}

func (p *phonePairing) clientLocked() (*phonerelay.Client, error) {
	s, err := p.secretLocked(p.f)
	if err != nil {
		return nil, err
	}
	k, err := phonerelay.DeriveKeys(s)
	if err != nil {
		return nil, err
	}
	return p.newClnt(p.f.Relay, k), nil
}

func (p *phonePairing) statusLocked() pairStatus {
	st := pairStatus{State: p.f.State, PCName: p.pcName, Relay: p.relay, Error: p.lastErr}
	if st.State == "" {
		st.State = pairNone
	}
	if p.f.State == pairPaired {
		st.PhoneName, st.PairedAt = p.f.PhoneName, p.f.PairedAt
	}
	return st
}

// Status returns the current state. While a QR is waiting for a phone it also
// looks in the relay (at most every 2 s), so the page learns about a new phone
// without any background work. After pairing it only retries a lost hello-ack.
func (p *phonePairing) Status(ctx context.Context) pairStatus {
	p.mu.Lock()
	defer p.mu.Unlock()
	if (p.f.State == pairWaiting || (p.f.State == pairPaired && p.f.AckPending)) &&
		p.now().Sub(p.lastPoll) >= pairPollEvery {
		p.lastPoll = p.now()
		p.pollLocked(ctx)
	}
	return p.statusLocked()
}

func (p *phonePairing) pollLocked(ctx context.Context) {
	c, err := p.clientLocked()
	if err != nil {
		p.lastErr = "Could not read the saved pairing."
		return
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if p.f.State == pairWaiting {
		msgs, _, err := c.Fetch(ctx, phonerelay.BoxPC, 50)
		if err != nil {
			p.lastErr = "Cannot reach the BDDM relay. Check the internet connection."
			return
		}
		p.lastErr = ""
		var ack []string
		for _, m := range msgs {
			if m.Err != nil { // cannot be opened with our key: drop it, never retry
				ack = append(ack, m.ID)
				continue
			}
			pl, err := phonerelay.ParsePayload(m.Plaintext)
			if err != nil || pl.V != 1 {
				ack = append(ack, m.ID)
				continue
			}
			if pl.Type != typeHello {
				continue // links belong to item 63; leave them waiting
			}
			ack = append(ack, m.ID)
			if p.f.State == pairWaiting {
				p.f.State = pairPaired
				p.f.PhoneName = cleanDeviceName(pl.From, "Android phone")
				p.f.PairedAt = p.now().UnixMilli()
				p.f.AckPending = true
				if err := p.save(); err != nil {
					log.Printf("phone pairing: could not save: %v", err)
				}
				log.Printf("phone pairing: paired with a phone")
			}
		}
		if len(ack) > 0 {
			if _, err := c.Ack(ctx, phonerelay.BoxPC, ack); err != nil {
				log.Printf("phone pairing: ack failed: %v", err)
			}
		}
	}
	if p.f.State == pairPaired && p.f.AckPending {
		pl := phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: typeHelloAck,
			SentAt: p.now().UnixMilli(), From: p.pcName}
		if _, err := c.PostPayload(ctx, phonerelay.BoxPhone, pl); err == nil {
			p.f.AckPending = false
			_ = p.save()
		}
	}
}

// Start makes a fresh pairing secret (the old pairing, if any, is wiped) and
// leaves the PC waiting for a phone to scan it.
func (p *phonePairing) Start(ctx context.Context) (pairStatus, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.revokeLocked(ctx)
	secret, err := phonerelay.NewSecret()
	if err != nil {
		return p.statusLocked(), err
	}
	raw, label, err := protectSecret(secret)
	if err != nil {
		return p.statusLocked(), fmt.Errorf("could not protect the pairing secret: %w", err)
	}
	p.f = pairFile{State: pairWaiting, Secret: base64.RawURLEncoding.EncodeToString(raw),
		Protection: label, Relay: p.relay}
	p.lastErr, p.lastPoll = "", time.Time{}
	if err := p.save(); err != nil {
		p.f = pairFile{State: pairNone}
		return p.statusLocked(), err
	}
	return p.statusLocked(), nil
}

// Unpair wipes the channel on the relay (best effort) and forgets the secret.
func (p *phonePairing) Unpair(ctx context.Context) pairStatus {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.revokeLocked(ctx)
	p.f = pairFile{State: pairNone}
	p.lastErr = ""
	_ = os.Remove(p.path)
	return p.statusLocked()
}

func (p *phonePairing) revokeLocked(ctx context.Context) {
	if p.f.State != pairWaiting && p.f.State != pairPaired {
		return
	}
	c, err := p.clientLocked()
	if err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	if err := c.Unpair(ctx); err != nil {
		log.Printf("phone pairing: could not wipe the old relay channel (it expires on its own): %v", err)
	}
}

// pairQRText builds the text inside the QR code:
// bddm-pair:1?r=<relay URL>&k=<secret>&n=<PC name>
func pairQRText(relay string, secret []byte, pcName string) string {
	q := url.Values{}
	q.Set("r", relay)
	q.Set("k", phonerelay.EncodeSecret(secret))
	q.Set("n", pcName)
	return "bddm-pair:1?" + q.Encode()
}

var errNotWaiting = errors.New("make a new QR code first")

// QRPNG returns the QR code image. Only while waiting for a phone: once a
// phone is paired the secret is never shown again.
func (p *phonePairing) QRPNG() ([]byte, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.f.State != pairWaiting {
		return nil, errNotWaiting
	}
	s, err := p.secretLocked(p.f)
	if err != nil {
		return nil, err
	}
	return qrcode.Encode(pairQRText(p.f.Relay, s, p.pcName), qrcode.Medium, 360)
}
