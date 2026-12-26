package main

// stream.go: browser-tab chunked streaming for virtual Service Worker URLs
// (item 204: Telegram Web K /k/stream/{...} and Web A /a/progressive/...).
//
// Telegram Web serves video bytes through an in-tab Service Worker backed by
// MTProto rather than a direct HTTP file on web.telegram.org. External tools
// (yt-dlp, Go http.Client, even extension background scripts) get HTTP 302.
// Instead, the browser extension fetches Range chunks inside the Telegram Web
// tab, relays them through the extension background script, and streams them
// to disk here:
//
//	POST /ext/stream/start               JSON {url, name, size, mimeType, referer, pageTitle, noAsk}
//	GET  /ext/stream/{id}/state          -> {status, done, size, cancelled, name, dir}
//	POST /ext/stream/{id}/chunk?offset=N&total=M   raw application/octet-stream bytes
//	POST /ext/stream/{id}/finish         JSON {size}
//	POST /ext/stream/{id}/cancel         JSON {error}

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	kindBrowserStream  = "browserstream"
	streamMaxChunkSize = 16 << 20 // 16 MB max per chunk upload
)

const (
	msgTelegramStream = "Telegram Web videos cannot be downloaded directly by link because Telegram streams them inside the browser tab. Open the video in Telegram Web and click the 'Download with BDDM' button on the video or in the BDDM extension popup."
	msgTelegramLater  = "Telegram Web downloads must start right away while the Telegram Web tab is open."
	msgTelegramResume = "Telegram Web downloads cannot be resumed from BDDM directly. Start the download again from the Telegram Web tab using the BDDM extension."
)

var (
	tgFileNameRe = regexp.MustCompile(`"fileName"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"`)
	tgSizeRe     = regexp.MustCompile(`"size"\s*:\s*(\d+)`)
	tgMimeRe     = regexp.MustCompile(`"mimeType"\s*:\s*"([^"]+)"`)
	tgDocIDRe    = regexp.MustCompile(`"id"\s*:\s*"?(\d+)"?`)
)

func isTelegramWebHost(host string) bool {
	h := strings.ToLower(strings.TrimSpace(host))
	if i := strings.IndexByte(h, ':'); i >= 0 {
		h = h[:i]
	}
	switch h {
	case "web.telegram.org", "webk.telegram.org", "weba.telegram.org", "webz.telegram.org":
		return true
	}
	return false
}

// splitRawURL extracts host and raw path+query from an http(s) URL even when
// the path contains unencoded JSON braces or spaces (as Telegram Web K logs
// or pasted URLs sometimes do).
func splitRawURL(raw string) (host, rest string, ok bool) {
	s := strings.TrimSpace(raw)
	low := strings.ToLower(s)
	switch {
	case strings.HasPrefix(low, "https://"):
		s = s[8:]
	case strings.HasPrefix(low, "http://"):
		s = s[7:]
	default:
		return "", "", false
	}
	slash := strings.IndexByte(s, '/')
	if slash <= 0 {
		return "", "", false
	}
	return s[:slash], s[slash:], true
}

// isTelegramStreamURL reports whether raw is a Telegram Web Service Worker
// virtual stream URL (Web K /k/stream/... or Web A /a/progressive/...).
func isTelegramStreamURL(raw string) bool {
	host, rest, ok := splitRawURL(raw)
	if !ok || !isTelegramWebHost(host) {
		return false
	}
	pathOnly := rest
	if q := strings.IndexAny(pathOnly, "?#"); q >= 0 {
		pathOnly = pathOnly[:q]
	}
	low := strings.ToLower(pathOnly)
	return strings.HasPrefix(low, "/k/stream/") ||
		strings.HasPrefix(low, "/stream/") ||
		strings.HasPrefix(low, "/k/hls/") ||
		strings.HasPrefix(low, "/hls/") ||
		strings.HasPrefix(low, "/k/hls_quality_file/") ||
		strings.HasPrefix(low, "/hls_quality_file/") ||
		strings.HasPrefix(low, "/k/hls_stream/") ||
		strings.HasPrefix(low, "/hls_stream/") ||
		strings.HasPrefix(low, "/a/progressive/") ||
		strings.HasPrefix(low, "/z/progressive/") ||
		strings.HasPrefix(low, "/progressive/")
}

