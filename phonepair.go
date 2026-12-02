package main

// phonepair.go: item 62, pairing this PC with the BDDM Android app by QR code.
//
// The PC makes a random 32-byte pairing secret and shows it as a QR code
// (relay address + secret + this PC's name). The phone scans it, keeps the
// same secret, and sends one encrypted "hello" through the relay. When the PC
// opens that hello it knows the right phone is paired, and answers with an
// encrypted "hello-ack" so the phone can show that the PC confirmed too.
// Item 63: Run keeps checking the PC's mailbox while BDDM is open and adds
// the phone's links like pasted links (see server.addFromPhone).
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

	pairPollEvery  = 2 * time.Second
	phonePollEvery = 30 * time.Second // spec: every 30 s while BDDM is open
	maxSeenIDs     = 500
	typeHello      = "hello"
	typeHelloAck   = "hello-ack"
	typeLink       = "link"
	typeDelivered  = "delivered"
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
	// Item 63: ids of links already added (a message delivered twice is added once).
	Seen          []string `json:"seen,omitempty"`
	LinksReceived int      `json:"linksReceived,omitempty"`
	LastLinkAt    int64    `json:"lastLinkAt,omitempty"`
}

// pairStatus is what the settings page may see. It never holds the secret.
type pairStatus struct {
	State     string `json:"state"`
	PCName    string `json:"pcName"`
	PhoneName string `json:"phoneName,omitempty"`
	PairedAt  int64  `json:"pairedAt,omitempty"`
	Relay     string `json:"relay"`
	Error     string `json:"error,omitempty"`
	// Item 63
	LinksReceived int   `json:"linksReceived,omitempty"`
	LastLinkAt    int64 `json:"lastLinkAt,omitempty"`
	LastCheck     int64 `json:"lastCheck,omitempty"` // last good look in the mailbox (unix ms)
}

type phonePairing struct {
	mu        sync.Mutex
	path      string
	relay     string
	pcName    string
	f         pairFile
	lastPoll  time.Time
	lastCheck time.Time
	lastErr   string
	gen       int        // bumped by Start/Unpair so a poll in flight cannot undo them
	pollMu    sync.Mutex // one mailbox check at a time
	wake      chan struct{}
	handle    phoneLinkHandler
	now       func() time.Time
	newClnt   func(base string, k phonerelay.Keys) *phonerelay.Client
}

func newPhonePairing(configDir, relay, pcName string) *phonePairing {
	p := &phonePairing{
		path:    filepath.Join(configDir, "phone-pairing.json"),
		relay:   strings.TrimRight(relay, "/"),
		pcName:  cleanDeviceName(pcName, "This PC"),
		now:     time.Now,
		newClnt: phonerelay.NewClient,
		wake:    make(chan struct{}, 1),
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
		st.LinksReceived, st.LastLinkAt = p.f.LinksReceived, p.f.LastLinkAt
		if !p.lastCheck.IsZero() {
			st.LastCheck = p.lastCheck.UnixMilli()
		}
	}
	return st
}

// phoneLinkResult is what happened to one link from the phone.
type phoneLinkResult struct {
	Retry bool   // a passing problem: leave the message on the relay, try again later
	Title string // notification shown on the PC ("" = none)
	Body  string
	Kind  string // "ok" or "bad"
}

// phoneLinkHandler adds one link from the phone the same way a pasted link is added.
type phoneLinkHandler func(pl phonerelay.Payload, phoneName string) phoneLinkResult

