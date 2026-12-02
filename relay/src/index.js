// BDDM phone-to-PC relay.
//
// The relay is a dumb, authenticated mailbox. Phone and PC share a 32-byte
// pairing secret (exchanged by QR code, item 62). From it both sides derive:
//   - the channel id   (public, in the URL, unguessable),
//   - the access token (Bearer token, the relay keeps only its SHA-256),
//   - the AES-256-GCM key (never sent to the relay).
// The relay only ever sees opaque ciphertext. See ../docs/PHONE-PC-RELAY.md.
//
// One Durable Object (SQLite-backed, allowed on Workers Free) per channel.

import { DurableObject } from "cloudflare:workers";

export const LIMITS = {
  maxBodyBytes: 64 * 1024, // one encrypted message
  maxQueuedPerBox: 1000, // waiting messages per mailbox
  maxPostsPerHour: 600, // per channel, in-memory window
  maxFetch: 100, // messages per GET
  defaultFetch: 50,
  maxAckIds: 500,
  maxMsgIdLen: 64,
  badAuthWindowMs: 10 * 60 * 1000,
  badAuthMax: 20, // wrong tokens per channel per window before 429
  seenWriteEveryMs: 60 * 1000, // persist last-seen at most once a minute
  onlineWithinMs: 90 * 1000, // "online" if seen within this
  idlePurgeMs: 180 * 24 * 3600 * 1000, // forget a channel idle this long
};

const CHANNEL_RE = /^[A-Za-z0-9_-]{22}$/; // base64url of 16 bytes
const TOKEN_RE = /^[A-Za-z0-9_-]{43}$/; // base64url of 32 bytes
const MSGID_RE = /^[A-Za-z0-9_.:-]{1,64}$/;
const BOXES = new Set(["pc", "phone"]);

function json(status, obj, extra = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      ...extra,
    },
  });
}
const err = (status, code, extra) => json(status, { error: code }, extra);

function b64url(bytes) {
  let s = "";
  const u = new Uint8Array(bytes);
  for (let i = 0; i < u.length; i += 0x8000) {
    s += String.fromCharCode.apply(null, u.subarray(i, i + 0x8000));
  }
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function sha256hex(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqualStr(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}

// ---- Worker entry: cheap validation, then hand off to the channel's DO ----

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean);

    if (parts.length === 2 && parts[0] === "v1" && parts[1] === "health") {
      return json(200, { ok: true, service: "bddm-relay", v: 1 });
    }
    if (parts[0] !== "v1" || parts.length < 2) return err(404, "not_found");

    const channel = parts[1];
    if (!CHANNEL_RE.test(channel)) return err(404, "not_found");

    const auth = request.headers.get("authorization") || "";
    const m = /^Bearer ([A-Za-z0-9_-]+)$/.exec(auth);
    if (!m || !TOKEN_RE.test(m[1])) return err(401, "unauthorized");

    // Reject oversized bodies before they reach (and bill) the DO.
    const len = Number(request.headers.get("content-length") || "0");
    if (len > LIMITS.maxBodyBytes + 1024) return err(413, "too_large");

    const stub = env.CHANNEL.get(env.CHANNEL.idFromName(channel));
    return stub.fetch(request);
  },
};

// ---- One Durable Object per channel ----

