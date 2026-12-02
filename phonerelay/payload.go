package phonerelay

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"time"
)

// Payload is the JSON inside an envelope (see docs/PHONE-PC-RELAY.md).
// Unknown fields must be ignored so newer apps can add some.
type Payload struct {
	V        int    `json:"v"`              // payload version, 1
	ID       string `json:"id"`             // random, also sent as X-BDDM-Msg-Id
	Type     string `json:"type"`           // "link" (63/64); others later
	SentAt   int64  `json:"sentAt"`         // unix ms, sender clock
	From     string `json:"from,omitempty"` // device name shown to the user
	URL      string `json:"url,omitempty"`
	Referer  string `json:"referer,omitempty"`
	Title    string `json:"title,omitempty"`
	Filename string `json:"filename,omitempty"`
	Cookies  string `json:"cookies,omitempty"`
	UA       string `json:"ua,omitempty"`
	// Refs: for "delivered" (PC to phone), the ids of the links the PC added.
	Refs []string `json:"refs,omitempty"`
}

// NewMsgID returns a random 22-char base64url id.
func NewMsgID() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return b64.EncodeToString(b)
}

// NewLink builds a version-1 "link" payload with a fresh id.
func NewLink(url string) Payload {
	return Payload{V: 1, ID: NewMsgID(), Type: "link", SentAt: time.Now().UnixMilli(), URL: url}
}

func (p Payload) Marshal() ([]byte, error) {
	if p.V == 0 {
		p.V = 1
	}
	if p.ID == "" || p.Type == "" {
		return nil, errors.New("phonerelay: payload needs id and type")
	}
	return json.Marshal(p)
}

func ParsePayload(b []byte) (Payload, error) {
	var p Payload
	err := json.Unmarshal(b, &p)
	return p, err
}
