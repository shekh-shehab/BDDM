package main

import (
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestCategoryOf(t *testing.T) {
	s := defaultSettings()
	s.fix()
	for name, want := range map[string]string{
		"movie.MKV": "Video", "song.mp3": "Audio", "a.pdf": "Documents", "x.tar.gz": "Compressed",
		"setup.exe": "Programs", "p.JPG": "Images", "noext": "Other", "data.xyz": "Other",
	} {
		if got := s.categoryOf(name); got != want {
			t.Errorf("%s: %s, want %s", name, got, want)
		}
	}
	// Edited lists are cleaned; unknown categories are dropped, missing ones come back.
	got := fixCategories([]Category{{Name: "video", Exts: " .MP4, *.xyz;mp4 "}, {Name: "Mine", Exts: "abc"}})
	if len(got) != len(defaultCategories()) || got[0].Exts != "mp4 xyz" {
		t.Fatalf("fixCategories: %+v", got)
	}
}

// Files go to the folder of their type; a folder picked in the "Download
// File Info" window is for that one file only, unless "Remember this folder
// for <Category> files" is ticked.
func TestCategoryFolders(t *testing.T) {
	data := randomData(t, 300<<10)
	fs := &flexServer{}
	fs.set(data, `"v"`)
	srv := httptest.NewServer(fs)
	defer srv.Close()
	m, dl := newTestManager(t, 2)
	videos := filepath.Join(filepath.Dir(dl), "Videos")
	s := m.Settings()
	s.Categories = []Category{{Name: "Video", Exts: "mp4", Dir: videos}}
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}

	j, _ := m.Add(AddRequest{URL: srv.URL + "/clip.mp4", Force: true})
	if v := waitDone(t, m, j.ID, time.Minute); v.Status != StatusDone {
		t.Fatalf("%s: %s", v.Status, v.Error)
	}
	checkFile(t, filepath.Join(videos, "clip.mp4"), data)
	j, _ = m.Add(AddRequest{URL: srv.URL + "/notes.pdf", Force: true})
	waitDone(t, m, j.ID, time.Minute)
	checkFile(t, filepath.Join(dl, "notes.pdf"), data)

	// Confirm window: the suggested folder is the Documents folder (main).
	p, err := m.AddPending(AddRequest{URL: srv.URL + "/book.pdf", Filename: "book.pdf"})
	if err != nil {
		t.Fatal(err)
	}
	pv, _ := m.Pending(p.ID)
	if pv.Category != "Documents" || pv.Dir != dl {
		t.Fatalf("pending: %s %s", pv.Category, pv.Dir)
	}
	docs := filepath.Join(filepath.Dir(dl), "Docs")
	if _, err := m.StartPending(p.ID, "", docs, false, "", false); err != nil {
		t.Fatal(err)
	}
	waitDone(t, m, p.ID, time.Minute)
	checkFile(t, filepath.Join(docs, "book.pdf"), data)
	cur := m.Settings()
	if got := cur.dirFor("next.docx"); got != dl {
		t.Fatalf("folder remembered without the checkbox: %s", got)
	}
	// The next Documents file still goes to the Documents folder (main).
	p, _ = m.AddPending(AddRequest{URL: srv.URL + "/book2.pdf", Filename: "book2.pdf"})
	m.StartPending(p.ID, "", "", false, "", false)
	waitDone(t, m, p.ID, time.Minute)
	checkFile(t, filepath.Join(dl, "book2.pdf"), data)

	// With "Remember this folder for Documents files" ticked, it is saved.
	p, _ = m.AddPending(AddRequest{URL: srv.URL + "/book3.pdf", Filename: "book3.pdf"})
	if _, err := m.StartPending(p.ID, "", docs, false, "", true); err != nil {
		t.Fatal(err)
	}
	waitDone(t, m, p.ID, time.Minute)
	checkFile(t, filepath.Join(docs, "book3.pdf"), data)
	cur = m.Settings()
	if got := cur.dirFor("next.docx"); got != docs {
		t.Fatalf("folder not remembered with the checkbox: %s", got)
	}
	// Without a folder from the window, the type's folder is used.
	p, _ = m.AddPending(AddRequest{URL: srv.URL + "/movie.mp4", Filename: "movie.mp4"})
	m.StartPending(p.ID, "", "", false, "", false)
	waitDone(t, m, p.ID, time.Minute)
	checkFile(t, filepath.Join(videos, "movie.mp4"), data)
	time.Sleep(100 * time.Millisecond) // the settings file is written in the background
}