// Status returns the current state. While a QR is waiting for a phone it also
// looks in the relay (at most every 2 s), so the page learns about a new phone
// at once. Once paired, Run (item 63) does the regular checks.
func (p *phonePairing) Status(ctx context.Context) pairStatus {
	p.mu.Lock()
	due := (p.f.State == pairWaiting || (p.f.State == pairPaired && p.f.AckPending)) &&
		p.now().Sub(p.lastPoll) >= pairPollEvery
	if due {
		p.lastPoll = p.now()
	}
	p.mu.Unlock()
	if due {
		_, _ = p.pollOnce(ctx)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.statusLocked()
}

func (p *phonePairing) seenLocked(id string) bool {
	for _, s := range p.f.Seen {
		if s == id {
			return true
		}
	}
	return false
}

func (p *phonePairing) markSeenLocked(id string) {
	p.f.Seen = append(p.f.Seen, id)
	if len(p.f.Seen) > maxSeenIDs {
		p.f.Seen = append([]string(nil), p.f.Seen[len(p.f.Seen)-maxSeenIDs:]...)
	}
}

// wakeUp makes Run check the mailbox now (after pairing).
func (p *phonePairing) wakeUp() {
	select {
	case p.wake <- struct{}{}:
	default:
	}
}

// pollOnce looks in the PC's mailbox once: a hello pairs (or re-confirms) the
// phone, links are added like pasted links and only then acked, and the phone
// gets a "delivered" receipt. The pairing lock is not held during network
// calls or while a link is added. It reports whether more messages wait.
func (p *phonePairing) pollOnce(ctx context.Context) (bool, error) {
	p.pollMu.Lock()
	defer p.pollMu.Unlock()

	p.mu.Lock()
	state, gen := p.f.State, p.gen
	if state != pairWaiting && state != pairPaired {
		p.mu.Unlock()
		return false, nil
	}
	c, err := p.clientLocked()
	if err != nil {
		p.lastErr = "Could not read the saved pairing."
		p.mu.Unlock()
		return false, err
	}
	p.mu.Unlock()

	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	msgs, more, err := c.Fetch(ctx, phonerelay.BoxPC, 50)
	p.mu.Lock()
	if p.gen != gen { // unpaired or a new QR while we were asking
		p.mu.Unlock()
		return false, nil
	}
	if err != nil {
		p.lastErr = "Cannot reach the BDDM relay. Check the internet connection."
		p.mu.Unlock()
		return false, err
	}
	p.lastErr, p.lastCheck = "", p.now()
	p.mu.Unlock()

	var ack, delivered []string
	for _, m := range msgs {
		if m.Err != nil { // cannot be opened with our key: drop it, never retry
			log.Printf("phone link: dropped a message that could not be opened")
			ack = append(ack, m.ID)
			continue
		}
		pl, err := phonerelay.ParsePayload(m.Plaintext)
		if err != nil || pl.V != 1 {
			ack = append(ack, m.ID)
			continue
		}
		switch pl.Type {
		case typeHello:
			ack = append(ack, m.ID)
			p.mu.Lock()
			if p.gen == gen {
				if p.f.State == pairWaiting {
					p.f.State = pairPaired
					p.f.PhoneName = cleanDeviceName(pl.From, "Android phone")
					p.f.PairedAt = p.now().UnixMilli()
					log.Printf("phone pairing: paired with a phone")
					p.wakeUp()
				} else if pl.From != "" {
					p.f.PhoneName = cleanDeviceName(pl.From, p.f.PhoneName)
				}
				p.f.AckPending = true // the phone asks again with "Check again": answer again
				if err := p.save(); err != nil {
					log.Printf("phone pairing: could not save: %v", err)
				}
			}
			p.mu.Unlock()
		case typeLink:
			p.mu.Lock()
			paired, dup, phone := p.f.State == pairPaired && p.gen == gen, p.seenLocked(pl.ID), p.f.PhoneName
			handle := p.handle
			p.mu.Unlock()
			if !paired || handle == nil {
				continue // not ours to handle yet: leave it on the relay
			}
			if dup || pl.ID == "" { // delivered twice (a lost ack): never add it twice
				ack = append(ack, m.ID)
				if pl.ID != "" {
					delivered = append(delivered, pl.ID)
				}
				continue
			}
			res := handle(pl, cleanDeviceName(pl.From, phone))
			if res.Retry {
				continue
			}
			p.mu.Lock()
			p.markSeenLocked(pl.ID)
			p.f.LinksReceived++
			p.f.LastLinkAt = p.now().UnixMilli()
			if err := p.save(); err != nil {
				log.Printf("phone link: could not save: %v", err)
			}
			p.mu.Unlock()
			ack = append(ack, m.ID)
			delivered = append(delivered, pl.ID)
		default:
			if state == pairPaired {
				ack = append(ack, m.ID) // unknown types: ignored after acking (spec)
			}
		}
	}
	if len(ack) > 0 {
		if _, err := c.Ack(ctx, phonerelay.BoxPC, ack); err != nil {
			log.Printf("phone link: ack failed (the messages come again and are skipped): %v", err)
		}
	}

	p.mu.Lock()
	needAck := p.gen == gen && p.f.State == pairPaired && p.f.AckPending
	p.mu.Unlock()
	if needAck {
		pl := phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: typeHelloAck,
			SentAt: p.now().UnixMilli(), From: p.pcName}
		if _, err := c.PostPayload(ctx, phonerelay.BoxPhone, pl); err == nil {
			p.mu.Lock()
			if p.gen == gen {
				p.f.AckPending = false
				_ = p.save()
			}
			p.mu.Unlock()
		}
	}
	if len(delivered) > 0 {
		pl := phonerelay.Payload{V: 1, ID: phonerelay.NewMsgID(), Type: typeDelivered,
			SentAt: p.now().UnixMilli(), From: p.pcName, Refs: delivered}
		if _, err := c.PostPayload(ctx, phonerelay.BoxPhone, pl); err != nil {
			log.Printf("phone link: could not send the delivery receipt: %v", err)
		}
	}
	return more, nil
}

// Run checks the mailbox while BDDM is open (item 63): right away, then every
// 30 s, sooner when more messages wait, slower after errors (and as the relay
// asks with Retry-After). With no pairing it costs nothing.
func (p *phonePairing) Run(ctx context.Context) {
	delay := time.Duration(0)
	fails := 0
	for {
		t := time.NewTimer(delay)
		select {
		case <-ctx.Done():
			t.Stop()
			return
		case <-t.C:
		case <-p.wake:
			t.Stop()
		}
		more, err := p.pollOnce(ctx)
		var ae *phonerelay.APIError
		switch {
		case err != nil && errors.As(err, &ae) && ae.Status == 429:
			delay = ae.RetryAfter
			if delay <= 0 {
				delay = time.Minute
			}
		case err != nil:
			fails++
			delay = phonePollEvery << min(fails, 4) // 1, 2, 4, 8 min
			if delay > 8*time.Minute {
				delay = 8 * time.Minute
			}
		case more:
			fails, delay = 0, time.Second
		default:
			fails, delay = 0, phonePollEvery
		}
	}
}

// Start makes a fresh pairing secret (the old pairing, if any, is wiped) and
// leaves the PC waiting for a phone to scan it.
func (p *phonePairing) Start(ctx context.Context) (pairStatus, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.revokeLocked(ctx)
	p.gen++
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
	p.gen++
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
