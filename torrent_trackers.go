package main

// torrent_trackers.go: item 16. A torrent's trackers with their status, and
// trackers the user adds. Added trackers are saved with the torrent
// (TorrentInfo.Trackers) and used again after a restart.
//
// The torrent library keeps the result of its own announces internally and
// only shows it in its status report (Client.WriteStatus). BDDM reads the
// "Enabled trackers" table of that report for each torrent, so the status is
// the library's real announce result and no extra tracker requests are made.

import (
	"bytes"
	"errors"
	"net/url"
	"regexp"
	"strconv"
	"strings"

	"github.com/anacrolix/torrent/metainfo"
)

// TorrentTrackerView is one row of the Trackers list.
type TorrentTrackerView struct {
	URL     string `json:"url"`
	Kind    string `json:"kind"` // "tracker", "dht", "pex" or "lsd"
	Tier    int    `json:"tier"`
	Status  string `json:"status"`
	Peers   int    `json:"peers"` // peers in the last answer, -1 when unknown
	Message string `json:"message,omitempty"`
	Next    string `json:"next,omitempty"` // when the next announce is due
	Added   bool   `json:"added,omitempty"`
}

const (
	trackerStatusWorking    = "Working"
	trackerStatusNotYet     = "Not contacted yet"
	trackerStatusError      = "Not working"
	trackerStatusConnected  = "Connected"
	trackerStatusNotRunning = "Not running"
	trackerStatusOff        = "Off"
)

// trackerLine is the library's status for one tracker URL.
type trackerLine struct {
	Status  string
	Peers   int
	Message string
	Next    string
}

var annLineRe = regexp.MustCompile(`^next ann: (.*?), last ann: (.*)$`)

// parseTrackerStatusLine turns the library's "next ann: X, last ann: Y"
// into plain words. Y is "never", "N peers" or the last error.
func parseTrackerStatusLine(s string) trackerLine {
	s = strings.TrimSpace(s)
	m := annLineRe.FindStringSubmatch(s)
	if m == nil {
		// WebSocket (WebTorrent) trackers report connection counters only.
		return trackerLine{Status: trackerStatusConnected, Peers: -1}
	}
	out := trackerLine{Peers: -1}
	next, last := strings.TrimSpace(m[1]), strings.TrimSpace(m[2])
	switch {
	case last == "never":
		out.Status = trackerStatusNotYet
	case strings.HasSuffix(last, " peers"):
		n, err := strconv.Atoi(strings.TrimSuffix(last, " peers"))
		if err != nil {
			out.Status = trackerStatusError
			out.Message = last
			break
		}
		out.Status = trackerStatusWorking
		out.Peers = n
	default:
		out.Status = trackerStatusError
		out.Message = last
	}
	if next != "" && next != "anytime" {
		out.Next = next
	}
	return out
}

// parseClientTrackerStatus reads the per-torrent "Enabled trackers" tables
// from Client.WriteStatus. The result is keyed by lower-case info hash, then
// by tracker URL.
func parseClientTrackerStatus(report string) map[string]map[string]trackerLine {
	out := map[string]map[string]trackerLine{}
	hash := ""
	inTable := false
	for _, line := range strings.Split(report, "\n") {
		line = strings.TrimRight(line, "\r")
		if rest, ok := strings.CutPrefix(line, "Infohash: "); ok {
			hash = strings.ToLower(strings.TrimSpace(rest))
			inTable = false
			continue
		}
		if line == "Enabled trackers:" {
			inTable = hash != ""
			continue
		}
		if !inTable {
			continue
		}
		t := strings.TrimLeft(line, " ")
		if !strings.HasPrefix(line, "    ") || t == "" {
			inTable = false
			continue
		}
		if !strings.HasPrefix(t, `"`) {
			continue // the "URL  Extra" header
		}
		q, err := strconv.QuotedPrefix(t)
		if err != nil {
			continue
		}
		u, err := strconv.Unquote(q)
		if err != nil {
			continue
		}
		if out[hash] == nil {
			out[hash] = map[string]trackerLine{}
		}
		out[hash][u] = parseTrackerStatusLine(t[len(q):])
	}
	return out
}

// validTrackerURL accepts the tracker kinds the library can announce to.
func validTrackerURL(raw string) (string, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" || len(raw) > 2048 {
		return "", false
	}
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return "", false
	}
	switch strings.ToLower(u.Scheme) {
	case "udp", "http", "https", "ws", "wss":
	default:
		return "", false
	}
	if u.Port() == "" && strings.EqualFold(u.Scheme, "udp") {
		return "", false // a UDP tracker needs a port
	}
	return raw, true
}

// splitTrackerText splits pasted text (one tracker per line, or separated by
// spaces or commas) into tracker URLs. It reports the parts that are not
// tracker addresses.
func splitTrackerText(text string) (urls, bad []string) {
	seen := map[string]bool{}
	for _, f := range strings.FieldsFunc(text, func(r rune) bool {
		return r == '\n' || r == '\r' || r == ' ' || r == '\t' || r == ','
	}) {
		u, ok := validTrackerURL(f)
		if !ok {
			bad = append(bad, f)
			continue
		}
		if !seen[u] {
			seen[u] = true
			urls = append(urls, u)
		}
	}
	return urls, bad
}

func announceListHas(list [][]string, u string) bool {
	for _, tier := range list {
		for _, x := range tier {
			if x == u {
				return true
			}
		}
	}
	return false
}

