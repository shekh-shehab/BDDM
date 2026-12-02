package phonerelay

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Client talks to one relay channel.
type Client struct {
	BaseURL string // e.g. https://bddm-relay.<account>.workers.dev
	Keys    Keys
	HTTP    *http.Client
}

// NewClient returns a client with a sane timeout.
func NewClient(baseURL string, k Keys) *Client {
	return &Client{BaseURL: strings.TrimRight(baseURL, "/"), Keys: k, HTTP: &http.Client{Timeout: 30 * time.Second}}
}

// APIError is a non-2xx reply from the relay.
type APIError struct {
	Status     int
	Code       string
	RetryAfter time.Duration
}

func (e *APIError) Error() string { return fmt.Sprintf("relay: HTTP %d %s", e.Status, e.Code) }

// Message is one decrypted message fetched from a mailbox.
type Message struct {
	ID        string
	CreatedAt time.Time
	ExpiresAt time.Time
	Plaintext []byte
	Err       error // set if this envelope failed to decrypt (still ack it)
}

// PostResult is the relay's reply to a post.
type PostResult struct {
	ID        string `json:"id"`
	ExpiresAt int64  `json:"expiresAt"`
	Duplicate bool   `json:"duplicate"`
}

// BoxStatus is one side's presence as the relay sees it.
type BoxStatus struct {
	LastSeen *int64 `json:"lastSeen"`
	Online   bool   `json:"online"`
	Queued   int    `json:"queued"`
}

// Status is GET /v1/{channel}/status.
type Status struct {
	Now   int64     `json:"now"`
	PC    BoxStatus `json:"pc"`
	Phone BoxStatus `json:"phone"`
}

func (c *Client) do(ctx context.Context, method, path string, body []byte, hdr map[string]string, out any) error {
	var rd io.Reader
	if body != nil {
		rd = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.BaseURL+"/v1/"+c.Keys.Channel+path, rd)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.Keys.Token)
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	hc := c.HTTP
	if hc == nil {
		hc = http.DefaultClient
	}
	resp, err := hc.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if err != nil {
		return err
	}
	if resp.StatusCode/100 != 2 {
		e := &APIError{Status: resp.StatusCode}
		var eb struct {
			Error string `json:"error"`
		}
		_ = json.Unmarshal(data, &eb)
		e.Code = eb.Error
		if s, err := strconv.Atoi(resp.Header.Get("Retry-After")); err == nil {
			e.RetryAfter = time.Duration(s) * time.Second
		}
		return e
	}
	if out != nil {
		return json.Unmarshal(data, out)
	}
	return nil
}

// Post seals plaintext and queues it in box. msgID (optional) makes retries
// idempotent: posting the same id twice keeps one copy.
func (c *Client) Post(ctx context.Context, box string, plaintext []byte, msgID string) (PostResult, error) {
	var r PostResult
	env, err := c.Keys.Seal(box, plaintext)
	if err != nil {
		return r, err
	}
	hdr := map[string]string{"Content-Type": "application/octet-stream"}
	if msgID != "" {
		hdr["X-BDDM-Msg-Id"] = msgID
	}
	err = c.do(ctx, http.MethodPost, "/"+box+"/msgs", env, hdr, &r)
	return r, err
}

// PostPayload marshals p and posts it, using p.ID as the idempotency key.
func (c *Client) PostPayload(ctx context.Context, box string, p Payload) (PostResult, error) {
	b, err := p.Marshal()
	if err != nil {
		return PostResult{}, err
	}
	return c.Post(ctx, box, b, p.ID)
}

// Fetch returns up to limit waiting messages in box (oldest first) and
// marks this side online. Messages stay on the relay until Ack.
func (c *Client) Fetch(ctx context.Context, box string, limit int) ([]Message, bool, error) {
	q := url.Values{}
	if limit > 0 {
		q.Set("limit", strconv.Itoa(limit))
	}
	var raw struct {
		Messages []struct {
			ID        string `json:"id"`
			CreatedAt int64  `json:"createdAt"`
			ExpiresAt int64  `json:"expiresAt"`
			Body      string `json:"body"`
		} `json:"messages"`
		More bool `json:"more"`
	}
	path := "/" + box + "/msgs"
	if len(q) > 0 {
		path += "?" + q.Encode()
	}
	if err := c.do(ctx, http.MethodGet, path, nil, nil, &raw); err != nil {
		return nil, false, err
	}
	out := make([]Message, 0, len(raw.Messages))
	for _, m := range raw.Messages {
		msg := Message{ID: m.ID, CreatedAt: time.UnixMilli(m.CreatedAt), ExpiresAt: time.UnixMilli(m.ExpiresAt)}
		env, err := b64.DecodeString(m.Body)
		if err != nil {
			msg.Err = ErrBadEnvelope
		} else {
			msg.Plaintext, msg.Err = c.Keys.Open(box, env)
		}
		out = append(out, msg)
	}
	return out, raw.More, nil
}

// Ack deletes delivered messages from the relay.
func (c *Client) Ack(ctx context.Context, box string, ids []string) (int, error) {
	body, _ := json.Marshal(map[string][]string{"ids": ids})
	var r struct {
		Deleted int `json:"deleted"`
	}
	err := c.do(ctx, http.MethodPost, "/"+box+"/ack", body, map[string]string{"Content-Type": "application/json"}, &r)
	return r.Deleted, err
}

// Seen marks box's owner online without fetching.
func (c *Client) Seen(ctx context.Context, box string) error {
	return c.do(ctx, http.MethodPost, "/"+box+"/seen", nil, nil, nil)
}

// Status returns both sides' last-seen and queue sizes.
func (c *Client) Status(ctx context.Context) (Status, error) {
	var s Status
	err := c.do(ctx, http.MethodGet, "/status", nil, nil, &s)
	return s, err
}

// Unpair wipes the channel on the relay.
func (c *Client) Unpair(ctx context.Context) error {
	return c.do(ctx, http.MethodDelete, "", nil, nil, nil)
}
