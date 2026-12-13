package main

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// Item 198: yt-dlp's error on Windows when Chrome, Edge or Brave encrypt
// their cookies (App-Bound Encryption).
const ytDPAPIErr = "Failed to decrypt with DPAPI. See  https://github.com/yt-dlp/yt-dlp/issues/10927  for more info"

func TestDPAPICookieErrorDetection(t *testing.T) {
	for _, msg := range []string{
		ytDPAPIErr,
		"ERROR: Failed to decrypt with DPAPI.",
		"failed to decrypt the cipher text with DPAPI",
		"Could not decrypt cookies: App-Bound Encryption",
		msgBrowserCookiesEncryptedHelp(),
	} {
		if !isBrowserCookieDPAPI(msg) || !isBrowserCookieError(msg) {
			t.Errorf("not detected: %q", msg)
		}
		if isBrowserCookieLock(msg) {
			t.Errorf("DPAPI error taken for the open-browser error: %q", msg)
		}
	}
	for _, msg := range []string{ytCookieLockErr, "HTTP Error 404: Not Found", "unable to download video data: HTTP Error 403: Forbidden", "dpapi"} {
		if isBrowserCookieDPAPI(msg) {
			t.Errorf("wrongly detected as DPAPI: %q", msg)
		}
	}
	if !isBrowserCookieError(ytCookieLockErr) {
		t.Error("the open-browser error must still be a cookie error")
	}
}

func TestSkipBrowserCookiesOnDPAPI(t *testing.T) {
	withCookiesBrowser(t, "")
	j := &Job{URL: "https://www.youtube.com/watch?v=x", Kind: "video"}
	if skipBrowserCookies(j, ytDPAPIErr) {
		t.Fatal("setting off: nothing to skip")
	}
	withCookiesBrowser(t, "brave")
	if !skipBrowserCookies(j, ytDPAPIErr) {
		t.Fatal("DPAPI error: should retry without the browser")
	}
	if !j.noBrowserCookies.Load() || !j.browserCookiesEncrypted.Load() {
		t.Fatal("the job should remember that the browser's cookies were encrypted")
	}
	if skipBrowserCookies(j, ytDPAPIErr) {
		t.Fatal("only one retry")
	}
	// The download path sees the message after friendlyVideoError.
	j2 := &Job{URL: "https://example.com/v", Kind: "video"}
	if !skipBrowserCookies(j2, friendlyVideoError(ytDPAPIErr)) {
		t.Fatal("the friendly DPAPI message must still be recognised")
	}
}

func checkEncryptedMessage(t *testing.T, got string) {
	t.Helper()
	for _, want := range []string{"encrypt", "Windows", "BDDM extension", "Firefox", "Off"} {
		if !strings.Contains(got, want) {
			t.Errorf("message %q lacks %q", got, want)
		}
	}
	for _, bad := range []string{"10927", "github.com", "DPAPI", "browser is open"} {
		if strings.Contains(got, bad) {
			t.Errorf("message %q contains %q", got, bad)
		}
	}
}

func TestFriendlyDPAPIMessage(t *testing.T) {
	withCookiesBrowser(t, "brave")
	got := friendlyVideoError(ytDPAPIErr)
	checkEncryptedMessage(t, got)
	if !strings.Contains(got, "Brave's cookies") {
		t.Errorf("message should name Brave: %q", got)
	}
	reason, fix := explainError(got)
	if reason != got || !strings.Contains(fix, "extension") {
		t.Errorf("explainError(%q) = %q, %q", got, reason, fix)
	}
	reason, fix = explainError(ytDPAPIErr)
	if strings.Contains(fix, "video tools (install") {
		t.Errorf("raw DPAPI error got the tool fix: %q", fix)
	}
	// The open-browser message is unchanged.
	if got := friendlyVideoError(ytCookieLockErr); !strings.Contains(got, "Close Brave fully") {
		t.Errorf("lock message changed: %q", got)
	}
}

// fakeCookieTool writes a fake yt-dlp that fails with the DPAPI error when
// asked to read the browser, logs its arguments, and otherwise runs ok.
func fakeCookieTool(t *testing.T, m *Manager, logPath, okBody, failAfter string) {
	t.Helper()
	writeFakeTool(t, m, "yt-dlp", `echo "$@" >> `+logPath+`
for a in "$@"; do
  if [ "$a" = "--cookies-from-browser" ]; then echo "ERROR: `+ytDPAPIErr+`" >&2; exit 1; fi
done
`+okBody+failAfter)
}

func argLog(t *testing.T, p string) []string {
	t.Helper()
	b, _ := os.ReadFile(p)
	var out []string
	for _, l := range strings.Split(strings.TrimSpace(string(b)), "\n") {
		if l != "" {
			out = append(out, l)
		}
	}
	return out
}