// setCategoryDir saves a folder for one file type, as the Settings page does.
func setCategoryDir(t *testing.T, m *Manager, cat, dir string) {
	t.Helper()
	s := m.Settings()
	for i := range s.Categories {
		if s.Categories[i].Name == cat {
			s.Categories[i].Dir = dir
		}
	}
	if _, err := m.SetSettings(s); err != nil {
		t.Fatal(err)
	}
}

func categoryDir(m *Manager, cat string) string {
	for _, c := range m.Settings().Categories {
		if c.Name == cat {
			return c.Dir
		}
	}
	return "?"
}

// Download Video window: a folder picked there is for this video only,
// unless "Remember this folder for Video files" is ticked. A Video folder
// saved earlier (for example Desktop) is not reset by itself.
func TestVideoWindowFolderRemember(t *testing.T) {
	m, dl := newTestManager(t, 2)
	if !m.tools.Ready() {
		t.Skip("video tools (yt-dlp, ffmpeg, ffprobe) are not installed")
	}
	desktop := filepath.Join(filepath.Dir(dl), "Desktop")
	other := filepath.Join(filepath.Dir(dl), "Clips")
	setCategoryDir(t, m, "Video", desktop)

	add := func() string {
		m.mu.Lock()
		defer m.mu.Unlock()
		j := &Job{ID: newID(), URL: "https://example.com/v", Name: "Clip", Status: StatusPending, Kind: "video",
			vpend: &videoPending{state: "ready", title: "Clip"}}
		m.jobs = append(m.jobs, j)
		return j.ID
	}

	// Folder changed, checkbox not ticked: this video goes there, the
	// saved Video folder stays Desktop.
	v, err := m.StartVideo(add(), VideoOptions{Quality: "best"}, other, true, false)
	if err != nil {
		t.Fatal(err)
	}
	if v.Dir != other {
		t.Fatalf("this video: %q, want %q", v.Dir, other)
	}
	if got := categoryDir(m, "Video"); got != desktop {
		t.Fatalf("Video folder changed without the checkbox: %q", got)
	}

	// Checkbox ticked: the Video folder becomes the chosen one.
	if _, err := m.StartVideo(add(), VideoOptions{Quality: "best"}, other, true, true); err != nil {
		t.Fatal(err)
	}
	if got := categoryDir(m, "Video"); got != other {
		t.Fatalf("Video folder not remembered with the checkbox: %q", got)
	}
	time.Sleep(100 * time.Millisecond) // the settings file is written in the background
}

// Profile window: same rule for the Video folder.
func TestProfileWindowFolderRemember(t *testing.T) {
	m, dl := newTestManager(t, 2)
	desktop := filepath.Join(filepath.Dir(dl), "Desktop")
	other := filepath.Join(filepath.Dir(dl), "Profiles")
	setCategoryDir(t, m, "Video", desktop)

	add := func() string {
		m.mu.Lock()
		defer m.mu.Unlock()
		if m.profiles == nil {
			m.profiles = map[string]*profileList{}
		}
		p := &profileList{id: newID(), state: "ready", folder: "someone", cancel: func() {},
			items: []MediaItem{{ID: "m1", Kind: "photo", Media: "https://example.com/p.jpg", Ext: "jpg"}}}
		m.profiles[p.id] = p
		return p.id
	}

	res, err := m.StartProfile(add(), []string{"m1"}, other, "", "best", true, false, false)
	if err != nil || res.Added != 1 {
		t.Fatalf("start: %+v %v", res, err)
	}
	if got := categoryDir(m, "Video"); got != desktop {
		t.Fatalf("Video folder changed without the checkbox: %q", got)
	}
	res, err = m.StartProfile(add(), []string{"m1"}, other, "", "best", true, false, true)
	if err != nil || res.Added != 1 {
		t.Fatalf("start: %+v %v", res, err)
	}
	if got := categoryDir(m, "Video"); got != other {
		t.Fatalf("Video folder not remembered with the checkbox: %q", got)
	}
	time.Sleep(100 * time.Millisecond) // the settings file is written in the background
}
