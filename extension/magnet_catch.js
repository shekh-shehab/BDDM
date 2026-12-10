// BDDM (1.6.3, item 142): clicks on magnet: links go to BDDM.
// Pure helpers plus one installer; nothing runs when this file loads, so Node
// tests can require it. content.js installs it on every page.
(function (root) {
  "use strict";

  function isMagnetUrl(u) {
    return /^magnet:/i.test(String(u || "").trim());
  }

  // The magnet link a click is on, or "" (not a magnet link, not a plain left
  // click, or Alt is held: Alt+click always leaves the link to the browser).
  function magnetFromClick(e) {
    if (!e || e.altKey || e.button > 0 || e.ctrlKey || e.metaKey || e.shiftKey) return "";
    const t = e.target;
    const a = t && t.closest ? t.closest("a[href]") : null;
    if (!a) return "";
    const href = a.getAttribute("href") || "";
    return isMagnetUrl(href) ? href.trim() : "";
  }

  // doc: the page's document. send(url) resolves true when BDDM took the link;
  // false (or a rejection) means BDDM is off or the extension is off, and the
  // link is then given back to the browser, which opens it as it always did.
  function installMagnetCatcher(doc, send) {
    let passNext = false;
    doc.addEventListener("click", (e) => {
      if (passNext) return;
      const url = magnetFromClick(e);
      if (!url) return;
      const a = e.target.closest("a[href]");
      e.preventDefault();
      let p;
      try {
        p = Promise.resolve(send(url));
      } catch (err) {
        p = Promise.resolve(false);
      }
      p.catch(() => false).then((ok) => {
        if (ok) return;
        passNext = true;
        try {
          a.click();
        } finally {
          passNext = false;
        }
      });
    }, true);
  }

  const api = { isMagnetUrl, magnetFromClick, installMagnetCatcher };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else {
    for (const k of Object.keys(api)) root[k] = api[k];
  }
})(typeof self !== "undefined" ? self : this);
