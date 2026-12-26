package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// Item 212: the Download complete dialog closes by itself after 10 seconds.

func TestCompleteDialogAutoCloseMarkup(t *testing.T) {
	complete := readUI(t, "complete.html")
	for _, want := range []string{
		`id="autoclose"`,
		"Closes in 10s",
		"const AUTO_CLOSE_MS = 10000;",
		"startAutoClose();",
		`window.addEventListener("pagehide"`,
		`window.addEventListener("beforeunload"`,
		"font-variant-numeric: tabular-nums",
	} {
		if !strings.Contains(complete, want) {
			t.Errorf("ui/complete.html missing %q", want)
		}
	}
	assertEnglishUI(t, "ui/complete.html", complete)
}

const completeAutoCloseHarness = `
const fs = require("fs");
const html = fs.readFileSync(process.argv[2], "utf8");
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(m => m[1]);
if (scripts.length !== 1) throw new Error("expected one inline script, got " + scripts.length);
const page = scripts[0];

function makeEnv() {
  let now = 0, nextId = 1;
  const timers = new Map();
  const els = {};
  for (const id of ["name", "meta", "err", "open", "folder", "close", "autoclose"]) {
    els[id] = { id, textContent: "", hidden: false, onclick: null };
  }
  const listeners = {};
  const closes = [];
  const fetches = [];
  const env = {
    els, closes, fetches, timers,
    setTimeout(fn, ms) { const i = nextId++; timers.set(i, { fn, at: now + (ms || 0), every: 0 }); return i; },
    setInterval(fn, ms) { const i = nextId++; timers.set(i, { fn, at: now + (ms || 0), every: ms || 1 }); return i; },
    clearTimeout(i) { timers.delete(i); },
    clearInterval(i) { timers.delete(i); },
    advance(ms) {
      const end = now + ms;
      for (;;) {
        let best = null;
        for (const [i, t] of timers) if (t.at <= end && (best === null || t.at < timers.get(best).at)) best = i;
        if (best === null) break;
        const t = timers.get(best);
        now = t.at;
        if (t.every) t.at = now + t.every; else timers.delete(best);
        t.fn();
      }
      now = end;
    },
    fire(ev) { for (const fn of listeners[ev] || []) fn(); },
    pending() { return timers.size; },
  };
  const document = {
    getElementById: (id) => els[id] || null,
    documentElement: { dataset: {} },
  };
  const window = {
    addEventListener: (ev, fn) => { (listeners[ev] = listeners[ev] || []).push(fn); },
    close: () => { closes.push(now); },
  };
  const location = { search: "?id=job1" };
  const fetch = async (path, opt) => { fetches.push(path); return { ok: true, json: async () => ({ name: "movie.mp4", size: 2048 }) }; };
  const DateMock = { now: () => now };
  const RealDate = Date;
  const fakeDate = function (...a) { return a.length ? new RealDate(...a) : new RealDate(now); };
  fakeDate.now = () => now;
  const fn = new Function("document", "window", "location", "fetch", "setTimeout", "clearTimeout", "setInterval", "clearInterval", "Date", "URLSearchParams", page);
  fn(document, window, location, fetch, env.setTimeout, env.clearTimeout, env.setInterval, env.clearInterval, fakeDate, URLSearchParams);
  return env;
}

function assert(cond, msg) { if (!cond) throw new Error(msg); }
const flush = () => new Promise(r => setImmediate(r));

(async () => {
  // 1. Auto-close after 10 seconds, countdown ticks down.
  {
    const e = makeEnv();
    await flush();
    assert(e.els.autoclose.textContent === "Closes in 10s", "initial label: " + e.els.autoclose.textContent);
    e.advance(1000);
    assert(e.els.autoclose.textContent === "Closes in 9s", "after 1s: " + e.els.autoclose.textContent);
    e.advance(5000);
    assert(e.els.autoclose.textContent === "Closes in 4s", "after 6s: " + e.els.autoclose.textContent);
    e.advance(3999);
    assert(e.closes.length === 0, "closed before 10s");
    e.advance(1);
    assert(e.closes.length === 1, "should close at 10s, closes=" + e.closes.length);
    assert(e.closes[0] === 10000, "closed at " + e.closes[0]);
    assert(e.pending() === 0, "timers left after auto-close: " + e.pending());
    e.advance(30000);
    assert(e.closes.length === 1, "closed more than once");
  }
  // 2. Close button closes once and cancels the timer.
  {
    const e = makeEnv();
    e.advance(3000);
    e.els.close.onclick();
    assert(e.closes.length === 1, "Close button should close");
    assert(e.pending() === 0, "timers left after Close: " + e.pending());
    e.els.close.onclick();
    e.advance(30000);
    assert(e.closes.length === 1, "double close after Close button");
  }
  // 3. Open cancels auto-close and keeps the dialog open.
  for (const btn of ["open", "folder"]) {
    const e = makeEnv();
    await flush();
    e.advance(4000);
    await e.els[btn].onclick();
    await flush();
    assert(e.closes.length === 0, btn + " must not close the dialog");
    assert(e.els.autoclose.hidden === true, btn + " should hide the countdown");
    assert(e.pending() === 0, "timers left after " + btn + ": " + e.pending());
    const want = btn === "open" ? "/openfile" : "/open";
    assert(e.fetches.some(p => p === "/api/jobs/job1" + want), btn + " action not sent: " + e.fetches);
    e.advance(60000);
    assert(e.closes.length === 0, "auto-close fired after " + btn);
  }
  // 4. Manual window close (X) cancels timers.
  for (const ev of ["pagehide", "beforeunload"]) {
    const e = makeEnv();
    e.advance(2000);
    e.fire(ev);
    assert(e.pending() === 0, "timers left after " + ev + ": " + e.pending());
    e.advance(60000);
    assert(e.closes.length === 0, "auto-close fired after " + ev);
  }
  console.log("complete auto-close harness ok");
})().catch(err => { console.error(err && err.stack || err); process.exit(1); });
`

func TestCompleteDialogAutoCloseBehavior(t *testing.T) {
	node, err := exec.LookPath("node")
	if err != nil {
		t.Skip("no node")
	}
	harness := filepath.Join(t.TempDir(), "complete_autoclose_harness.js")
	if err := os.WriteFile(harness, []byte(completeAutoCloseHarness), 0o644); err != nil {
		t.Fatal(err)
	}
	out, err := exec.Command(node, harness, filepath.Join("ui", "complete.html")).CombinedOutput()
	if err != nil {
		t.Fatalf("complete dialog auto-close harness failed: %v\n%s", err, out)
	}
	if !strings.Contains(string(out), "complete auto-close harness ok") {
		t.Fatalf("unexpected harness output: %s", out)
	}
}
