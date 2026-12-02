# BDDM relay

A tiny Cloudflare Worker that passes **end-to-end encrypted** links from the
BDDM phone app to the BDDM PC app (items 61-64). It runs on the Cloudflare
**Workers Free** plan and stores only ciphertext it cannot read.

The full protocol (key derivation, envelope format, API, limits, test
vectors, Kotlin sketch) is in [`../docs/PHONE-PC-RELAY.md`](../docs/PHONE-PC-RELAY.md).
The PC-side Go client lives in [`../phonerelay`](../phonerelay).

## Layout

| Path | What |
|---|---|
| `src/index.js` | Worker entry + `Channel` Durable Object (one per paired phone/PC) |
| `wrangler.toml` | Config. No account id, no secrets. |
| `test.sh` | Runs the relay locally with `wrangler dev` and the Go tests against it |

## Run the tests (no Cloudflare account needed)

Needs Node 20+ and Go.

    cd relay
    npm ci
    npm test          # = sh ./test.sh

`test.sh` starts `wrangler dev` (local workerd) on port 8799 with a 3-second
message lifetime, then runs `go test ./phonerelay/`: encrypt, post, fetch,
decrypt, ack, offline queue and paging, separate mailboxes, strangers locked
out, bad input, unpair, expiry.

## Free-plan fit

Cloudflare free limits (reset daily at 00:00 UTC):

| Resource | Free limit | BDDM use (one pair, PC open 24 h, polling every 30 s) |
|---|---|---|
| Worker requests | 100,000 / day | about 3,000 |
| Durable Object requests | 100,000 / day | about 3,000 |
| Durable Object duration | 13,000 GB-s / day | a few GB-s (each request is milliseconds; no long-polling) |
| SQLite rows written | 100,000 / day | under 2,000 (last-seen is saved at most once a minute; a message is a handful of rows) |
| SQLite rows read | 5,000,000 / day | a few thousand |
| SQLite storage | 5 GB total | kilobytes |
| CPU per request | 10 ms | well under |

On the free plan Cloudflare refuses requests over a limit instead of
charging, so the relay can never cost money.

## Deploy (needs the owner's Cloudflare account)

1. A free Cloudflare account. Open **Workers & Pages** once in the dashboard
   so a `*.workers.dev` subdomain is chosen.
2. Either
   - `npx wrangler login` (opens a browser to approve), or
   - an API token made from the **"Edit Cloudflare Workers"** template,
     limited to that one account, put in the environment as
     `CLOUDFLARE_API_TOKEN`, together with `CLOUDFLARE_ACCOUNT_ID`.
     (Never commit either.)
3. `cd relay && npm ci && npx wrangler deploy`

The relay URL (`https://bddm-relay.<subdomain>.workers.dev`) then goes into
the PC app, which puts it in the pairing QR code (item 62).
