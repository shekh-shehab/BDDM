package main

// phonelink.go: item 63. Links sent from the BDDM Android app arrive through
// the relay (phonepair.go checks the mailbox) and are added exactly like a
// link pasted into the BDDM window: files start, video pages open the video
// window, magnets open the torrent window. The PC shows where it came from.

import (
	"bytes"
	"encoding/json"
	"net/http/httptest"
	"net/url"
	"strings"

	"bddm/phonerelay"
)

// phoneLinkLoop is turned on by main (tests build servers without it).
var phoneLinkLoop = false

// phoneURLAllowed: only web links and magnets may come from the phone.
func phoneURLAllowed(raw string) bool {
	raw = strings.TrimSpace(raw)
	if isMagnet(raw) {
		return true
	}
	u, err := url.Parse(raw)
	return err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" && len(raw) <= 8192
}

// addFromPhone runs the normal paste path (handlePasted) for one link.
func (s *server) addFromPhone(pl phonerelay.Payload, phone string) phoneLinkResult {
	from := "your phone"
	if phone != "" {
		from = phone
	}
	link := strings.TrimSpace(pl.URL)
	if !phoneURLAllowed(link) {
		return s.phoneNotice(phoneLinkResult{Title: "A link from " + from + " was not added",
			Body: "Only web links (http, https) and magnet links can be sent to BDDM.", Kind: "bad"})
	}
	req := AddRequest{URL: link, Referer: strings.TrimSpace(pl.Referer), Filename: strings.TrimSpace(pl.Filename),
		Title: strings.TrimSpace(pl.Title), Cookie: pl.Cookies, UserAgent: pl.UA}
	if req.Referer != "" && !phoneURLAllowed(req.Referer) {
		req.Referer = ""
	}
	body, _ := json.Marshal(req)
	r := httptest.NewRequest("POST", "/api/add", bytes.NewReader(body))
	r.Header.Set("Content-Type", "application/json")
	rec := httptest.NewRecorder()
	s.handlePasted(rec, r)

	var out struct {
		OK        bool   `json:"ok"`
		Error     string `json:"error"`
		Duplicate bool   `json:"duplicate"`
		Name      string `json:"name"`
		Pending   bool   `json:"pending"`
		Window    string `json:"window"`
		Job       struct {
			Name string `json:"name"`
		} `json:"job"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &out)
	if rec.Code >= 500 {
		return phoneLinkResult{Retry: true}
	}
	name := out.Job.Name
	if name == "" {
		name = shortLink(link)
	}
	switch {
	case out.Duplicate:
		n := out.Name
		if n == "" {
			n = name
		}
		return s.phoneNotice(phoneLinkResult{Title: "Already downloaded: link from " + from,
			Body: n + " is already in BDDM. Add it again from the BDDM window if you need a new copy.", Kind: "bad"})
	case !out.OK:
		msg := out.Error
		if msg == "" {
			msg = "BDDM could not add this link."
		}
		return s.phoneNotice(phoneLinkResult{Title: "A link from " + from + " was not added", Body: msg, Kind: "bad"})
	case out.Pending && out.Window != "":
		return s.phoneNotice(phoneLinkResult{Title: "Link from " + from,
			Body: "Choose what to download in the BDDM window: " + name, Kind: "ok"})
	default:
		return s.phoneNotice(phoneLinkResult{Title: "Downloading a link from " + from, Body: name, Kind: "ok"})
	}
}

// phoneNotice shows the result as a BDDM toast and (when on) a Windows notification.
func (s *server) phoneNotice(r phoneLinkResult) phoneLinkResult {
	s.m.mu.Lock()
	s.m.announceLocked(r.Title, r.Body, r.Kind)
	s.m.mu.Unlock()
	return r
}

func shortLink(raw string) string {
	if u, err := url.Parse(raw); err == nil && u.Host != "" {
		p := u.Path
		if i := strings.LastIndex(p, "/"); i >= 0 && i < len(p)-1 {
			return u.Host + ": " + p[i+1:]
		}
		return u.Host
	}
	if len(raw) > 60 {
		return raw[:60] + "..."
	}
	return raw
}