func mimeToMediaExt(mimeType string) string {
	ct := strings.ToLower(strings.TrimSpace(strings.Split(mimeType, ";")[0]))
	switch ct {
	case "video/mp4":
		return ".mp4"
	case "video/webm":
		return ".webm"
	case "video/quicktime":
		return ".mov"
	case "video/x-matroska":
		return ".mkv"
	case "video/x-msvideo":
		return ".avi"
	case "video/3gpp":
		return ".3gp"
	case "video/ogg":
		return ".ogv"
	case "audio/mpeg":
		return ".mp3"
	case "audio/mp4", "audio/x-m4a":
		return ".m4a"
	case "audio/ogg":
		return ".ogg"
	case "audio/wav":
		return ".wav"
	case "audio/flac":
		return ".flac"
	}
	if strings.HasPrefix(ct, "audio/") {
		return ".m4a"
	}
	return ".mp4"
}

func ensureMediaExt(name, mimeType string) string {
	name = sanitizeName(strings.TrimSpace(name))
	ext := mimeToMediaExt(mimeType)
	if name == "" {
		return "telegram_video" + ext
	}
	curExt := strings.ToLower(filepath.Ext(name))
	switch curExt {
	case ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".ogv", ".mp3", ".m4a", ".ogg", ".wav", ".flac", ".ts":
		return name
	}
	return name + ext
}

// parseTelegramStreamMeta extracts filename, size and MIME type from a
// Telegram Web stream URL (Web K JSON or Web A progressive URL).
func parseTelegramStreamMeta(raw string) (name string, size int64, mimeType string, ok bool) {
	if !isTelegramStreamURL(raw) {
		return "", 0, "", false
	}
	_, rest, _ := splitRawURL(raw)
	pathOnly := rest
	queryStr := ""
	if q := strings.IndexByte(pathOnly, '?'); q >= 0 {
		queryStr = pathOnly[q+1:]
		if h := strings.IndexByte(queryStr, '#'); h >= 0 {
			queryStr = queryStr[:h]
		}
		pathOnly = pathOnly[:q]
	} else if h := strings.IndexByte(pathOnly, '#'); h >= 0 {
		pathOnly = pathOnly[:h]
	}

	low := strings.ToLower(pathOnly)
	var rawName, docID string

	webkPayload := ""
	for _, marker := range []string{"/stream/", "/hls_quality_file/", "/hls_stream/", "/hls/"} {
		if idx := strings.Index(low, marker); idx >= 0 {
			webkPayload = pathOnly[idx+len(marker):]
			break
		}
	}
	if webkPayload != "" {
		payload := webkPayload
		candidates := []string{payload}
		if dec, err := url.PathUnescape(payload); err == nil && dec != payload {
			candidates = append(candidates, dec)
		}
		var parsed struct {
			FileName string `json:"fileName"`
			Size     int64  `json:"size"`
			MimeType string `json:"mimeType"`
			Location struct {
				ID any `json:"id"`
			} `json:"location"`
		}
		decoded := false
		for _, c := range candidates {
			if err := json.Unmarshal([]byte(c), &parsed); err == nil {
				rawName = parsed.FileName
				size = parsed.Size
				mimeType = parsed.MimeType
				if parsed.Location.ID != nil {
					docID = fmt.Sprint(parsed.Location.ID)
				}
				decoded = true
				break
			}
		}
		if !decoded {
			// Fallback for truncated/unencoded JSON payloads.
			src := candidates[len(candidates)-1]
			if m := tgFileNameRe.FindStringSubmatch(src); len(m) > 1 {
				rawName = m[1]
			}
			if m := tgSizeRe.FindStringSubmatch(src); len(m) > 1 {
				size, _ = strconv.ParseInt(m[1], 10, 64)
			}
			if m := tgMimeRe.FindStringSubmatch(src); len(m) > 1 {
				mimeType = m[1]
			}
			if m := tgDocIDRe.FindStringSubmatch(src); len(m) > 1 {
				docID = m[1]
			}
		}
	} else if idx := strings.Index(low, "/progressive/"); idx >= 0 {
		seg := pathOnly[idx+len("/progressive/"):]
		if dec, err := url.PathUnescape(seg); err == nil {
			seg = dec
		}
		docID = strings.Trim(seg, "/")
		if vals, err := url.ParseQuery(queryStr); err == nil {
			if fn := vals.Get("fileName"); fn != "" {
				rawName = fn
			}
			if mt := vals.Get("mimeType"); mt != "" {
				mimeType = mt
			}
			if sz := vals.Get("size"); sz != "" {
				size, _ = strconv.ParseInt(sz, 10, 64)
			}
		}
	}

	if mimeType == "" {
		mimeType = "video/mp4"
	}
	if size < 0 {
		size = 0
	}
	if strings.TrimSpace(rawName) == "" {
		if docID != "" {
			rawName = "telegram_" + sanitizeName(docID)
		} else {
			rawName = "telegram_video"
		}
	}
	return ensureMediaExt(rawName, mimeType), size, mimeType, true
}