// withUserTrackers returns list plus the user's trackers that are not in it
// yet, as one extra tier.
func withUserTrackers(list [][]string, user []string) [][]string {
	var extra []string
	for _, u := range user {
		if !announceListHas(list, u) && !containsString(extra, u) {
			extra = append(extra, u)
		}
	}
	if len(extra) == 0 {
		return list
	}
	out := make([][]string, 0, len(list)+1)
	out = append(out, list...)
	return append(out, extra)
}

func containsString(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

// savedAnnounceList is the tracker list of a torrent that is not running:
// the saved .torrent, or the magnet link's trackers.
func (m *Manager) savedAnnounceListLocked(j *Job) [][]string {
	if j.Torrent != nil && j.Torrent.MetaFile != "" {
		if mi, err := metainfo.LoadFromFile(m.metaPath(j.Torrent.MetaFile)); err == nil {
			return mi.UpvertedAnnounceList()
		}
	}
	if isMagnet(j.URL) {
		if mag, err := metainfo.ParseMagnetV2Uri(j.URL); err == nil && len(mag.Trackers) > 0 {
			return [][]string{mag.Trackers}
		}
	}
	return nil
}

// TorrentTrackers lists a torrent's trackers with their status, followed by
// the other ways BDDM finds peers (DHT, PEX, local network).
func (m *Manager) TorrentTrackers(id string) ([]TorrentTrackerView, error) {
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return nil, errors.New("torrent not found")
	}
	th := j.th
	cl := m.tClient
	var user []string
	hash := ""
	if j.Torrent != nil {
		user = append(user, j.Torrent.Trackers...)
		hash = strings.ToLower(j.Torrent.InfoHash)
	}
	var list [][]string
	if th == nil {
		list = withUserTrackers(m.savedAnnounceListLocked(j), user)
	}
	loopback := m.tLoopback
	lsd := m.tLSD
	m.mu.Unlock()

	running := th != nil && cl != nil
	private := false
	var status map[string]trackerLine
	if running {
		list = liveAnnounceList(th)
		private = torrentIsPrivate(th)
		var buf bytes.Buffer
		cl.WriteStatus(&buf)
		status = parseClientTrackerStatus(buf.String())[hash]
	}
	out := []TorrentTrackerView{}
	for tier, urls := range list {
		for _, u := range urls {
			v := TorrentTrackerView{URL: u, Kind: "tracker", Tier: tier + 1, Peers: -1, Added: containsString(user, u)}
			switch {
			case !running:
				v.Status = trackerStatusNotRunning
			case loopback:
				v.Status = trackerStatusOff
			default:
				if st, ok := status[u]; ok {
					v.Status, v.Peers, v.Message, v.Next = st.Status, st.Peers, st.Message, st.Next
				} else {
					v.Status = trackerStatusNotYet
				}
			}
			out = append(out, v)
		}
	}
	other := func(kind, name string, on bool) {
		v := TorrentTrackerView{URL: name, Kind: kind, Peers: -1}
		switch {
		case !running:
			v.Status = trackerStatusNotRunning
		case private:
			v.Status = trackerStatusOff
			v.Message = "Not used for private torrents"
		case on:
			v.Status = trackerStatusWorking
		default:
			v.Status = trackerStatusOff
		}
		out = append(out, v)
	}
	other("dht", "DHT", !loopback)
	other("pex", "Peer exchange (PEX)", !loopback)
	other("lsd", "Local network", lsd)
	return out, nil
}

// AddTorrentTrackers adds the trackers in text to a torrent. They are saved
// with the torrent and used at once if it is running.
func (m *Manager) AddTorrentTrackers(id, text string) (added int, err error) {
	urls, bad := splitTrackerText(text)
	if len(bad) > 0 {
		return 0, errors.New("This is not a tracker address: " + bad[0])
	}
	if len(urls) == 0 {
		return 0, errors.New("Paste one or more tracker addresses, one per line.")
	}
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return 0, errors.New("torrent not found")
	}
	if j.Torrent == nil {
		j.Torrent = &TorrentInfo{}
	}
	th := j.th
	var current [][]string
	if th == nil {
		current = m.savedAnnounceListLocked(j)
	}
	m.mu.Unlock()
	if th != nil {
		current = liveAnnounceList(th)
	}
	var fresh []string
	m.mu.Lock()
	for _, u := range urls {
		if announceListHas(current, u) || containsString(j.Torrent.Trackers, u) {
			continue
		}
		j.Torrent.Trackers = append(j.Torrent.Trackers, u)
		fresh = append(fresh, u)
	}
	if len(fresh) > 0 {
		m.saveHistoryLocked()
	}
	th = j.th
	m.mu.Unlock()
	if len(fresh) == 0 {
		return 0, errors.New("These trackers are already in the list.")
	}
	if th != nil {
		list := liveAnnounceList(th)
		tiers := make([][]string, len(list)+1)
		tiers[len(list)] = fresh
		th.AddTrackers(tiers)
	}
	return len(fresh), nil
}

// liveAnnounceList is the running torrent's current tracker list, including
// trackers added while it runs.
func liveAnnounceList(th torrentHandle) [][]string {
	if th == nil {
		return nil
	}
	mi := th.Metainfo()
	return mi.UpvertedAnnounceList()
}
