package main

import (
	"strings"
	"testing"
)

// Item 189: yt-dlp's error on Windows when Chrome, Edge or Brave is open.
const ytCookieLockErr = "Could not copy Chrome cookie database. See  https://github.com/yt-dlp/yt-dlp/issues/7271  for more info"

func withCookiesBrowser(t *testing.T, b string) {
	t.Helper()
	old, _ := cookiesBrowser.Load().(string)
	cookiesBrowser.Store(b)
	t.Cleanup(func() { cookiesBrowser.Store(old) })
}

func argValue(args []string, flag string) (string, bool) {
	for i, a := range args {
		if a == flag && i+1 < len(args) {
			return args[i+1], true
		}
	}
	return "", false
}

// The extension sent the page's cookies: yt-dlp uses them and does not
// try to copy the locked cookie database of an open Chromium browser.
func TestBaseArgsSkipsLockedBrowserWhenExtensionSentCookies(t *testing.T) {
	m, _ := newTestManager(t, 4)
	for _, b := range []string{"chrome", "edge", "brave"} {
		withCookiesBrowser(t, b)
		j := &Job{URL: "https://www.instagram.com/reel/abc/", Kind: "video", Cookie: "sessionid=s1"}
		j.applyBrowser(AddRequest{Cookies: []hostCookie{{Name: "csrftoken", Value: "c1", Domain: ".instagram.com", Path: "/"}}})
		args, done := m.baseArgs(j)
		if _, ok := argValue(args, "--cookies"); !ok {
			t.Errorf("%s: no cookie file: %q", b, args)
		}
		if _, ok := argValue(args, "--cookies-from-browser"); ok {
			t.Errorf("%s: still reads the browser: %q", b, args)
		}
		done()
	}
}

// No cookies from the extension (a pasted link): the chosen browser is
// still read, as before.
func TestBaseArgsReadsBrowserWithoutExtensionCookies(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "brave")
	j := &Job{URL: "https://www.instagram.com/reel/abc/", Kind: "video"}
	args, done := m.baseArgs(j)
	defer done()
	if v, _ := argValue(args, "--cookies-from-browser"); v != "brave" {
		t.Fatalf("args: %q", args)
	}
}

// Firefox does not lock its cookies: unchanged (both are passed).
func TestBaseArgsFirefoxUnchanged(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "firefox")
	j := &Job{URL: "https://www.instagram.com/reel/abc/", Kind: "video", Cookie: "sessionid=s1"}
	args, done := m.baseArgs(j)
	defer done()
	if v, _ := argValue(args, "--cookies-from-browser"); v != "firefox" {
		t.Errorf("args: %q", args)
	}
	if _, ok := argValue(args, "--cookies"); !ok {
		t.Errorf("no cookie file: %q", args)
	}
}

func TestSkipBrowserCookies(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "")
	j := &Job{URL: "https://www.youtube.com/watch?v=dQw4w9WgXcQ", Kind: "video"}
	if skipBrowserCookies(j, ytCookieLockErr) {
		t.Fatal("setting off: nothing to skip")
	}
	withCookiesBrowser(t, "chrome")
	if skipBrowserCookies(j, "HTTP Error 404: Not Found") {
		t.Fatal("other errors are not cookie errors")
	}
	args, done := m.baseArgs(j)
	done()
	if v, _ := argValue(args, "--cookies-from-browser"); v != "chrome" {
		t.Fatalf("before: %q", args)
	}
	if !skipBrowserCookies(j, ytCookieLockErr) {
		t.Fatal("lock error: should retry")
	}
	if skipBrowserCookies(j, ytCookieLockErr) {
		t.Fatal("only one retry")
	}
	args, done = m.baseArgs(j)
	done()
	if _, ok := argValue(args, "--cookies-from-browser"); ok {
		t.Fatalf("after: %q", args)
	}
	if !isBrowserCookieLock(friendlyVideoError(ytCookieLockErr)) {
		t.Fatal("the friendly message must still be recognised")
	}
}

func TestFriendlyCookieLockMessage(t *testing.T) {
	withCookiesBrowser(t, "brave")
	got := friendlyVideoError(ytCookieLockErr)
	if !strings.Contains(got, "Close Brave fully") || strings.Contains(got, "7271") {
		t.Fatalf("message: %q", got)
	}
}

// End to end with a fake yt-dlp that fails like the real one whenever it
// is asked to read the browser: the video details still load.
func TestRunJSONRetriesWithoutLockedBrowser(t *testing.T) {
	m, _ := newTestManager(t, 4)
	withCookiesBrowser(t, "brave")
	writeFakeTool(t, m, "yt-dlp", `for a in "$@"; do
  if [ "$a" = "--cookies-from-browser" ]; then echo "ERROR: `+ytCookieLockErr+`" >&2; exit 1; fi
done
echo '{"id":"x1","title":"Clip"}'
`)
	j := &Job{URL: "https://example.com/watch/1", Kind: "video"}
	data, err := m.runJSON(j, "--no-playlist")
	if err != nil {
		t.Fatalf("runJSON: %v", err)
	}
	if data["id"] != "x1" {
		t.Fatalf("data: %v", data)
	}
	if !j.noBrowserCookies.Load() {
		t.Fatal("the job should remember to skip the browser")
	}
}
