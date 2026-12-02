#!/bin/sh
# Starts the relay locally with `wrangler dev` (workerd, no Cloudflare
# account needed) and runs the Go client tests in ../phonerelay against it.
# Messages expire after 3 s here so the expiry test is quick.
set -eu
cd "$(dirname "$0")"
PORT="${PORT:-8799}"
if curl -fsS "http://127.0.0.1:$PORT/v1/health" >/dev/null 2>&1; then
  echo "port $PORT is already in use (set PORT=...)"; exit 1
fi
STATE="$(mktemp -d)"
# setsid: wrangler leads its own process group, so cleanup also stops workerd.
setsid npx wrangler dev --port "$PORT" --ip 127.0.0.1 --persist-to "$STATE" \
  --var MSG_TTL_SECONDS:3 </dev/null >"$STATE/wrangler.log" 2>&1 &
PID=$!
cleanup() {
  if [ -n "${KEEP_LOG:-}" ]; then cp "$STATE/wrangler.log" "$KEEP_LOG"; fi
  kill -TERM "-$PID" 2>/dev/null || true
  sleep 1
  rm -rf "$STATE"
}
trap cleanup EXIT INT TERM
i=0
until curl -fsS "http://127.0.0.1:$PORT/v1/health" >/dev/null 2>&1; do
  i=$((i + 1))
  if [ "$i" -gt 120 ]; then echo "relay did not start:"; cat "$STATE/wrangler.log"; exit 1; fi
  sleep 0.5
done
cd ..
BDDM_RELAY_URL="http://127.0.0.1:$PORT" BDDM_RELAY_SHORT_TTL=1 go test -count=1 -v ./phonerelay/
