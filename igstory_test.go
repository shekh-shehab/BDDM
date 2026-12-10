package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func TestCleanMediaURL(t *testing.T) {
	for in, want := range map[string]string{
		"https://scontent.cdninstagram.com/a.mp4?x=1": "https://scontent.cdninstagram.com/a.mp4?x=1",
		" blob:https://www.instagram.com/x ":          "",
		"file:///c:/a.mp4":                            "",
		"":                                            "",
	} {
		if got := cleanMediaURL(in); got != want {
			t.Errorf("%q: got %q", in, got)
		}
	}
}

// Item 190: a video track and a separate audio track are downloaded and
// joined into one MP4 with sound.
func TestJoinSeparateAudio(t *testing.T) {
	ff, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg not installed")
	}
	dir := t.TempDir()
	v := filepath.Join(dir, "v.mp4")
	a := filepath.Join(dir, "a.mp4")
	if out, err := exec.Command(ff, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=160x240:rate=15:duration=2",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+frag_keyframe+empty_moov", v).CombinedOutput(); err != nil {
		t.Fatalf("video: %v %s", err, out)
	}
	if out, err := exec.Command(ff, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
		"-c:a", "aac", "-movflags", "+frag_keyframe+empty_moov", a).CombinedOutput(); err != nil {
		t.Fatalf("audio: %v %s", err, out)
	}
	vb, _ := os.ReadFile(v)
	ab, _ := os.ReadFile(a)
	var gotCookie string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotCookie = r.Header.Get("Cookie")
		w.Header().Set("Content-Type", "audio/mp4")
		w.Write(ab)
	}))
	defer srv.Close()

	m, _ := newTestManager(t, 4)
	out := filepath.Join(dir, "Instagram story 1.mp4")
	if err := os.WriteFile(out, vb, 0644); err != nil {
		t.Fatal(err)
	}
	j := &Job{URL: "https://scontent.cdninstagram.com/v.mp4", Dir: dir, Name: "Instagram story 1.mp4",
		AudioURL: srv.URL + "/a.mp4", Cookie: "sessionid=s"}
	if err := m.joinSeparateAudio(context.Background(), j); err != nil {
		t.Fatalf("join: %v", err)
	}
	if gotCookie != "sessionid=s" {
		t.Errorf("audio request cookie: %q", gotCookie)
	}
	probe, err := exec.Command(ff, "-hide_banner", "-i", out).CombinedOutput()
	s := string(probe)
	if err != nil && !strings.Contains(s, "At least one output file must be specified") {
		t.Logf("probe: %v", err)
	}
	if !strings.Contains(s, "Video:") || !strings.Contains(s, "Audio:") {
		t.Fatalf("joined file lacks a track:\n%s", s)
	}
	if _, err := os.Stat(out + ".bddm-audio"); err == nil {
		t.Error("temporary audio file left behind")
	}
}

func TestAddKeepsAudioURL(t *testing.T) {
	m, _ := newTestManager(t, 4)
	v, err := m.Add(AddRequest{URL: "https://scontent.cdninstagram.com/v.mp4", Filename: "Instagram story 5.mp4",
		AudioURL: "https://scontent.cdninstagram.com/a.mp4"})
	if err != nil {
		t.Fatal(err)
	}
	m.mu.Lock()
	j := m.findLocked(v.ID)
	got := j.AudioURL
	m.mu.Unlock()
	if got != "https://scontent.cdninstagram.com/a.mp4" {
		t.Fatalf("audio url: %q", got)
	}
}
