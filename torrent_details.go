package main

// Item 23: torrent details. The details window shows an overview, a map of
// the pieces, and the connected peers (files and trackers are in
// torrent_files.go and torrent_trackers.go).

import (
	"errors"
	"sort"
	"time"

	"github.com/anacrolix/torrent"
)

// pieceMapCells is the most cells the piece map shows. Bigger torrents put
// several pieces in one cell.
const pieceMapCells = 400

// TorrentPeerView is one connected peer.
type TorrentPeerView struct {
	Addr       string  `json:"addr"`
	Client     string  `json:"client"`
	Source     string  `json:"source"`   // how BDDM found the peer, in plain words
	Progress   float64 `json:"progress"` // 0..1 of the torrent the peer has, -1 unknown
	DownSpeed  float64 `json:"downSpeed"`
	UpSpeed    float64 `json:"upSpeed"`
	Downloaded int64   `json:"downloaded"` // from this peer, this run
	Uploaded   int64   `json:"uploaded"`   // to this peer, this run
}

// TorrentDetailsView is what GET /api/torrent/{id}/details returns.
type TorrentDetailsView struct {
	Job         JobView           `json:"job"`
	InfoHash    string            `json:"infoHash"`
	Running     bool              `json:"running"`
	Pieces      int               `json:"pieces"`
	PieceLength int64             `json:"pieceLength"`
	PiecesDone  int               `json:"piecesDone"`
	Cells       []float64         `json:"cells"` // piece map: 0..1 done per cell; -1 = not wanted
	Peers       []TorrentPeerView `json:"peers"`
	Created     string            `json:"created,omitempty"`
	Comment     string            `json:"comment,omitempty"`
}

type peerSample struct {
	down, up int64
	at       time.Time
}

// peerSourceName turns the library's peer source code into plain words.
func peerSourceName(s torrent.PeerSource) string {
	switch s {
	case torrent.PeerSourceTracker:
		return "Tracker"
	case torrent.PeerSourceDhtGetPeers, torrent.PeerSourceDhtAnnouncePeer:
		return "DHT"
	case torrent.PeerSourcePex:
		return "Peer exchange"
	case torrent.PeerSourceLPD:
		return "Local network"
	case torrent.PeerSourceIncoming:
		return "Incoming"
	case torrent.PeerSourceDirect:
		return "Added by hand"
	case "":
		return "Unknown"
	}
	return "Other"
}

// pieceCells groups per-piece states into at most max cells. done[i] is
// the share of piece i that is done (0..1); want[i] says if it is wanted.
// A cell is the average of its wanted pieces, or -1 when none is wanted.
func pieceCells(done []float64, want []bool, max int) []float64 {
	n := len(done)
	if n == 0 || max <= 0 {
		return []float64{}
	}
	cells := n
	if cells > max {
		cells = max
	}
	out := make([]float64, cells)
	for c := 0; c < cells; c++ {
		lo, hi := c*n/cells, (c+1)*n/cells
		sum, cnt := 0.0, 0
		for i := lo; i < hi; i++ {
			if i < len(want) && !want[i] {
				continue
			}
			sum += done[i]
			cnt++
		}
		if cnt == 0 {
			out[c] = -1
		} else {
			out[c] = sum / float64(cnt)
		}
	}
	return out
}

// byteRate is bytes/s between two byte counts taken dt apart.
func byteRate(prev, now int64, dt time.Duration) float64 {
	if dt <= 0 || now <= prev {
		return 0
	}
	return float64(now-prev) / dt.Seconds()
}