export class Channel extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.env = env;
    this.sql = ctx.storage.sql;
    this.ensureSchema();
    this.seen = {}; // box -> ms (in memory, newest)
    this.posts = []; // timestamps of recent posts (rate limit)
    this.badAuth = []; // timestamps of wrong-token attempts
  }

  ensureSchema() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS msgs (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        box TEXT NOT NULL,
        created INTEGER NOT NULL,
        expires INTEGER NOT NULL,
        cid TEXT,
        body BLOB NOT NULL
      );
      CREATE INDEX IF NOT EXISTS msgs_box ON msgs(box, id);
      CREATE INDEX IF NOT EXISTS msgs_exp ON msgs(expires);
      CREATE UNIQUE INDEX IF NOT EXISTS msgs_cid ON msgs(box, cid) WHERE cid IS NOT NULL;
    `);
  }

  ttlMs() {
    const s = Number(this.env.MSG_TTL_SECONDS || "2592000");
    return (Number.isFinite(s) && s > 0 ? s : 2592000) * 1000;
  }

  meta(k) {
    const r = this.sql.exec("SELECT v FROM meta WHERE k = ?", k).toArray();
    return r.length ? r[0].v : null;
  }
  setMeta(k, v) {
    this.sql.exec("INSERT INTO meta(k, v) VALUES(?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v", k, String(v));
  }

  // First valid-looking token binds the channel (trust on first use). The
  // channel id is derived from the pairing secret, so nobody without the
  // secret can find the channel to claim it first.
  async authorize(request, now) {
    this.badAuth = this.badAuth.filter((t) => now - t < LIMITS.badAuthWindowMs);
    if (this.badAuth.length >= LIMITS.badAuthMax) return err(429, "too_many_bad_tokens", { "retry-after": "600" });
    const token = (request.headers.get("authorization") || "").slice(7);
    const hash = await sha256hex(token);
    const bound = this.meta("token_sha256");
    if (bound === null) {
      this.setMeta("token_sha256", hash);
      this.setMeta("created", now);
      return null;
    }
    if (timingSafeEqualStr(bound, hash)) return null;
    this.badAuth.push(now);
    return err(401, "unauthorized");
  }

  markSeen(box, now) {
    this.seen[box] = now;
    const stored = Number(this.meta("seen_" + box) || "0");
    if (now - stored >= LIMITS.seenWriteEveryMs) this.setMeta("seen_" + box, now);
  }
  lastSeen(box) {
    const stored = Number(this.meta("seen_" + box) || "0");
    return Math.max(stored, this.seen[box] || 0);
  }

  purgeExpired(now) {
    this.sql.exec("DELETE FROM msgs WHERE expires <= ?", now);
  }

  async scheduleAlarm(now) {
    const r = this.sql.exec("SELECT MIN(expires) AS e FROM msgs").toArray();
    const next = r.length && r[0].e != null ? Number(r[0].e) : now + LIMITS.idlePurgeMs;
    const cur = await this.ctx.storage.getAlarm();
    if (cur === null || next < cur) await this.ctx.storage.setAlarm(next);
  }

  async alarm() {
    const now = Date.now();
    this.purgeExpired(now);
    const left = this.sql.exec("SELECT COUNT(*) AS n FROM msgs").one().n;
    if (left === 0) {
      const last = Math.max(Number(this.meta("created") || "0"), this.lastSeen("pc"), this.lastSeen("phone"));
      if (now - last >= LIMITS.idlePurgeMs) {
        await this.ctx.storage.deleteAll(); // forget the abandoned channel
        this.wiped = true;
        return;
      }
      await this.ctx.storage.setAlarm(last + LIMITS.idlePurgeMs);
      return;
    }
    const next = this.sql.exec("SELECT MIN(expires) AS e FROM msgs").one().e;
    await this.ctx.storage.setAlarm(Number(next));
  }

  async fetch(request) {
    const now = Date.now();
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean); // v1, channel, ...
    const rest = parts.slice(2);
    if (this.wiped) {
      this.ensureSchema();
      this.wiped = false;
    }

    const denied = await this.authorize(request, now);
    if (denied) return denied;

    // GET /v1/{ch}/status
    if (rest.length === 1 && rest[0] === "status" && request.method === "GET") {
      return this.status(now);
    }
    // DELETE /v1/{ch}  (unpair: wipe everything)
    if (rest.length === 0 && request.method === "DELETE") {
      await this.ctx.storage.deleteAlarm();
      await this.ctx.storage.deleteAll();
      this.wiped = true; // tables come back only if the channel is used again
      this.seen = {};
      return json(200, { ok: true });
    }

    const box = rest[0];
    if (!BOXES.has(box)) return err(404, "not_found");

    if (rest.length === 2 && rest[1] === "msgs") {
      if (request.method === "POST") return this.post(request, box, now);
      if (request.method === "GET") return this.list(url, box, now);
      return err(405, "method_not_allowed");
    }
    if (rest.length === 2 && rest[1] === "ack" && request.method === "POST") {
      return this.ack(request, box, now);
    }
    if (rest.length === 3 && rest[1] === "msgs" && request.method === "DELETE") {
      return this.ackIds([rest[2]], box, now);
    }
    if (rest.length === 2 && rest[1] === "seen" && request.method === "POST") {
      this.markSeen(box, now);
      return json(200, { ok: true });
    }
    return err(404, "not_found");
  }

  status(now) {
    const out = { now, onlineWithinMs: LIMITS.onlineWithinMs };
    for (const box of BOXES) {
      const seen = this.lastSeen(box);
      const queued = this.sql.exec("SELECT COUNT(*) AS n FROM msgs WHERE box = ? AND expires > ?", box, now).one().n;
      out[box] = { lastSeen: seen || null, online: seen > 0 && now - seen <= LIMITS.onlineWithinMs, queued };
    }
    return json(200, out);
  }

  async post(request, box, now) {
    this.posts = this.posts.filter((t) => now - t < 3600 * 1000);
    if (this.posts.length >= LIMITS.maxPostsPerHour) return err(429, "rate_limited", { "retry-after": "60" });

    const cid = request.headers.get("x-bddm-msg-id");
    if (cid !== null && !MSGID_RE.test(cid)) return err(400, "bad_msg_id");

    const buf = await request.arrayBuffer();
    if (buf.byteLength > LIMITS.maxBodyBytes) return err(413, "too_large");
    // Envelope v1: 1 version byte + 12 nonce + >=16 tag.
    if (buf.byteLength < 29 || new Uint8Array(buf)[0] !== 1) return err(400, "bad_envelope");

    this.purgeExpired(now);
    if (cid !== null) {
      const dup = this.sql.exec("SELECT id, expires FROM msgs WHERE box = ? AND cid = ?", box, cid).toArray();
      if (dup.length) return json(200, { id: String(dup[0].id), expiresAt: Number(dup[0].expires), duplicate: true });
    }
    const n = this.sql.exec("SELECT COUNT(*) AS n FROM msgs WHERE box = ?", box).one().n;
    if (n >= LIMITS.maxQueuedPerBox) return err(507, "mailbox_full");

    const expires = now + this.ttlMs();
    const row = this.sql
      .exec("INSERT INTO msgs(box, created, expires, cid, body) VALUES(?, ?, ?, ?, ?) RETURNING id", box, now, expires, cid, buf)
      .one();
    this.posts.push(now);
    await this.scheduleAlarm(now);
    return json(201, { id: String(row.id), expiresAt: expires });
  }

  list(url, box, now) {
    this.markSeen(box, now); // the mailbox owner is polling: it is online
    let limit = Number(url.searchParams.get("limit") || LIMITS.defaultFetch);
    if (!Number.isInteger(limit) || limit < 1) limit = LIMITS.defaultFetch;
    limit = Math.min(limit, LIMITS.maxFetch);
    const after = Number(url.searchParams.get("after") || "0");
    const rows = this.sql
      .exec(
        "SELECT id, created, expires, body FROM msgs WHERE box = ? AND id > ? AND expires > ? ORDER BY id LIMIT ?",
        box,
        Number.isFinite(after) ? after : 0,
        now,
        limit + 1,
      )
      .toArray();
    const more = rows.length > limit;
    const messages = rows.slice(0, limit).map((r) => ({
      id: String(r.id),
      createdAt: Number(r.created),
      expiresAt: Number(r.expires),
      body: b64url(r.body),
    }));
    return json(200, { messages, more });
  }

  async ack(request, box, now) {
    let ids;
    try {
      ids = (await request.json()).ids;
    } catch {
      return err(400, "bad_json");
    }
    if (!Array.isArray(ids) || ids.length > LIMITS.maxAckIds) return err(400, "bad_ids");
    return this.ackIds(ids, box, now);
  }

  ackIds(ids, box, now) {
    this.markSeen(box, now);
    let deleted = 0;
    for (const raw of ids) {
      const id = Number(raw);
      if (!Number.isSafeInteger(id) || id < 1) continue;
      deleted += this.sql.exec("DELETE FROM msgs WHERE box = ? AND id = ?", box, id).rowsWritten > 0 ? 1 : 0;
    }
    return json(200, { deleted });
  }
}
