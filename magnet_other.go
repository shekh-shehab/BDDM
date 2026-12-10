//go:build !windows

package main

// ensureMagnetHandler is Windows only.
func ensureMagnetHandler(exe string) error { return nil }

// allowForeground is Windows only.
func allowForeground() {}

// raiseTorrentWindow is Windows only.
func raiseTorrentWindow() {}