// TorrentDetails gathers the details window's overview, piece map and peers.
func (m *Manager) TorrentDetails(id string) (TorrentDetailsView, error) {
	m.mu.Lock()
	j := m.findLocked(id)
	if j == nil || j.Kind != kindTorrent {
		m.mu.Unlock()
		return TorrentDetailsView{}, errors.New("torrent not found")
	}
	v := TorrentDetailsView{Job: j.viewLocked(), Cells: []float64{}, Peers: []TorrentPeerView{}}
	if j.Torrent != nil {
		v.InfoHash = j.Torrent.InfoHash
	}
	th := j.th
	info := m.torrentInfoLocked(j)
	skip := jobSkip(j)
	m.mu.Unlock()

	if info != nil {
		v.Pieces = info.NumPieces()
		v.PieceLength = info.PieceLength
	}
	if th == nil || th.Info() == nil {
		// Not running: the piece map and peers need the running torrent.
		return v, nil
	}
	v.Running = true
	mi := th.Metainfo()
	if mi.CreationDate > 0 {
		v.Created = time.Unix(mi.CreationDate, 0).Format(time.RFC3339)
	}
	v.Comment = mi.Comment
	n := th.NumPieces()
	v.Pieces = n
	done := make([]float64, n)
	want := make([]bool, n)
	sk := skipSet(skip)
	for fi, f := range th.Files() {
		if sk[fi] {
			continue
		}
		for p := f.BeginPieceIndex(); p < f.EndPieceIndex() && p < n; p++ {
			want[p] = true
		}
	}
	for i := 0; i < n; i++ {
		ps := th.PieceState(i)
		switch {
		case ps.Complete:
			done[i] = 1
			v.PiecesDone++
		case ps.Partial:
			p := th.Piece(i)
			if l := p.Info().Length(); l > 0 {
				missing := th.PieceBytesMissing(i)
				done[i] = float64(l-missing) / float64(l)
				if done[i] < 0 {
					done[i] = 0
				}
			}
		}
	}
	v.Cells = pieceCells(done, want, pieceMapCells)

	now := time.Now()
	m.tPeerMu.Lock()
	if m.tPeerSeen == nil {
		m.tPeerSeen = map[string]peerSample{}
	}
	seen := map[string]bool{}
	for _, pc := range th.PeerConns() {
		st := pc.Stats()
		addr := ""
		if pc.RemoteAddr != nil {
			addr = pc.RemoteAddr.String()
		}
		pv := TorrentPeerView{
			Addr: addr, Source: peerSourceName(pc.Discovery), Progress: -1,
			Downloaded: st.BytesReadUsefulData.Int64(), Uploaded: st.BytesWrittenData.Int64(),
		}
		if name, ok := pc.PeerClientName.Load().(string); ok {
			pv.Client = name
		}
		if n > 0 {
			pv.Progress = float64(st.RemotePieceCount) / float64(n)
			if pv.Progress > 1 {
				pv.Progress = 1
			}
		}
		key := id + "|" + addr
		seen[key] = true
		if prev, ok := m.tPeerSeen[key]; ok {
			dt := now.Sub(prev.at)
			pv.DownSpeed = byteRate(prev.down, pv.Downloaded, dt)
			pv.UpSpeed = byteRate(prev.up, pv.Uploaded, dt)
		} else {
			// First look: the library's own estimate until there are two samples.
			pv.DownSpeed = st.DownloadRate
			if pv.Uploaded > 0 {
				pv.UpSpeed = st.LastWriteUploadRate
			}
		}
		m.tPeerSeen[key] = peerSample{down: pv.Downloaded, up: pv.Uploaded, at: now}
		v.Peers = append(v.Peers, pv)
	}
	prefix := id + "|"
	for k := range m.tPeerSeen {
		if len(k) > len(prefix) && k[:len(prefix)] == prefix && !seen[k] {
			delete(m.tPeerSeen, k)
		}
	}
	m.tPeerMu.Unlock()
	sort.SliceStable(v.Peers, func(a, b int) bool {
		pa, pb := v.Peers[a], v.Peers[b]
		if pa.DownSpeed+pa.UpSpeed != pb.DownSpeed+pb.UpSpeed {
			return pa.DownSpeed+pa.UpSpeed > pb.DownSpeed+pb.UpSpeed
		}
		return pa.Addr < pb.Addr
	})
	return v, nil
}