// StreamStartRequest is sent by the browser extension to begin a browser-tab
// chunked stream download.
type StreamStartRequest struct {
	URL       string `json:"url"`
	Name      string `json:"name"`
	Size      int64  `json:"size"`
	MimeType  string `json:"mimeType"`
	Referer   string `json:"referer"`
	PageTitle string `json:"pageTitle"`
	NoAsk     bool   `json:"noAsk,omitempty"`
}

// StreamStateView is polled by the browser extension while a stream is waiting
// in the "Download File Info" confirm window or actively downloading.
type StreamStateView struct {
	ID        string `json:"id"`
	Status    string `json:"status"`
	Done      int64  `json:"done"`
	Size      int64  `json:"size"`
	Cancelled bool   `json:"cancelled"`
	Name      string `json:"name"`
	Dir       string `json:"dir"`
}

type browserStreamSession struct {
	id        string
	job       *Job
	mu        sync.Mutex
	partPath  string
	f         *os.File
	written   int64
	cancelled bool
	finished  bool
	touched   time.Time

	sampleAt    time.Time
	sampleBytes int64
}

func (s *browserStreamSession) closeAndRemovePart() {
	if s.f != nil {
		_ = s.f.Close()
		s.f = nil
	}
	if s.partPath != "" {
		_ = os.Remove(s.partPath)
	}
}

func (m *Manager) streamsLocked() map[string]*browserStreamSession {
	if m.streams == nil {
		m.streams = map[string]*browserStreamSession{}
	}
	return m.streams
}

