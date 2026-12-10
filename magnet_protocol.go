package main

import (
	"path/filepath"
	"strings"
)

// Windows "magnet:" link handler (item 142).
//
// The pieces that do not touch the registry live here so they can be tested
// on any system: the command Windows runs for a magnet link, the registry
// entries that make BDDM a choice for magnet links, and the rule that BDDM
// never takes the handler from another program.

// magnetProgID is BDDM's ProgID for magnet links (Default apps list).
const magnetProgID = "BDDM.Magnet"

// magnetCapabilitiesPath is where BDDM lists what it can open, under HKCU.
const magnetCapabilitiesPath = `Software\BDDM\Capabilities`

// magnetRegisteredApps is the HKCU key that lists apps shown in Default apps.
const magnetRegisteredApps = `Software\RegisteredApplications`

// magnetUserChoicePath is where Windows keeps the app the user picked for
// magnet links in Default apps.
const magnetUserChoicePath = `Software\Microsoft\Windows\Shell\Associations\UrlAssociations\magnet\UserChoice`

// magnetCommand is the command Windows runs when a magnet link is opened.
// "-protocol" tells BDDM the link came from Windows and "--" ends the
// options, so nothing inside the link can be taken for a BDDM option.
func magnetCommand(exe string) string {
	return `"` + strings.TrimSpace(exe) + `" -protocol -- "%1"`
}

// commandExe returns the program a registry command starts: the quoted
// first part, or the first word of an unquoted command.
func commandExe(cmd string) string {
	cmd = strings.TrimSpace(cmd)
	if cmd == "" {
		return ""
	}
	if cmd[0] == '"' {
		if end := strings.Index(cmd[1:], `"`); end >= 0 {
			return cmd[1 : 1+end]
		}
		return strings.Trim(cmd, `"`)
	}
	// Unquoted: a path with spaces ends at ".exe"; otherwise the first word.
	if i := strings.Index(strings.ToLower(cmd), ".exe"); i >= 0 {
		return cmd[:i+4]
	}
	if i := strings.IndexAny(cmd, " \t"); i >= 0 {
		return cmd[:i]
	}
	return cmd
}

// isBDDMCommand is true when a registry command starts BDDM.exe (any install
// folder, so an older install is recognised and updated).
func isBDDMCommand(cmd string) bool {
	exe := strings.ReplaceAll(commandExe(cmd), `\`, "/")
	return strings.EqualFold(filepath.Base(exe), "BDDM.exe")
}

// mayTakeMagnetHandler decides whether BDDM may write the "magnet" handler.
// existing is the command now registered for magnet links ("" when none);
// userChoice is the ProgID chosen in Windows Default apps ("" when none).
// BDDM writes it only when nothing handles magnet links or BDDM does, and
// never over another app the user chose.
func mayTakeMagnetHandler(existing, userChoice string) bool {
	if uc := strings.TrimSpace(userChoice); uc != "" && !strings.EqualFold(uc, magnetProgID) {
		return false
	}
	existing = strings.TrimSpace(existing)
	return existing == "" || isBDDMCommand(existing)
}

// regValue is one registry value to write under HKCU.
type regValue struct {
	Key   string // path under HKCU
	Name  string // "" is the key's default value
	Value string
}

// magnetProgIDEntries describes the BDDM.Magnet ProgID and the Default apps
// listing. They are safe to write at any time: they only make BDDM a choice
// and never change which app handles magnet links.
func magnetProgIDEntries(exe string) []regValue {
	cmd := magnetCommand(exe)
	icon := `"` + exe + `",0`
	root := `Software\Classes\` + magnetProgID
	return []regValue{
		{root, "", "URL:Magnet Protocol"},
		{root, "URL Protocol", ""},
		{root + `\DefaultIcon`, "", icon},
		{root + `\shell\open\command`, "", cmd},
		{magnetCapabilitiesPath, "ApplicationName", "BDDM Download Manager"},
		{magnetCapabilitiesPath, "ApplicationDescription", "Downloads files, videos and torrents."},
		{magnetCapabilitiesPath + `\URLAssociations`, "magnet", magnetProgID},
		{magnetRegisteredApps, "BDDM", magnetCapabilitiesPath},
	}
}

// magnetHandlerEntries describes the plain "magnet" protocol key, which is
// what makes a click on a magnet link start BDDM.
func magnetHandlerEntries(exe string) []regValue {
	root := `Software\Classes\magnet`
	return []regValue{
		{root, "", "URL:Magnet Protocol"},
		{root, "URL Protocol", ""},
		{root + `\DefaultIcon`, "", `"` + exe + `",0`},
		{root + `\shell\open\command`, "", magnetCommand(exe)},
	}
}

// protocolMagnets is the magnet link Windows gave a "-protocol" launch. Only
// the first magnet link counts; anything else on the command line is ignored.
func protocolMagnets(args []string) []string {
	for _, a := range args {
		a = strings.TrimSpace(a)
		if isMagnet(a) && len(a) <= 32000 {
			return []string{a}
		}
	}
	return nil
}

// hasTorrentArg is true when any argument is a magnet link or a .torrent file.
func hasTorrentArg(args []string) bool {
	for _, a := range args {
		if isMagnet(a) || looksLikeTorrentPath(a) {
			return true
		}
	}
	return false
}