func TestProbeRetriesWithoutDPAPIBrowser(t *testing.T) {
	for _, u := range []string{"https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://example.com/watch/1"} {
		m, _ := newTestManager(t, 4)
		withCookiesBrowser(t, "chrome")
		logPath := filepath.Join(t.TempDir(), "args.log")
		fakeCookieTool(t, m, logPath, `echo '{"id":"x1","title":"Clip"}'
`, "")
		j := &Job{URL: u, Kind: "video", vpend: &videoPending{}}
		m.probeVideo(j)
		if j.vpend.state != "ready" {
			t.Errorf("%s: state %q, error %q", u, j.vpend.state, j.vpend.err)
		}
		if !j.noBrowserCookies.Load() {
			t.Errorf("%s: the job should skip the browser afterwards", u)
		}
		runs := argLog(t, logPath)
		if len(runs) < 2 || !strings.Contains(runs[0], "--cookies-from-browser chrome") || strings.Contains(runs[len(runs)-1], "--cookies-from-browser") {
			t.Errorf("%s: runs: %q", u, runs)
		}
	}
}

func TestProbeDPAPIThenSignInShowsEncryptedHelp(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "edge")
	logPath := filepath.Join(t.TempDir(), "args.log")
	fakeCookieTool(t, m, logPath, "", `echo "ERROR: [youtube] abc: Sign in to confirm you're not a bot" >&2
exit 1
`)
	j := &Job{URL: "https://www.youtube.com/watch?v=abc", Kind: "video", vpend: &videoPending{}}
	m.probeVideo(j)
	if j.vpend.state != "error" {
		t.Fatalf("state %q", j.vpend.state)
	}
	checkEncryptedMessage(t, j.vpend.err)
}

func TestDownloadRetriesWithoutDPAPIBrowser(t *testing.T) {
	for _, u := range []string{"https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://example.com/watch/1"} {
		m, dl := newTestManager(t, 4)
		withCookiesBrowser(t, "brave")
		logPath := filepath.Join(t.TempDir(), "args.log")
		out := filepath.Join(dl, "clip.mp4")
		fakeCookieTool(t, m, logPath, "echo video > '"+out+"'\necho '"+filePrefix+out+"'\n", "")
		j := &Job{ID: "d1", URL: u, Kind: "video", Dir: dl, Parts: 2, Status: StatusDownloading,
			Video: &VideoOptions{Quality: "best"}, Fast: &FastYT{Off: true}}
		if err := m.runVideo(context.Background(), j); err != nil {
			t.Errorf("%s: download: %v", u, err)
		}
		runs := argLog(t, logPath)
		if len(runs) < 2 || !strings.Contains(runs[0], "--cookies-from-browser brave") || strings.Contains(runs[len(runs)-1], "--cookies-from-browser") {
			t.Errorf("%s: runs: %q", u, runs)
		}
	}
}

func TestDownloadDPAPIThenLoginShowsEncryptedHelp(t *testing.T) {
	m, dl := newTestManager(t, 4)
	withCookiesBrowser(t, "chrome")
	logPath := filepath.Join(t.TempDir(), "args.log")
	fakeCookieTool(t, m, logPath, "", `echo "ERROR: [instagram] abc: Requested content is not available, rate-limit reached or login required" >&2
exit 1
`)
	j := &Job{ID: "d2", URL: "https://www.instagram.com/reel/abc/", Kind: "video", Dir: dl, Parts: 2, Status: StatusDownloading,
		Video: &VideoOptions{Quality: "best"}}
	err := m.runVideo(context.Background(), j)
	if err == nil {
		t.Fatal("want an error")
	}
	checkEncryptedMessage(t, err.Error())
}

func TestProfileListingRetriesWithoutDPAPIBrowser(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "brave")
	logPath := filepath.Join(t.TempDir(), "args.log")
	fakeCookieTool(t, m, logPath, `echo '{"_type":"playlist","entries":[{"url":"https://example.com/v/1","title":"One"}]}'
`, "")
	items, err := m.listYtdlp(context.Background(), AddRequest{URL: "https://example.com/@user"})
	if err != nil || len(items) != 1 {
		t.Fatalf("listYtdlp: %v, %d items", err, len(items))
	}
	runs := argLog(t, logPath)
	if len(runs) != 2 || !strings.Contains(runs[0], "--cookies-from-browser brave") || strings.Contains(runs[1], "--cookies-from-browser") {
		t.Fatalf("runs: %q", runs)
	}

	// gallery-dl too.
	logPath2 := filepath.Join(t.TempDir(), "gdl.log")
	writeFakeTool(t, m, "gallery-dl", `echo "$@" >> `+logPath2+`
for a in "$@"; do
  if [ "$a" = "--cookies-from-browser" ]; then echo "[cookies][error] Failed to decrypt with DPAPI. See https://github.com/yt-dlp/yt-dlp/issues/10927 for more info" >&2; exit 1; fi
done
echo '[[3, "https://example.com/p/1.jpg", {"id": "1", "extension": "jpg"}]]'
`)
	items, _, err = m.listGalleryDL(context.Background(), m.tools.Find("gallery-dl"), AddRequest{URL: "https://example.com/@user"}, "Other")
	if err != nil || len(items) != 1 {
		t.Fatalf("listGalleryDL: %v, %d items", err, len(items))
	}
	runs = argLog(t, logPath2)
	if len(runs) != 2 || !strings.Contains(runs[0], "--cookies-from-browser brave") || strings.Contains(runs[1], "--cookies-from-browser") {
		t.Fatalf("gallery-dl runs: %q", runs)
	}
}

func TestProfileDPAPIErrorIsFriendly(t *testing.T) {
	withCookiesBrowser(t, "chrome")
	got := friendlyProfileError("Other", ytDPAPIErr, false)
	checkEncryptedMessage(t, got)
}