// StreamStart creates a new browser-stream download job. When AskCaptured is
// enabled (and req.NoAsk is false), the job starts in StatusPending so the
// confirm dialog lets the user pick the folder/name before streaming begins.
func (m *Manager) StreamStart(req StreamStartRequest) (JobView, bool, error) {
	rawURL := strings.TrimSpace(req.URL)
	if rawURL == "" {
		return JobView{}, false, errors.New("missing stream URL")
	}
	metaName, metaSize, metaMime, _ := parseTelegramStreamMeta(rawURL)
	mimeType := strings.TrimSpace(req.MimeType)
	if mimeType == "" {
		mimeType = metaMime
	}
	if mimeType == "" {
		mimeType = "video/mp4"
	}
	name := strings.TrimSpace(req.Name)
	if name == "" {
		name = metaName
	}
	name = ensureMediaExt(name, mimeType)

	size := req.Size
	if size <= 0 {
		size = metaSize
	}
	if size < 0 {
		size = 0
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if m.closing {
		return JobView{}, false, errors.New("BDDM is shutting down")
	}

	cat := m.settings.categoryOf(name)
	dir := m.settings.dirForCategory(cat)
	j := &Job{
		ID:        newID(),
		URL:       rawURL,
		Referer:   strings.TrimSpace(req.Referer),
		Want:      name,
		Name:      name,
		Dir:       dir,
		Size:      size,
		Parts:     1,
		Kind:      kindBrowserStream,
		Started:   time.Now(),
		PageTitle: cleanValue(strings.TrimSpace(req.PageTitle), 1024),
	}
	sess := &browserStreamSession{
		id:      j.ID,
		job:     j,
		touched: time.Now(),
	}
	m.streamsLocked()[j.ID] = sess

	if m.settings.AskCaptured && !req.NoAsk {
		dupName := ""
		if d := m.findDoneLocked(rawURL); d != nil {
			dupName = d.Name
		}
		j.Status = StatusPending
		j.pend = &pendingInfo{
			probing: false,
			suggest: name,
			dupName: dupName,
		}
		m.jobs = append(m.jobs, j)
		return j.viewLocked(), true, nil
	}

	if err := m.activateBrowserStreamLocked(j); err != nil {
		delete(m.streamsLocked(), j.ID)
		return JobView{}, false, err
	}
	m.jobs = append(m.jobs, j)
	m.saveHistoryLocked()
	return j.viewLocked(), false, nil
}


// activateBrowserStreamLocked opens the .part file in j.Dir and transitions j
// into StatusDownloading so chunks can be written straight to disk.
func (m *Manager) activateBrowserStreamLocked(j *Job) error {
	sess := m.streamsLocked()[j.ID]
	if sess == nil {
		return errors.New("stream session not found")
	}
	sess.mu.Lock()
	defer sess.mu.Unlock()
	if sess.cancelled {
		return errors.New("download was cancelled")
	}
	name := sanitizeName(firstNonEmpty(j.Want, j.Name, "telegram_video.mp4"))
	if name == "" {
		name = "telegram_video.mp4"
	}
	j.Name = name
	j.Want = name
	if j.Dir == "" {
		j.Dir = m.settings.dirForCategory(m.settings.categoryOf(name))
	}
	if err := os.MkdirAll(j.Dir, 0755); err != nil {
		return errors.New("cannot use download folder: " + err.Error())
	}
	partPath := filepath.Join(j.Dir, fmt.Sprintf(".bddm-stream-%s.part", j.ID))
	f, err := os.OpenFile(partPath, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0644)
	if err != nil {
		return errors.New("cannot create file: " + err.Error())
	}
	sess.partPath = partPath
	sess.f = f
	sess.written = 0
	sess.touched = time.Now()
	sess.sampleAt = time.Now()
	sess.sampleBytes = 0

	j.Status = StatusDownloading
	j.Started = time.Now()
	j.done.Store(0)
	j.Done = 0
	j.liveMu.Lock()
	j.xferStart = time.Now()
	j.xferFrom = 0
	j.speed = 0
	j.liveMu.Unlock()

	j.cancel = func() {
		sess.mu.Lock()
		sess.cancelled = true
		sess.closeAndRemovePart()
		sess.mu.Unlock()
	}
	return nil
}

// cancelBrowserStreamLocked marks a stream session cancelled and removes its
// .part file if open. Caller holds m.mu.
func (m *Manager) cancelBrowserStreamLocked(id string) {
	sess := m.streamsLocked()[id]
	if sess == nil {
		return
	}
	sess.mu.Lock()
	sess.cancelled = true
	sess.closeAndRemovePart()
	sess.mu.Unlock()
	delete(m.streamsLocked(), id)
}

// StreamState reports the current state of a browser stream session.
func (m *Manager) StreamState(id string) (StreamStateView, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	j := m.findLocked(id)
	sess := m.streamsLocked()[id]
	if j == nil {
		return StreamStateView{ID: id, Status: "cancelled", Cancelled: true}, nil
	}
	cancelled := j.Removed
	if sess != nil {
		sess.mu.Lock()
		if sess.cancelled {
			cancelled = true
		}
		sess.mu.Unlock()
	}
	status := strings.ToLower(j.Status)
	if cancelled && status != "done" {
		status = "cancelled"
	}
	return StreamStateView{
		ID:        j.ID,
		Status:    status,
		Done:      j.done.Load(),
		Size:      j.Size,
		Cancelled: cancelled,
		Name:      j.Name,
		Dir:       j.Dir,
	}, nil
}

// StreamChunk appends a chunk of bytes at the given offset straight to disk.
// Retried chunks with an already-written offset are handled idempotently.
func (m *Manager) StreamChunk(id string, offset, total int64, data []byte) (int64, bool, error) {
	m.mu.Lock()
	sess := m.streamsLocked()[id]
	j := m.findLocked(id)
	m.mu.Unlock()

	if sess == nil || j == nil {
		return 0, true, nil
	}

	sess.mu.Lock()
	defer sess.mu.Unlock()
	if sess.cancelled || sess.finished {
		return sess.written, true, nil
	}
	if sess.f == nil {
		return 0, false, errors.New("stream is not active yet")
	}
	if offset < 0 {
		return sess.written, false, errors.New("invalid chunk offset")
	}
	if offset > sess.written {
		return sess.written, false, fmt.Errorf("unexpected chunk offset %d (expected %d)", offset, sess.written)
	}
	// Idempotent retry: skip any bytes we already wrote.
	if offset < sess.written {
		skip := sess.written - offset
		if skip >= int64(len(data)) {
			return sess.written, false, nil
		}
		data = data[skip:]
	}
	if len(data) > 0 {
		n, err := sess.f.Write(data)
		if err != nil {
			return sess.written, false, err
		}
		sess.written += int64(n)
	}
	now := time.Now()
	sess.touched = now

	// Update job progress, total size and live speed/ETA.
	j.done.Store(sess.written)
	m.mu.Lock()
	j.Done = sess.written
	if total > 0 && (j.Size == 0 || total > j.Size) {
		j.Size = total
	}
	m.mu.Unlock()

	if el := now.Sub(sess.sampleAt).Seconds(); el >= 0.4 {
		inst := float64(sess.written-sess.sampleBytes) / el
		j.liveMu.Lock()
		if j.speed <= 0 {
			j.speed = inst
		} else {
			j.speed = j.speed*0.6 + inst*0.4
		}
		j.liveMu.Unlock()
		sess.sampleAt = now
		sess.sampleBytes = sess.written
	}
	return sess.written, false, nil
}

// StreamFinish flushes the .part file, atomically moves it to its final unique
// filename in the destination folder, and marks the download Done.
func (m *Manager) StreamFinish(id string, reportedSize int64) (JobView, error) {
	m.mu.Lock()
	sess := m.streamsLocked()[id]
	j := m.findLocked(id)
	m.mu.Unlock()

	if sess == nil || j == nil {
		return JobView{}, errors.New("stream session not found")
	}

	sess.mu.Lock()
	if sess.cancelled {
		sess.mu.Unlock()
		return JobView{}, errors.New("download was cancelled")
	}
	if sess.finished {
		sess.mu.Unlock()
		m.mu.Lock()
		defer m.mu.Unlock()
		return j.viewLocked(), nil
	}
	if sess.f == nil {
		sess.mu.Unlock()
		return JobView{}, errors.New("stream was never started")
	}
	if err := sess.f.Sync(); err != nil {
		_ = sess.f.Close()
		sess.f = nil
		sess.mu.Unlock()
		return JobView{}, err
	}
	if err := sess.f.Close(); err != nil {
		sess.f = nil
		sess.mu.Unlock()
		return JobView{}, err
	}
	sess.f = nil
	partPath := sess.partPath
	finalSize := sess.written
	if fi, err := os.Stat(partPath); err == nil {
		finalSize = fi.Size()
	}
	if finalSize == 0 && reportedSize > 0 {
		finalSize = reportedSize
	}
	sess.finished = true
	sess.mu.Unlock()

	m.mu.Lock()
	defer m.mu.Unlock()

	base := sanitizeName(firstNonEmpty(j.Name, j.Want, "telegram_video.mp4"))
	ext := filepath.Ext(base)
	stem := strings.TrimSuffix(base, ext)
	if stem == "" {
		stem = "telegram_video"
	}
	finalName, err := moveToFreeName(partPath, j.Dir, stem, ext)
	if err != nil {
		_ = os.Remove(partPath)
		j.Status = StatusError
		j.Error = "could not save file: " + err.Error()
		j.cancel = nil
		delete(m.streamsLocked(), id)
		m.saveHistoryLocked()
		return JobView{}, err
	}

	j.Name = finalName
	j.Size = finalSize
	j.Done = finalSize
	j.done.Store(finalSize)
	j.Status = StatusDone
	j.Finished = time.Now()
	j.Error = ""
	j.cancel = nil
	j.liveMu.Lock()
	j.speed = 0
	j.liveMu.Unlock()
	delete(m.streamsLocked(), id)
	m.saveHistoryLocked()
	m.announceLocked("Download complete", j.Name, "done")
	return j.viewLocked(), nil
}

// moveToFreeName atomically renames src into dir as stem+ext (or "stem (1)"+ext, ...)
// without overwriting an existing file.
func moveToFreeName(src, dir, stem, ext string) (string, error) {
	for i := 0; i < 1000; i++ {
		name := numberedName(stem+ext, i)
		dst := filepath.Join(dir, name)
		if _, err := os.Stat(dst); err == nil {
			continue
		}
		if err := os.Rename(src, dst); err == nil {
			return name, nil
		} else if !os.IsExist(err) {
			// On Windows, Rename fails if dst was created concurrently; re-check.
			if _, serr := os.Stat(dst); serr == nil {
				continue
			}
			return "", err
		}
	}
	return "", errors.New("could not find a free file name")
}

// StreamCancel aborts an in-progress or pending browser stream and removes its
// temporary .part file.
func (m *Manager) StreamCancel(id, errMsg string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.cancelBrowserStreamLocked(id)
	j := m.findLocked(id)
	if j == nil || j.Status == StatusDone {
		return nil
	}
	j.pend = nil
	j.cancel = nil
	errMsg = strings.TrimSpace(errMsg)
	if errMsg != "" {
		j.Status = StatusError
		j.Error = errMsg
	} else {
		j.Removed = true
		j.Status = StatusPaused
	}
	m.saveHistoryLocked()
	return nil
}
