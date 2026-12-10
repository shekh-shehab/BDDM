package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
)

// Item 190: Instagram stories whose video and sound are separate DASH
// tracks. The extension sends the video track as the link and the audio
// track as audioUrl; after the video is downloaded, BDDM downloads the
// audio and joins both into the video file with ffmpeg (no re-encoding).

// cleanMediaURL: an http(s) link, or "".
func cleanMediaURL(raw string) string {
	raw = strings.TrimSpace(raw)
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return ""
	}
	return raw
}

const storyAudioMax = 200 << 20

func (m *Manager) joinSeparateAudio(ctx context.Context, j *Job) error {
	m.mu.Lock()
	audioURL := j.AudioURL
	video := filepath.Join(j.Dir, j.Name)
	hdr := j.browserHeaders()
	m.mu.Unlock()
	if audioURL == "" {
		return nil
	}
	ff := m.tools.Find("ffmpeg")
	if ff == "" {
		return errors.New("the video was downloaded without its sound: ffmpeg is missing (open Settings to install it)")
	}
	j.setMessage("Downloading the sound...")
	audio := video + ".bddm-audio"
	defer os.Remove(audio)
	if err := m.downloadWhole(ctx, audioURL, audio, hdr); err != nil {
		return fmt.Errorf("the video was downloaded, but not its sound: %w", err)
	}
	j.setMessage("Joining video and sound...")
	ext := filepath.Ext(video)
	tmp := strings.TrimSuffix(video, ext) + ".bddm-join.mp4"
	_ = os.Remove(tmp)
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin", "-y",
		"-i", video, "-i", audio,
		"-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-movflags", "+faststart", tmp}
	if err := m.runFFmpegCopy(ctx, ff, args); err != nil {
		_ = os.Remove(tmp)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		// What ffmpeg said (no cookies or links in it) helps to see why.
		log.Printf("[%s] joining video and sound failed: %v", j.displayName(), err)
		return errors.New("the video was downloaded, but BDDM could not join its sound")
	}
	if err := os.Rename(tmp, video); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("joined, but could not rename the file: %w", err)
	}
	if st, err := os.Stat(video); err == nil {
		m.mu.Lock()
		j.Size = st.Size()
		m.mu.Unlock()
		j.done.Store(st.Size())
	}
	return nil
}

// downloadWhole saves a whole link to path with the browser's headers.
func (m *Manager) downloadWhole(ctx context.Context, rawURL, path string, hdr reqHeaders) error {
	req, err := newRequest(ctx, http.MethodGet, rawURL, hdr)
	if err != nil {
		return err
	}
	resp, err := m.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK && resp.StatusCode != http.StatusPartialContent {
		return fmt.Errorf("the server answered HTTP %d", resp.StatusCode)
	}
	f, err := os.Create(path)
	if err != nil {
		return err
	}
	n, err := io.Copy(f, io.LimitReader(resp.Body, storyAudioMax+1))
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err == nil && n > storyAudioMax {
		err = errors.New("the sound file is too big")
	}
	return err
}
