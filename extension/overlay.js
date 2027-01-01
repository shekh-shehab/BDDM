// BDDM: modern on-video "Download with BDDM" button & IDM-style quality menu
// (items 71, 221, 222, 223, 224).
// Runs in every http(s) frame. Skips ads, tiny players and very short clips.
// Clicking opens a menu listing every detected video/stream (and HLS qualities)
// with thumbnails; if no stream is captured yet (e.g. m3u8 before play), waits
// up to 10s with "Finding video..." without touching or auto-playing the player.
(() => {
  try {
    if (location.protocol !== "http:" && location.protocol !== "https:") return;
    if (location.hostname === "127.0.0.1" && location.port === "9614") return;
  } catch (e) { return; }
  if (typeof shouldShowButton !== "function") return;

  const HOST_ID = "bddm-dl-overlay-host";
  const WAIT_MS = 10000;
  const POLL_MS = 600;

  let hoverId = "";
  let stickyId = "";
  let hoverTimer = 0;
  let host = null;
  let shadow = null;
  let bar = null;
  let btn = null;
  let btnLabel = null;
  let btnIcon = null;
  let hideBtn = null;
  let menu = null;
  let menuList = null;
  let menuCount = null;
  let menuBanner = null;
  let raf = 0;
  let lastCss = "";
  let menuOpen = false;
  let searching = false;
  let searchDeadline = 0;
  let searchPollTimer = 0;
  let searchTimeoutTimer = 0;
  let currentItems = [];
  let activeSnapshot = null;
  const dismissed = newDismissedSet();

  const DOWNLOAD_SVG = '<svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M8 2.2v7.6m0 0-3-3m3 3 3-3M3 13h10" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>';
  const SPINNER_SVG = '<svg class="spin" viewBox="0 0 16 16" fill="none" aria-hidden="true"><circle cx="8" cy="8" r="5.5" stroke="currentColor" stroke-opacity=".28" stroke-width="2"/><path d="M13.5 8a5.5 5.5 0 0 0-5.5-5.5" stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>';
  const CHEVRON_SVG = '<svg class="chev" viewBox="0 0 12 12" fill="none" aria-hidden="true"><path d="M3 4.5 6 7.5l3-3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/></svg>';
  const CLOSE_SVG = '<svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M4.5 4.5l7 7M11.5 4.5l-7 7" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>';
  const VIDEO_FALLBACK_SVG = '<svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><rect x="2.5" y="4.5" width="19" height="15" rx="3.5" stroke="currentColor" stroke-width="1.7"/><path d="M10 9.2v5.6L15.2 12 10 9.2Z" fill="currentColor"/></svg>';
  const CHECK_SVG = '<svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M3.5 8.5 6.5 11.5 12.5 4.5" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></svg>';

  function hrefNow() {
    try { return location.href || ""; } catch (e) { return ""; }
  }

  function uid(el) {
    if (!el.__bddmId) el.__bddmId = "v" + Math.random().toString(36).slice(2);
    return el.__bddmId;
  }

  function hiddenStyle(el) {
    const s = getComputedStyle(el);
    return s.display === "none" || s.visibility === "hidden" || parseFloat(s.opacity) === 0;
  }

  function ancestorsOf(el) {
    const out = [];
    let n = el, steps = 0;
    while (n && n.nodeType === 1 && steps < 16) {
      out.push({
        tagName: (n.tagName || "").toLowerCase(),
        className: String(n.className && n.className.baseVal != null ? n.className.baseVal : n.className || ""),
        id: n.id || "",
        ariaLabel: n.getAttribute && (n.getAttribute("aria-label") || ""),
        title: n.title || "",
        role: n.getAttribute && (n.getAttribute("role") || ""),
      });
      n = n.parentElement;
      steps++;
    }
    return out;
  }

  function visibility(el, r) {
    const vw = window.innerWidth || document.documentElement.clientWidth || 0;
    const vh = window.innerHeight || document.documentElement.clientHeight || 0;
    const x = Math.max(0, Math.min(r.right, vw) - Math.max(r.left, 0));
    const y = Math.max(0, Math.min(r.bottom, vh) - Math.max(r.top, 0));
    const area = Math.max(1, r.width * r.height);
    return (x * y) / area;
  }

  function fsRoot() {
    return document.fullscreenElement || document.webkitFullscreenElement || null;
  }

  function describe(el) {
    const r = el.getBoundingClientRect();
    const ratio = visibility(el, r);
    const duration = el.duration;
    return {
      id: uid(el),
      el,
      width: r.width,
      height: r.height,
      duration: Number.isFinite(duration) ? duration : (el.seekable && el.seekable.length ? NaN : duration),
      visibleRatio: ratio,
      visible: ratio > 0 && r.width > 0 && r.height > 0 && !hiddenStyle(el),
      playing: !el.paused && !el.ended,
      hovered: uid(el) === hoverId,
      hidden: hiddenStyle(el),
      isAd: false,
      ancestors: ancestorsOf(el),
      src: el.currentSrc || el.src || "",
      poster: el.poster || el.getAttribute("poster") || "",
      pageUrl: location.href || "",
    };
  }

  function nearbyVideoUrl(el) {
    const root = el.closest([
      "ytd-rich-item-renderer", "ytd-video-renderer", "ytd-grid-video-renderer",
      "ytd-reel-video-renderer", "ytd-player", "ytd-watch-flexy",
      "[role='article']", "article", "[data-video-id]", "[data-e2e='feed-video']",
    ].join(",")) || el.parentElement;
    if (!root) return "";
    const a = root.querySelector('a[href*="/watch?v="], a[href*="/shorts/"], a[href*="/videos/"], a[href*="/reel/"], a[href*="/reels/"], a[href*="video.php"]');
    if (!a) return "";
    try { return new URL(a.getAttribute("href") || a.href, location.href).href; } catch (e) { return ""; }
  }

  function canonicalUrl() {
    const og = document.querySelector('meta[property="og:url"]');
    if (og && og.content) {
      try { return new URL(og.content, location.href).href; } catch (e) { /* ignore */ }
    }
    const link = document.querySelector('link[rel="canonical"]');
    if (link && link.href) {
      try { return new URL(link.href, location.href).href; } catch (e) { /* ignore */ }
    }
    return "";
  }

  function pageTitle(el) {
    const aria = el && (el.getAttribute("aria-label") || el.getAttribute("title"));
    if (aria) return aria;
    const og = document.querySelector('meta[property="og:title"]');
    if (og && og.content) return og.content;
    return document.title || "";
  }

  function pageOgImage() {
    const selectors = [
      'meta[property="og:image"]',
      'meta[property="og:image:secure_url"]',
      'meta[name="twitter:image"]',
    ];
    for (const sel of selectors) {
      const m = document.querySelector(sel);
      if (m && m.content) {
        try { return new URL(m.content, location.href).href; } catch (e) {}
      }
    }
    return "";
  }

  // Item 223: poster -> canvas frame (if not tainted) -> page og:image -> "".
  function captureThumb(el, poster) {
    const safe = typeof safeThumbnail === "function" ? safeThumbnail : function (s) { return s; };
    if (poster) {
      try {
        const abs = new URL(poster, location.href).href;
        const ok = safe(abs);
        if (ok) return ok;
      } catch (e) {
        const ok = safe(poster);
        if (ok) return ok;
      }
    }
    if (el) {
      try {
        if (el.videoWidth >= 16 && el.videoHeight >= 16) {
          const w = 320, h = Math.max(1, Math.round(el.videoHeight * 320 / el.videoWidth));
          const c = document.createElement("canvas");
          c.width = w; c.height = h;
          const ctx = c.getContext("2d");
          ctx.drawImage(el, 0, 0, w, h);
          const dataUrl = safe(c.toDataURL("image/jpeg", 0.6));
          if (dataUrl) return dataUrl;
        }
      } catch (e) { /* cross-origin tainted canvas */ }
    }
    const og = pageOgImage();
    if (og) {
      const ok = safe(og);
      if (ok) return ok;
    }
    return "";
  }

  function buildStyles() {
    return [
      ":host { all: initial;",
      "  --surface: #ffffff; --surface2: #f3f6fb; --neutral: #edf1f7;",
      "  --text: #0f172a; --text2: #475569; --muted: #64748b;",
      "  --border: rgba(15, 23, 42, .10); --border-strong: rgba(15, 23, 42, .18);",
      "  --accent: #3b6cf5; --accent2: #2554d9; --primary-grad: linear-gradient(135deg, #4374f8 0%, #2756db 100%);",
      "  --bg-accent: #eaf0ff; --text-accent: #214fd1; --bd-accent: #c7d8fe;",
      "  --bg-ok: #e6f7f0; --text-ok: #0d8a5c; --bd-ok: #a7f3d0;",
      "  --bg-err: #fef0f2; --text-err: #be123c; --bd-err: #fecdd3;",
      "  --hover: #eef2fa;",
      "  --shadow-btn: 0 3px 10px rgba(37, 84, 217, .34), 0 1px 2px rgba(15, 23, 42, .18);",
      "  --shadow-menu: 0 14px 36px rgba(15, 23, 42, .18), 0 3px 10px rgba(15, 23, 42, .08);",
      "  --font: 'Segoe UI Variable', 'Segoe UI', Inter, system-ui, -apple-system, sans-serif;",
      "}",
      "@media (prefers-color-scheme: dark) { :host {",
      "  --surface: #151a24; --surface2: #0f131c; --neutral: #1e2535;",
      "  --text: #f1f5f9; --text2: #94a3b8; --muted: #64748b;",
      "  --border: rgba(255, 255, 255, .10); --border-strong: rgba(255, 255, 255, .20);",
      "  --accent: #5b8cff; --accent2: #3b6cf5; --primary-grad: linear-gradient(135deg, #5b8cff 0%, #3b6cf5 100%);",
      "  --bg-accent: rgba(91, 140, 255, .18); --text-accent: #93b4ff; --bd-accent: rgba(91, 140, 255, .34);",
      "  --bg-ok: rgba(16, 185, 129, .16); --text-ok: #6ee7b7; --bd-ok: rgba(52, 211, 153, .30);",
      "  --bg-err: rgba(244, 63, 94, .18); --text-err: #fda4af; --bd-err: rgba(251, 113, 133, .32);",
      "  --hover: #21293b;",
      "  --shadow-btn: 0 4px 12px rgba(0, 0, 0, .42), 0 1px 3px rgba(0, 0, 0, .28);",
      "  --shadow-menu: 0 16px 42px rgba(0, 0, 0, .55), 0 4px 12px rgba(0, 0, 0, .35);",
      "} }",
      ":host([data-scheme='dark']) {",
      "  --surface: #151a24; --surface2: #0f131c; --neutral: #1e2535;",
      "  --text: #f1f5f9; --text2: #94a3b8; --muted: #64748b;",
      "  --border: rgba(255, 255, 255, .10); --border-strong: rgba(255, 255, 255, .20);",
      "  --accent: #5b8cff; --accent2: #3b6cf5; --primary-grad: linear-gradient(135deg, #5b8cff 0%, #3b6cf5 100%);",
      "  --bg-accent: rgba(91, 140, 255, .18); --text-accent: #93b4ff; --bd-accent: rgba(91, 140, 255, .34);",
      "  --bg-ok: rgba(16, 185, 129, .16); --text-ok: #6ee7b7; --bd-ok: rgba(52, 211, 153, .30);",
      "  --bg-err: rgba(244, 63, 94, .18); --text-err: #fda4af; --bd-err: rgba(251, 113, 133, .32);",
      "  --hover: #21293b;",
      "  --shadow-btn: 0 4px 12px rgba(0, 0, 0, .42), 0 1px 3px rgba(0, 0, 0, .28);",
      "  --shadow-menu: 0 16px 42px rgba(0, 0, 0, .55), 0 4px 12px rgba(0, 0, 0, .35);",
      "}",
      ":host([data-scheme='light']) {",
      "  --surface: #ffffff; --surface2: #f3f6fb; --neutral: #edf1f7;",
      "  --text: #0f172a; --text2: #475569; --muted: #64748b;",
      "  --border: rgba(15, 23, 42, .10); --border-strong: rgba(15, 23, 42, .18);",
      "  --accent: #3b6cf5; --accent2: #2554d9; --primary-grad: linear-gradient(135deg, #4374f8 0%, #2756db 100%);",
      "  --bg-accent: #eaf0ff; --text-accent: #214fd1; --bd-accent: #c7d8fe;",
      "  --bg-ok: #e6f7f0; --text-ok: #0d8a5c; --bd-ok: #a7f3d0;",
      "  --bg-err: #fef0f2; --text-err: #be123c; --bd-err: #fecdd3;",
      "  --hover: #eef2fa;",
      "  --shadow-btn: 0 3px 10px rgba(37, 84, 217, .34), 0 1px 2px rgba(15, 23, 42, .18);",
      "  --shadow-menu: 0 14px 36px rgba(15, 23, 42, .18), 0 3px 10px rgba(15, 23, 42, .08);",
      "}",
      "* { box-sizing: border-box; }",
      ".bar { pointer-events: none; position: absolute; top: 10px; right: 10px;",
      "  display: inline-flex; align-items: center; gap: 6px; }",
      "button { pointer-events: auto; display: inline-flex; align-items: center;",
      "  justify-content: center; border: 0; cursor: pointer;",
      "  font: 600 12px/1 var(--font); letter-spacing: .01em; white-space: nowrap;",
      "  transition: transform .12s ease, filter .14s ease, background .14s ease, box-shadow .14s ease; }",
      "button:active { transform: scale(.98); }",
      "button.download { gap: 6px; height: 30px; padding: 0 11px; border-radius: 10px;",
      "  color: #ffffff; background: var(--primary-grad); box-shadow: var(--shadow-btn);",
      "  border: 1px solid rgba(255, 255, 255, .18); }",
      "button.download:hover { filter: brightness(1.07); }",
      "button.download.open .chev { transform: rotate(180deg); }",
      "button.download.err { background: linear-gradient(135deg, #f43f5e 0%, #be123c 100%); }",
      "button.download .ico { display: inline-flex; width: 14px; height: 14px; flex: none; }",
      "button.download .ico svg { width: 14px; height: 14px; }",
      "button.download .chev { width: 12px; height: 12px; opacity: .88; transition: transform .16s ease; margin-left: -1px; }",
      "button.hide { width: 24px; height: 24px; padding: 0; border-radius: 999px; flex: none;",
      "  color: #ffffff; background: rgba(15, 23, 42, .62); backdrop-filter: blur(6px);",
      "  border: 1px solid rgba(255, 255, 255, .18); box-shadow: 0 2px 6px rgba(0, 0, 0, .28); }",
      "button.hide:hover { background: rgba(15, 23, 42, .84); }",
      "button.hide svg { width: 11px; height: 11px; }",
      "button:focus-visible { outline: 2px solid #ffffff; outline-offset: 2px; }",
      "@keyframes bddm-spin { to { transform: rotate(360deg); } }",
      ".spin { animation: bddm-spin .75s linear infinite; }",

      /* IDM-style modern menu */
      ".menu { pointer-events: auto; position: absolute; top: 46px; right: 10px;",
      "  width: 344px; max-width: calc(100vw - 20px);",
      "  background: var(--surface); color: var(--text);",
      "  border: 1px solid var(--border-strong); border-radius: 15px;",
      "  box-shadow: var(--shadow-menu); font: 13px/1.4 var(--font);",
      "  overflow: hidden; display: none; flex-direction: column;",
      "  transform-origin: top right; animation: bddm-pop .14s cubic-bezier(.2,.8,.2,1); }",
      ".menu.open { display: flex; }",
      ".menu.flip { top: auto; bottom: calc(100% - 4px); transform-origin: bottom right; }",
      "@keyframes bddm-pop { from { opacity: 0; transform: translateY(-4px) scale(.98); } to { opacity: 1; transform: none; } }",
      ".mhead { display: flex; align-items: center; gap: 8px; padding: 10px 12px;",
      "  background: var(--surface2); border-bottom: 1px solid var(--border); }",
      ".mhead .brand { display: inline-flex; align-items: center; justify-content: center;",
      "  width: 22px; height: 22px; border-radius: 7px; background: var(--primary-grad); color: #fff; flex: none; }",
      ".mhead .brand svg { width: 13px; height: 13px; }",
      ".mhead .mtitle { font-weight: 700; font-size: 12.5px; color: var(--text); flex: 1; letter-spacing: -.01em; }",
      ".mhead .mcount { font-size: 11px; font-weight: 600; color: var(--text-accent);",
      "  background: var(--bg-accent); border: 1px solid var(--bd-accent);",
      "  border-radius: 999px; padding: 2px 8px; font-variant-numeric: tabular-nums; }",
      ".mhead .mclose { width: 24px; height: 24px; border-radius: 8px; background: transparent;",
      "  color: var(--muted); padding: 0; border: 0; }",
      ".mhead .mclose:hover { background: var(--neutral); color: var(--text); }",
      ".mhead .mclose svg { width: 13px; height: 13px; }",
      ".mbanner { display: none; margin: 8px 10px 0; padding: 8px 10px; border-radius: 10px;",
      "  font-size: 12px; font-weight: 500; line-height: 1.35; }",
      ".mbanner.show { display: block; }",
      ".mbanner.err { background: var(--bg-err); color: var(--text-err); border: 1px solid var(--bd-err); }",
      ".mbanner.ok { background: var(--bg-ok); color: var(--text-ok); border: 1px solid var(--bd-ok); }",
      ".mlist { padding: 8px; max-height: 310px; overflow-y: auto; display: flex; flex-direction: column; gap: 6px; }",
      ".mlist::-webkit-scrollbar { width: 6px; }",
      ".mlist::-webkit-scrollbar-thumb { background: var(--border-strong); border-radius: 999px; }",
      ".mrow { width: 100%; display: flex; align-items: center; gap: 10px; text-align: left;",
      "  padding: 7px 9px; border-radius: 11px; background: var(--surface);",
      "  border: 1px solid var(--border); color: var(--text); cursor: pointer;",
      "  white-space: normal; font-weight: 400; }",
      ".mrow:hover:not(:disabled) { background: var(--hover); border-color: var(--border-strong); }",
      ".mrow:focus-visible { outline: 2px solid var(--accent); outline-offset: 1px; }",
      ".mrow:disabled { opacity: .78; cursor: default; }",
      ".mrow.sent { background: var(--bg-ok); border-color: var(--bd-ok); }",
      ".mthumb { position: relative; width: 60px; height: 36px; border-radius: 8px; flex: none;",
      "  overflow: hidden; background: var(--neutral); border: 1px solid var(--border);",
      "  display: flex; align-items: center; justify-content: center; color: var(--muted); }",
      ".mthumb img { width: 100%; height: 100%; object-fit: cover; display: block; }",
      ".mthumb svg { width: 20px; height: 20px; opacity: .75; }",
      ".minfo { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }",
      ".mname { font-size: 12.5px; font-weight: 600; color: var(--text);",
      "  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }",
      ".mmeta { display: flex; align-items: center; gap: 6px; flex-wrap: nowrap; min-width: 0; }",
      ".mpill { display: inline-flex; align-items: center; font-size: 10.5px; font-weight: 700;",
      "  padding: 1px 6px; border-radius: 6px; flex: none; letter-spacing: .01em;",
      "  background: var(--bg-accent); color: var(--text-accent); border: 1px solid var(--bd-accent);",
      "  font-variant-numeric: tabular-nums; }",
      ".msub { font-size: 11.5px; color: var(--text2); overflow: hidden; text-overflow: ellipsis;",
      "  white-space: nowrap; font-variant-numeric: tabular-nums; }",
      ".mact { width: 28px; height: 28px; border-radius: 8px; flex: none;",
      "  display: inline-flex; align-items: center; justify-content: center;",
      "  background: var(--neutral); color: var(--accent); border: 1px solid var(--border); }",
      ".mrow:hover:not(:disabled) .mact { background: var(--accent); color: #ffffff; border-color: transparent; }",
      ".mrow.sent .mact { background: var(--text-ok); color: #ffffff; border-color: transparent; }",
      ".mact svg { width: 14px; height: 14px; }",

      /* Searching / Empty states */
      ".mstate { display: flex; flex-direction: column; align-items: center; text-align: center;",
      "  gap: 8px; padding: 18px 14px; color: var(--text2); }",
      ".mstate .sico { width: 34px; height: 34px; border-radius: 10px; background: var(--bg-accent);",
      "  color: var(--accent); display: inline-flex; align-items: center; justify-content: center; }",
      ".mstate .sico svg { width: 18px; height: 18px; }",
      ".mstate .stitle { font-size: 13px; font-weight: 600; color: var(--text); }",
      ".mstate .shint { font-size: 11.5px; color: var(--muted); line-height: 1.4; max-width: 260px; }",
      ".mstate .sbtn { margin-top: 2px; padding: 6px 14px; border-radius: 999px;",
      "  background: var(--primary-grad); color: #ffffff; font-size: 12px; font-weight: 600; }",
    ].join("");
  }

  function syncThemeAttr() {
    if (!host) return;
    const s = document.documentElement && document.documentElement.getAttribute("data-bddm-scheme");
    if (s === "dark" || s === "light") host.setAttribute("data-scheme", s);
    else host.removeAttribute("data-scheme");
  }

  function stopEvent(e) {
    e.preventDefault();
    e.stopPropagation();
    if (e.stopImmediatePropagation) e.stopImmediatePropagation();
  }

  function ensureHost(parent) {
    if (!host) {
      host = document.createElement("div");
      host.id = HOST_ID;
      host.setAttribute("data-bddm", "download-overlay");
      Object.assign(host.style, {
        position: "fixed", zIndex: "2147483646", pointerEvents: "none",
        margin: "0", padding: "0", border: "0", overflow: "visible",
      });
      shadow = host.attachShadow({ mode: "closed" });
      const style = document.createElement("style");
      style.textContent = buildStyles();

      bar = document.createElement("div");
      bar.className = "bar";

      btn = document.createElement("button");
      btn.type = "button";
      btn.className = "download";
      btn.setAttribute("aria-label", "Download with BDDM");
      btn.setAttribute("aria-haspopup", "menu");
      btn.setAttribute("aria-expanded", "false");
      btn.title = "Download with BDDM";
      btnIcon = document.createElement("span");
      btnIcon.className = "ico";
      btnIcon.innerHTML = DOWNLOAD_SVG;
      btnLabel = document.createElement("span");
      btnLabel.textContent = "Download with BDDM";
      btn.append(btnIcon, btnLabel);
      btn.insertAdjacentHTML("beforeend", CHEVRON_SVG);

      hideBtn = document.createElement("button");
      hideBtn.type = "button";
      hideBtn.className = "hide";
      hideBtn.setAttribute("aria-label", "Hide");
      hideBtn.title = "Hide";
      hideBtn.innerHTML = CLOSE_SVG;

      // IDM-style menu
      menu = document.createElement("div");
      menu.className = "menu";
      menu.setAttribute("role", "menu");
      menu.setAttribute("aria-label", "BDDM video downloads");

      const mhead = document.createElement("div");
      mhead.className = "mhead";
      const brand = document.createElement("span");
      brand.className = "brand";
      brand.innerHTML = DOWNLOAD_SVG;
      const mtitle = document.createElement("span");
      mtitle.className = "mtitle";
      mtitle.textContent = "Download with BDDM";
      menuCount = document.createElement("span");
      menuCount.className = "mcount";
      menuCount.textContent = "0";
      menuCount.hidden = true;
      const mclose = document.createElement("button");
      mclose.type = "button";
      mclose.className = "mclose";
      mclose.setAttribute("aria-label", "Close");
      mclose.title = "Close";
      mclose.innerHTML = CLOSE_SVG;
      mclose.addEventListener("click", (e) => { stopEvent(e); closeMenu(); }, true);
      mhead.append(brand, mtitle, menuCount, mclose);

      menuBanner = document.createElement("div");
      menuBanner.className = "mbanner";

      menuList = document.createElement("div");
      menuList.className = "mlist";

      menu.append(mhead, menuBanner, menuList);

      for (const ev of ["pointerdown", "mousedown", "mouseup", "dblclick", "contextmenu"]) {
        btn.addEventListener(ev, stopEvent, true);
        hideBtn.addEventListener(ev, stopEvent, true);
        menu.addEventListener(ev, (e) => { e.stopPropagation(); }, false);
      }
      menu.addEventListener("click", (e) => { e.stopPropagation(); }, false);

      btn.addEventListener("click", (e) => { stopEvent(e); onClick(); }, true);
      hideBtn.addEventListener("click", (e) => { stopEvent(e); onHide(); }, true);

      bar.append(btn, hideBtn);
      shadow.append(style, bar, menu);
    }
    syncThemeAttr();
    if (host.parentElement !== parent) parent.appendChild(host);
  }

  function setButtonState(mode, labelText) {
    if (!btn) return;
    btn.classList.toggle("err", mode === "err");
    btn.classList.toggle("open", menuOpen);
    btn.setAttribute("aria-expanded", menuOpen ? "true" : "false");
    if (btnIcon) btnIcon.innerHTML = mode === "wait" ? SPINNER_SVG : DOWNLOAD_SVG;
    if (btnLabel) btnLabel.textContent = labelText || "Download with BDDM";
    btn.title = labelText || "Download with BDDM";
  }

  function showMenuBanner(text, kind) {
    if (!menuBanner) return;
    if (!text) {
      menuBanner.className = "mbanner";
      menuBanner.textContent = "";
      return;
    }
    menuBanner.className = "mbanner show " + (kind === "ok" ? "ok" : "err");
    menuBanner.textContent = text;
  }

  function stopSearch() {
    searching = false;
    searchDeadline = 0;
    if (searchPollTimer) { clearInterval(searchPollTimer); searchPollTimer = 0; }
    if (searchTimeoutTimer) { clearTimeout(searchTimeoutTimer); searchTimeoutTimer = 0; }
    if (btn && !btn.classList.contains("err")) setButtonState("idle", "Download with BDDM");
  }

  function closeMenu() {
    menuOpen = false;
    stopSearch();
    if (menu) menu.classList.remove("open", "flip");
    setButtonState("idle", "Download with BDDM");
  }

  function hideHost() {
    closeMenu();
    if (host) {
      host.style.display = "none";
      lastCss = "";
    }
  }

  function positionMenu() {
    if (!menu || !host || !menuOpen) return;
    const hr = host.getBoundingClientRect();
    const vh = window.innerHeight || document.documentElement.clientHeight || 800;
    const spaceBelow = vh - (hr.top + 46);
    menu.classList.toggle("flip", spaceBelow < 220 && hr.top > 240);
  }

  function place(el) {
    const r = el.getBoundingClientRect();
    const root = fsRoot();
    const parent = (root && root.contains(el)) ? root : document.documentElement;
    ensureHost(parent);
    let top = r.top, left = r.left;
    if (root && parent === root) {
      const pr = root.getBoundingClientRect();
      top = r.top - pr.top;
      left = r.left - pr.left;
    }
    const css = top.toFixed(1) + "," + left.toFixed(1) + "," + r.width.toFixed(1) + "," + r.height.toFixed(1) + "," + (parent === root ? "fs" : "p");
    if (css === lastCss && host.style.display !== "none") {
      if (menuOpen) positionMenu();
      return;
    }
    lastCss = css;
    Object.assign(host.style, {
      display: "block",
      top: top + "px",
      left: left + "px",
      width: r.width + "px",
      height: Math.max(0, r.height - 48) + "px", // leave the control bar free
    });
    if (menuOpen) positionMenu();
  }

  function scan() {
    const nodes = document.querySelectorAll("video");
    const described = [];
    for (const el of nodes) {
      const d = describe(el);
      d.eligible = shouldShowButton(d) && !isOverlayDismissed(dismissed, d.id, hrefNow());
      described.push(d);
    }
    // Keep the host pinned while the user has the menu open.
    if (menuOpen && stickyId) {
      const cur = described.find((d) => d.id === stickyId && d.width > 0 && d.height > 0);
      if (cur) { place(cur.el); return; }
    }
    const id = pickActiveVideo(described, { stickyId: stickyId });
    stickyId = id || "";
    if (!id) { hideHost(); return; }
    const active = described.find((d) => d.id === id);
    if (!active) { hideHost(); return; }
    place(active.el);
  }

  function schedule() {
    if (raf) return;
    raf = requestAnimationFrame(() => { raf = 0; try { scan(); } catch (e) { /* leave the page alone */ } });
  }

  function onHide() {
    if (stickyId) markOverlayDismissed(dismissed, stickyId, hrefNow());
    stickyId = "";
    hideHost();
  }

  function getActiveVideo() {
    const nodes = document.querySelectorAll("video");
    for (const el of nodes) {
      if (uid(el) === stickyId) return describe(el);
    }
    return null;
  }

  function makeQueryPayload(active) {
    return {
      type: "overlayListVideos",
      tabUrl: window.top === window ? location.href : "",
      frameUrl: location.href,
      canonicalUrl: canonicalUrl(),
      nearbyUrl: active ? nearbyVideoUrl(active.el) : "",
      videoSrc: active && !isBlobOrMediaSrc(active.src) ? active.src : "",
      title: pageTitle(active && active.el),
      thumbnail: captureThumb(active && active.el, active && active.poster),
      duration: active && Number.isFinite(active.duration) ? active.duration : 0,
    };
  }

  function renderSearchingState() {
    if (!menuList) return;
    menuCount.hidden = true;
    menuList.textContent = "";
    const box = document.createElement("div");
    box.className = "mstate";
    const sico = document.createElement("div");
    sico.className = "sico";
    sico.innerHTML = SPINNER_SVG;
    const stitle = document.createElement("div");
    stitle.className = "stitle";
    stitle.textContent = "Finding video…";
    const shint = document.createElement("div");
    shint.className = "shint";
    shint.textContent = "Waiting for the video stream to load. Start playing if it has not started yet.";
    box.append(sico, stitle, shint);
    menuList.append(box);
  }

  function renderNotFoundState() {
    if (!menuList) return;
    menuCount.hidden = true;
    menuList.textContent = "";
    const box = document.createElement("div");
    box.className = "mstate";
    const sico = document.createElement("div");
    sico.className = "sico";
    sico.innerHTML = VIDEO_FALLBACK_SVG;
    const stitle = document.createElement("div");
    stitle.className = "stitle";
    stitle.textContent = "No video was found on this page.";
    const shint = document.createElement("div");
    shint.className = "shint";
    shint.textContent = "Play the video for a moment, then click Try again.";
    const retry = document.createElement("button");
    retry.type = "button";
    retry.className = "sbtn";
    retry.textContent = "Try again";
    retry.addEventListener("click", (e) => {
      stopEvent(e);
      showMenuBanner("", "");
      startQueryAndWait();
    }, true);
    box.append(sico, stitle, shint, retry);
    menuList.append(box);
  }

  function makeThumbEl(thumbUrl) {
    const wrap = document.createElement("div");
    wrap.className = "mthumb";
    const safe = typeof safeThumbnail === "function" ? safeThumbnail(thumbUrl) : thumbUrl;
    if (safe) {
      const img = document.createElement("img");
      img.alt = "";
      img.src = safe;
      img.addEventListener("error", () => {
        wrap.textContent = "";
        wrap.innerHTML = VIDEO_FALLBACK_SVG;
      }, { once: true });
      wrap.append(img);
    } else {
      wrap.innerHTML = VIDEO_FALLBACK_SVG;
    }
    return wrap;
  }

  function renderItems(items) {
    if (!menuList) return;
    currentItems = items || [];
    menuCount.textContent = String(currentItems.length);
    menuCount.hidden = currentItems.length === 0;
    menuList.textContent = "";
    for (const item of currentItems) {
      const row = document.createElement("button");
      row.type = "button";
      row.className = "mrow";
      row.setAttribute("role", "menuitem");
      row.title = item.title + (item.meta ? " — " + item.meta : "");

      const thumb = makeThumbEl(item.thumbnail);
      const info = document.createElement("div");
      info.className = "minfo";
      const name = document.createElement("div");
      name.className = "mname";
      name.textContent = item.title || "Video";

      const meta = document.createElement("div");
      meta.className = "mmeta";
      if (item.quality) {
        const pill = document.createElement("span");
        pill.className = "mpill";
        pill.textContent = item.quality;
        meta.append(pill);
      }
      if (item.meta) {
        const sub = document.createElement("span");
        sub.className = "msub";
        sub.textContent = item.meta;
        meta.append(sub);
      }
      info.append(name, meta);

      const act = document.createElement("span");
      act.className = "mact";
      act.innerHTML = DOWNLOAD_SVG;

      row.append(thumb, info, act);
      row.addEventListener("click", (e) => {
        stopEvent(e);
        onPickItem(item, row, act);
      }, true);
      menuList.append(row);
    }
    positionMenu();
  }

  async function onPickItem(item, row, act) {
    if (row.disabled) return;
    row.disabled = true;
    showMenuBanner("", "");
    act.innerHTML = SPINNER_SVG;
    try {
      const res = await api.runtime.sendMessage({
        type: "overlayDownloadItem",
        url: item.url,
        sendUrl: item.sendUrl || item.url,
        itemKind: item.kind,
        masterUrl: item.masterUrl || "",
        frame: item.frame || "",
        title: item.title || "",
        thumbnail: item.thumbnail || "",
        tabUrl: window.top === window ? location.href : "",
      });
      if (res && res.ok) {
        row.classList.add("sent");
        act.innerHTML = CHECK_SVG;
        showMenuBanner(
          res.kind === "duplicate" ? "Already in BDDM." : "Sent to BDDM.",
          "ok"
        );
        setTimeout(() => { if (menuOpen) closeMenu(); }, 950);
      } else {
        row.disabled = false;
        act.innerHTML = DOWNLOAD_SVG;
        showMenuBanner((res && res.error) || "BDDM could not add this video.", "err");
      }
    } catch (e) {
      row.disabled = false;
      act.innerHTML = DOWNLOAD_SVG;
      showMenuBanner("Extension was reloaded. Refresh the page and try again.", "err");
    }
  }

  async function queryItemsOnce() {
    const active = getActiveVideo() || activeSnapshot;
    const payload = makeQueryPayload(active);
    try {
      const res = await api.runtime.sendMessage(payload);
      if (res && res.ok && Array.isArray(res.items)) return res.items;
    } catch (e) { /* extension reloaded */ }
    return [];
  }

  async function refreshMenuLive() {
    if (!menuOpen) return;
    const items = await queryItemsOnce();
    if (items.length > 0) {
      stopSearch();
      renderItems(items);
    } else if (searching && Date.now() >= searchDeadline) {
      stopSearch();
      renderNotFoundState();
    }
  }

  async function startQueryAndWait() {
    stopSearch();
    const items = await queryItemsOnce();
    if (items.length > 0) {
      setButtonState("idle", "Download with BDDM");
      renderItems(items);
      return;
    }
    // Item 221: wait up to 10 seconds for an HLS/DASH/file stream without
    // touching, auto-playing, or muting the player.
    searching = true;
    searchDeadline = Date.now() + WAIT_MS;
    setButtonState("wait", "Finding video…");
    renderSearchingState();
    positionMenu();

    searchPollTimer = setInterval(() => {
      refreshMenuLive().catch(() => {});
    }, POLL_MS);

    searchTimeoutTimer = setTimeout(() => {
      if (!searching) return;
      stopSearch();
      if (menuOpen && currentItems.length === 0) {
        renderNotFoundState();
      }
    }, WAIT_MS);
  }

  function showButtonFeedback(text, isErr) {
    if (!btn) return;
    setButtonState(isErr ? "err" : "idle", isErr ? (text.length > 36 ? "Download failed" : text) : "Download with BDDM");
    btn.title = text || "Download with BDDM";
    if (isErr) {
      setTimeout(() => {
        if (!btn) return;
        setButtonState("idle", "Download with BDDM");
      }, 3000);
    }
  }

  async function onClick() {
    const active = getActiveVideo();
    activeSnapshot = active;
    const story = typeof storyOf === "function" ? storyOf(location.href) : null;

    // Item 190: Instagram story pages keep their dedicated story media flow.
    if (story) {
      const storyMsg = {
        type: "igStoryDownload",
        pageUrl: location.href,
        videoDuration: active && Number.isFinite(active.duration) ? active.duration : 0,
      };
      try {
        const res = await api.runtime.sendMessage(storyMsg);
        if (res && res.ok === false && res.error) showButtonFeedback(res.error, true);
      } catch (e) { /* extension was reloaded */ }
      return;
    }

    // Item 204 & 209: Telegram Web virtual Service Worker stream & HLS URLs
    // must be fetched inside the tab and streamed to BDDM in chunks.
    const onTelegramWeb = typeof isTelegramWebHost === "function" && isTelegramWebHost(location.hostname);
    if (active && onTelegramWeb && typeof window.__bddmStartTelegramStream === "function") {
      let tgUrl = (typeof isTelegramStreamUrl === "function" && isTelegramStreamUrl(active.src)) ? active.src : "";
      if (!tgUrl && typeof window.__bddmResolveTelegramVideo === "function") {
        try { tgUrl = await window.__bddmResolveTelegramVideo(active.el); } catch (e) { tgUrl = ""; }
      }
      if (tgUrl) {
        try {
          const res = await window.__bddmStartTelegramStream({ url: tgUrl, title: pageTitle(active.el), pageUrl: location.href });
          if (res && res.ok === false && res.error) showButtonFeedback(res.error, true);
        } catch (e) { showButtonFeedback("Reload Telegram Web and try again.", true); }
        return;
      }
    }

    if (menuOpen) {
      closeMenu();
      return;
    }

    menuOpen = true;
    currentItems = [];
    showMenuBanner("", "");
    syncThemeAttr();
    if (menu) menu.classList.add("open");
    setButtonState("idle", "Download with BDDM");
    positionMenu();
    await startQueryAndWait();
  }

  // Live update notification from background when a new video/stream is captured.
  try {
    if (api && api.runtime && api.runtime.onMessage) {
      api.runtime.onMessage.addListener((msg) => {
        if (msg && msg.type === "bddm-videos-updated" && menuOpen) {
          refreshMenuLive().catch(() => {});
        }
      });
    }
  } catch (e) {}

  // Close menu on outside click or Escape key without breaking page clicks.
  document.addEventListener("pointerdown", (e) => {
    if (!menuOpen || !host) return;
    const path = e.composedPath && e.composedPath();
    if (path && path.indexOf(host) >= 0) return;
    if (e.target === host) return;
    closeMenu();
  }, true);

  document.addEventListener("keydown", (e) => {
    if (menuOpen && e.key === "Escape") {
      e.stopPropagation();
      closeMenu();
    }
  }, true);

  document.addEventListener("mouseover", (e) => {
    const v = e.target && e.target.closest && e.target.closest("video");
    if (v) {
      hoverId = uid(v);
      clearTimeout(hoverTimer);
      schedule();
      return;
    }
    if (host && (e.target === host || (host.shadowRoot && host.shadowRoot.contains && host.contains(e.target)))) {
      clearTimeout(hoverTimer);
      return;
    }
    if (host && host.contains(e.composedPath && e.composedPath()[0] || e.target)) {
      clearTimeout(hoverTimer);
      return;
    }
    clearTimeout(hoverTimer);
    hoverTimer = setTimeout(() => { hoverId = ""; schedule(); }, 200);
  }, true);

  document.addEventListener("mouseover", (e) => {
    const path = e.composedPath && e.composedPath();
    if (path && host && path.indexOf(host) >= 0) {
      clearTimeout(hoverTimer);
    }
  }, true);

  document.addEventListener("scroll", schedule, { capture: true, passive: true });
  window.addEventListener("resize", schedule, { passive: true });
  document.addEventListener("fullscreenchange", schedule);
  document.addEventListener("webkitfullscreenchange", schedule);
  document.addEventListener("loadedmetadata", schedule, true);
  document.addEventListener("play", schedule, true);
  document.addEventListener("pause", schedule, true);
  document.addEventListener("durationchange", schedule, true);

  const mo = new MutationObserver(schedule);
  mo.observe(document.documentElement, { childList: true, subtree: true });
  setInterval(schedule, 800);
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", schedule, { once: true });
  } else {
    schedule();
  }
})();
