package main

import (
	"encoding/json"
	"flag"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

const testMagnet = "magnet:?xt=urn:btih:c12fe1c06bba254a9dc9f519b335aa7c1367a88a&dn=Ubuntu+24.04&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=udp%3A%2F%2Fopen.demonii.com%3A1337"

func TestMagnetCommand(t *testing.T) {
	got := magnetCommand(`C:\Users\Some One\AppData\Local\Programs\BDDM\BDDM.exe`)
	want := `"C:\Users\Some One\AppData\Local\Programs\BDDM\BDDM.exe" -protocol -- "%1"`
	if got != want {
		t.Fatalf("magnetCommand = %s\nwant %s", got, want)
	}
	if exe := commandExe(got); exe != `C:\Users\Some One\AppData\Local\Programs\BDDM\BDDM.exe` {
		t.Fatalf("commandExe = %q", exe)
	}
	if !isBDDMCommand(got) {
		t.Fatal("our own command must be recognised as BDDM's")
	}
}

func TestCommandExe(t *testing.T) {
	cases := map[string]string{
		`"C:\Program Files\qBittorrent\qbittorrent.exe" "%1"`: `C:\Program Files\qBittorrent\qbittorrent.exe`,
		`C:\Apps\Tor rent\app.exe "%1"`:                       `C:\Apps\Tor rent\app.exe`,
		`app.exe %1`:                                          `app.exe`,
		`notepad %1`:                                          `notepad`,
		``:                                                    ``,
		`   `:                                                 ``,
	}
	for in, want := range cases {
		if got := commandExe(in); got != want {
			t.Errorf("commandExe(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestIsBDDMCommand(t *testing.T) {
	yes := []string{
		`"C:\Users\a\AppData\Local\Programs\BDDM\BDDM.exe" "%1"`,
		`"D:\old\bddm.exe" -protocol -- "%1"`,
		`C:\BDDM\BDDM.exe "%1"`,
	}
	no := []string{
		`"C:\Program Files\qBittorrent\qbittorrent.exe" "%1"`,
		`"C:\Tools\BDDM-helper.exe" "%1"`,
		`"C:\Tools\NotBDDM.exe" "%1"`,
		``,
	}
	for _, c := range yes {
		if !isBDDMCommand(c) {
			t.Errorf("%q should be BDDM", c)
		}
	}
	for _, c := range no {
		if isBDDMCommand(c) {
			t.Errorf("%q should not be BDDM", c)
		}
	}
}

func TestMayTakeMagnetHandler(t *testing.T) {
	qb := `"C:\Program Files\qBittorrent\qbittorrent.exe" "%1"`
	ours := magnetCommand(`C:\x\BDDM.exe`)
	cases := []struct {
		name         string
		existing, uc string
		want         bool
	}{
		{"nothing registered", "", "", true},
		{"blank values", "  ", "  ", true},
		{"older BDDM", `"D:\old\BDDM.exe" "%1"`, "", true},
		{"our own", ours, "", true},
		{"another app has it", qb, "", false},
		{"user chose another app", "", "qBittorrent.Magnet", false},
		{"user chose another app, key is ours", ours, "uTorrent.Magnet", false},
		{"user chose BDDM", ours, "BDDM.Magnet", true},
	}
	for _, c := range cases {
		if got := mayTakeMagnetHandler(c.existing, c.uc); got != c.want {
			t.Errorf("%s: got %v, want %v", c.name, got, c.want)
		}
	}
}

func TestMagnetRegistryEntries(t *testing.T) {
	exe := `C:\Users\a\AppData\Local\Programs\BDDM\BDDM.exe`
	find := func(vals []regValue, key, name string) (string, bool) {
		for _, v := range vals {
			if v.Key == key && v.Name == name {
				return v.Value, true
			}
		}
		return "", false
	}
	h := magnetHandlerEntries(exe)
	if v, ok := find(h, `Software\Classes\magnet`, "URL Protocol"); !ok || v != "" {
		t.Errorf("URL Protocol missing or not empty: %q %v", v, ok)
	}
	if v, _ := find(h, `Software\Classes\magnet\shell\open\command`, ""); v != magnetCommand(exe) {
		t.Errorf("magnet command = %q", v)
	}
	if v, _ := find(h, `Software\Classes\magnet\DefaultIcon`, ""); v != `"`+exe+`",0` {
		t.Errorf("icon = %q", v)
	}
	p := magnetProgIDEntries(exe)
	if v, _ := find(p, `Software\Classes\BDDM.Magnet\shell\open\command`, ""); v != magnetCommand(exe) {
		t.Errorf("ProgID command = %q", v)
	}
	if v, _ := find(p, magnetCapabilitiesPath+`\URLAssociations`, "magnet"); v != "BDDM.Magnet" {
		t.Errorf("URLAssociations magnet = %q", v)
	}
	if v, _ := find(p, magnetRegisteredApps, "BDDM"); v != magnetCapabilitiesPath {
		t.Errorf("RegisteredApplications = %q", v)
	}
	// The ProgID entries must not touch the plain magnet key.
	for _, v := range p {
		if strings.HasPrefix(v.Key, `Software\Classes\magnet`) {
			t.Errorf("ProgID entries must not write %s", v.Key)
		}
	}
}

// The installer writes the same registry entries as the app.
func TestInstallerRegistersMagnet(t *testing.T) {
	b, err := os.ReadFile("installer/BDDM.nsi")
	if err != nil {
		t.Fatal(err)
	}
	nsi := string(b)
	for _, want := range []string{
		`Software\Classes\magnet\shell\open\command`,
		`!define MAGNET_PROGID "BDDM.Magnet"`,
		`Software\Classes\${MAGNET_PROGID}\shell\open\command`,
		`"$INSTDIR\BDDM.exe" -protocol -- "%1"`,
		`URL Protocol`,
		`Software\BDDM\Capabilities`,
		`Software\RegisteredApplications`,
		`DeleteRegKey HKCU "Software\Classes\${MAGNET_PROGID}"`,
	} {
		if !strings.Contains(nsi, want) {
			t.Errorf("installer/BDDM.nsi does not contain %s", want)
		}
	}
	if got := magnetCommand(`$INSTDIR\BDDM.exe`); !strings.Contains(nsi, got) {
		t.Errorf("installer command differs from the app's: %s", got)
	}
	if magnetProgID != "BDDM.Magnet" {
		t.Errorf("ProgID %s differs from the installer's", magnetProgID)
	}
}

func TestProtocolMagnets(t *testing.T) {
	// What Go sees for: BDDM.exe -protocol -- "magnet:?xt=...&dn=..."
	fs := flag.NewFlagSet("bddm", flag.ContinueOnError)
	protocol := fs.Bool("protocol", false, "")
	if err := fs.Parse([]string{"-protocol", "--", testMagnet}); err != nil {
		t.Fatal(err)
	}
	if !*protocol {
		t.Fatal("-protocol not set")
	}
	got := protocolMagnets(fs.Args())
	if len(got) != 1 || got[0] != testMagnet {
		t.Fatalf("protocolMagnets = %v", got)
	}
	if !strings.Contains(got[0], "&dn=Ubuntu+24.04&tr=") {
		t.Fatal("the & parts of the link were lost")
	}
}

func TestProtocolMagnetsIgnoresInjectedArguments(t *testing.T) {
	// A link with a quote in it can split into extra arguments. Only the
	// magnet link is used; options and other links are dropped.
	args := []string{"magnet:?xt=urn:btih:abc", "-window=http://evil.example/", "http://evil.example/a.exe"}
	got := protocolMagnets(args)
	if len(got) != 1 || got[0] != "magnet:?xt=urn:btih:abc" {
		t.Fatalf("got %v", got)
	}
	if protocolMagnets([]string{"http://example.com/a.zip", "C:\\a.torrent"}) != nil {
		t.Fatal("only magnet links are taken")
	}
	if protocolMagnets(nil) != nil || protocolMagnets([]string{"", "  "}) != nil {
		t.Fatal("empty input must give nothing")
	}
	if got := protocolMagnets([]string{"  MAGNET:?xt=urn:btih:abc  "}); len(got) != 1 || got[0] != "MAGNET:?xt=urn:btih:abc" {
		t.Fatalf("upper case scheme / spaces: %v", got)
	}
	if protocolMagnets([]string{"magnet:?xt=" + strings.Repeat("a", 40000)}) != nil {
		t.Fatal("a huge link must be ignored")
	}
}

func TestHasTorrentArg(t *testing.T) {
	if !hasTorrentArg([]string{testMagnet}) || !hasTorrentArg([]string{"/tmp/a.torrent"}) {
		t.Fatal("magnet and .torrent are torrent arguments")
	}
	if hasTorrentArg([]string{"https://example.com/a.zip"}) || hasTorrentArg(nil) {
		t.Fatal("a plain link is not")
	}
}

// A second launch passes the magnet link to the running BDDM unchanged.
func TestSendToRunningKeepsMagnet(t *testing.T) {
	var got AddRequest
	var path string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		path = r.URL.Path
		b, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(b, &got)
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true,"torrent":true}`))
	}))
	defer srv.Close()
	if !sendToRunning(srv.URL, testMagnet) {
		t.Fatal("sendToRunning reported a failure")
	}
	if path != "/api/add" || got.URL != testMagnet {
		t.Fatalf("path %q, url %q", path, got.URL)
	}
	if sendToRunning("http://127.0.0.1:1", testMagnet) {
		t.Fatal("an unreachable BDDM must report a failure")
	}
	bad := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(400) }))
	defer bad.Close()
	if sendToRunning(bad.URL, testMagnet) {
		t.Fatal("a 400 answer must report a failure")
	}
}

// A magnet link reaches the Add torrent window from the three ways it can
// arrive: pasted/second launch (/api/add), the browser extension (/add), and
// the installer's file list.
func TestMagnetOpensAddTorrentWindow(t *testing.T) {
	t.Setenv("DISPLAY", "")
	t.Setenv("WAYLAND_DISPLAY", "")
	m, _ := newTestManager(t, 1)
	srv := httptest.NewServer(newServer(m, "0", func() {}, nil))
	defer srv.Close()

	for _, c := range []struct{ path, origin string }{
		{"/api/add", ""},
		{"/add", "chrome-extension://abcdefghijklmnop"},
		{"/add", "moz-extension://1234-5678"},
	} {
		body, _ := json.Marshal(AddRequest{URL: testMagnet, Force: true})
		req, _ := http.NewRequest("POST", srv.URL+c.path, strings.NewReader(string(body)))
		req.Header.Set("Content-Type", "application/json")
		if c.origin != "" {
			req.Header.Set("Origin", c.origin)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		var out map[string]any
		_ = json.NewDecoder(resp.Body).Decode(&out)
		resp.Body.Close()
		win, _ := out["window"].(string)
		if resp.StatusCode != 200 || out["torrent"] != true || !strings.Contains(win, "/torrent.html?id=") {
			t.Fatalf("%s from %q: HTTP %d %v", c.path, c.origin, resp.StatusCode, out)
		}
	}
}

func TestMagnetCatcherInExtensionFiles(t *testing.T) {
	out, err := exec.Command("node", filepath.Join("extension", "magnet_catch_test.js")).CombinedOutput()
	if err != nil {
		t.Fatalf("magnet_catch_test.js: %v\n%s", err, out)
	}
	for _, f := range []string{"base", "chromium", "firefox"} {
		b, err := os.ReadFile(filepath.Join("extension", "manifests", f+".json"))
		if err != nil {
			t.Fatal(err)
		}
		if f != "base" && !strings.Contains(string(b), `"magnet_catch.js"`) {
			t.Errorf("%s.json does not load magnet_catch.js", f)
		}
	}
	b, _ := os.ReadFile(filepath.Join("extension", "build.py"))
	if !strings.Contains(string(b), `"magnet_catch.js"`) {
		t.Error("build.py does not copy magnet_catch.js")
	}
}
