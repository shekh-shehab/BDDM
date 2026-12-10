//go:build windows

package main

import (
	"fmt"
	"log"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/sys/windows/registry"
)

func readRegString(root registry.Key, path, name string) (string, bool) {
	k, err := registry.OpenKey(root, path, registry.QUERY_VALUE)
	if err != nil {
		return "", false
	}
	defer k.Close()
	v, _, err := k.GetStringValue(name)
	if err != nil {
		return "", false
	}
	return v, true
}

func writeRegValues(vals []regValue) error {
	for _, v := range vals {
		k, _, err := registry.CreateKey(registry.CURRENT_USER, v.Key, registry.SET_VALUE)
		if err != nil {
			return fmt.Errorf("%s: %w", v.Key, err)
		}
		err = k.SetStringValue(v.Name, v.Value)
		k.Close()
		if err != nil {
			return fmt.Errorf("%s: %w", v.Key, err)
		}
	}
	return nil
}

// regValuesCurrent is true when every value is already stored as given.
func regValuesCurrent(vals []regValue) bool {
	for _, v := range vals {
		got, ok := readRegString(registry.CURRENT_USER, v.Key, v.Name)
		if !ok || got != v.Value {
			return false
		}
	}
	return true
}

// ensureMagnetHandler makes BDDM the app for magnet: links on this account,
// but only when no other app has them. It always lists BDDM in Windows
// Default apps, so the user can pick it there. Safe to run at every start.
func ensureMagnetHandler(exe string) error {
	if !strings.EqualFold(filepath.Base(exe), "BDDM.exe") {
		return nil // a test build or a renamed copy: leave Windows alone
	}
	changed := false
	progID := magnetProgIDEntries(exe)
	if !regValuesCurrent(progID) {
		if err := writeRegValues(progID); err != nil {
			return err
		}
		changed = true
	}
	// CLASSES_ROOT is HKCU and HKLM merged: the handler Windows would use.
	existing, _ := readRegString(registry.CLASSES_ROOT, `magnet\shell\open\command`, "")
	choice, _ := readRegString(registry.CURRENT_USER, magnetUserChoicePath, "ProgId")
	if mayTakeMagnetHandler(existing, choice) {
		h := magnetHandlerEntries(exe)
		if !regValuesCurrent(h) {
			if err := writeRegValues(h); err != nil {
				return err
			}
			changed = true
		}
	} else {
		log.Printf("magnet links: left as they are (handled by %q)", existing)
	}
	if changed {
		const shcneAssocChanged, shcnfIDList = 0x08000000, 0
		procSHChangeNotify.Call(shcneAssocChanged, shcnfIDList, 0, 0)
	}
	return nil
}

// allowForeground lets the BDDM that is already running bring windows to the
// front: this process was just started by the user (a click on a magnet
// link), so Windows gives it that right to hand on.
func allowForeground() { allowSetForegroundWindow(asfwAny) }

// raiseTorrentWindow waits a few seconds for the "Add torrent" window of the
// running BDDM and brings it to the front.
func raiseTorrentWindow() {
	deadline := time.Now().Add(4 * time.Second)
	for time.Now().Before(deadline) {
		for _, w := range listBDDMAppWindows() {
			if strings.HasPrefix(strings.TrimSpace(w.title), "Add torrent") {
				activateWindow(w.hwnd)
				return
			}
		}
		time.Sleep(200 * time.Millisecond)
	}
}
