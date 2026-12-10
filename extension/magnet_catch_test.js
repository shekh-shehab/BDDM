// Node tests for the magnet link catcher. Run: node magnet_catch_test.js
"use strict";
const m = require("./magnet_catch");
let failed = 0;
function eq(name, got, want) {
  if (got !== want) {
    console.error("FAIL " + name + ": got " + JSON.stringify(got) + " want " + JSON.stringify(want));
    failed++;
  }
}

const MAGNET = "magnet:?xt=urn:btih:c12fe1c06bba254a9dc9f519b335aa7c1367a88a&dn=Ubuntu&tr=udp%3A%2F%2Ftracker.example%3A1337";

eq("isMagnetUrl", m.isMagnetUrl(MAGNET), true);
eq("isMagnetUrl upper case + spaces", m.isMagnetUrl("  MAGNET:?xt=urn:btih:abc"), true);
eq("isMagnetUrl http", m.isMagnetUrl("https://example.com/magnet:x"), false);
eq("isMagnetUrl empty", m.isMagnetUrl(""), false);
eq("isMagnetUrl undefined", m.isMagnetUrl(undefined), false);

function link(href) {
  const a = {
    href,
    clicks: 0,
    getAttribute: (n) => (n === "href" ? href : null),
    click() { a.clicks++; fakeDoc.dispatch({ type: "click", button: 0, target: child(a) }); },
  };
  return a;
}
// A click lands on an element inside the link (an icon or text).
function child(a) {
  return { closest: (sel) => (sel === "a[href]" ? a : null) };
}
const fakeDoc = {
  handlers: [],
  addEventListener(type, fn, capture) { if (type === "click" && capture === true) this.handlers.push(fn); },
  dispatch(e) {
    e.defaultPrevented = false;
    e.preventDefault = () => { e.defaultPrevented = true; };
    this.handlers.forEach((h) => h(e));
    return e;
  },
};

const plain = link("https://example.com/file.zip");
eq("plain link ignored", m.magnetFromClick({ button: 0, target: child(plain) }), "");
const mag = link(MAGNET);
eq("magnet link found", m.magnetFromClick({ button: 0, target: child(mag) }), MAGNET);
eq("alt+click left alone", m.magnetFromClick({ button: 0, altKey: true, target: child(mag) }), "");
eq("ctrl+click left alone", m.magnetFromClick({ button: 0, ctrlKey: true, target: child(mag) }), "");
eq("middle click left alone", m.magnetFromClick({ button: 1, target: child(mag) }), "");
eq("not in a link", m.magnetFromClick({ button: 0, target: { closest: () => null } }), "");
eq("no target", m.magnetFromClick({ button: 0 }), "");

(async () => {
  // BDDM takes the link: the browser does not open it.
  let sent = [];
  m.installMagnetCatcher(fakeDoc, async (u) => { sent.push(u); return true; });
  let ev = fakeDoc.dispatch({ type: "click", button: 0, target: child(mag) });
  await new Promise((r) => setTimeout(r, 10));
  eq("magnet sent to BDDM", sent.join("|"), MAGNET);
  eq("browser default stopped", ev.defaultPrevented, true);
  eq("not given back", mag.clicks, 0);

  // Other links are not touched.
  sent = [];
  ev = fakeDoc.dispatch({ type: "click", button: 0, target: child(plain) });
  eq("plain link not sent", sent.length, 0);
  eq("plain link not stopped", ev.defaultPrevented, false);

  // BDDM is off: the link goes back to the browser exactly once.
  fakeDoc.handlers.length = 0;
  sent = [];
  const back = link(MAGNET);
  m.installMagnetCatcher(fakeDoc, async (u) => { sent.push(u); return false; });
  fakeDoc.dispatch({ type: "click", button: 0, target: child(back) });
  await new Promise((r) => setTimeout(r, 10));
  eq("offline: asked once", sent.length, 1);
  eq("offline: given back once", back.clicks, 1);

  // The send itself fails (extension reloaded): also given back.
  fakeDoc.handlers.length = 0;
  const back2 = link(MAGNET);
  m.installMagnetCatcher(fakeDoc, () => { throw new Error("Extension context invalidated"); });
  fakeDoc.dispatch({ type: "click", button: 0, target: child(back2) });
  await new Promise((r) => setTimeout(r, 10));
  eq("throwing send: given back once", back2.clicks, 1);

  fakeDoc.handlers.length = 0;
  const back3 = link(MAGNET);
  m.installMagnetCatcher(fakeDoc, () => Promise.reject(new Error("x")));
  fakeDoc.dispatch({ type: "click", button: 0, target: child(back3) });
  await new Promise((r) => setTimeout(r, 10));
  eq("rejected send: given back once", back3.clicks, 1);

  if (failed) {
    console.error(failed + " failed");
    process.exit(1);
  }
  console.log("magnet_catch tests passed");
})();
