#!/usr/bin/env bash
# Adds a Cloudflare TURN key to the server, so live view also connects on mobile networks that block direct calls.
# Make the key at dash.cloudflare.com > Realtime > TURN Server > Create. Usage: scripts/set-turn.sh [ssh-host] [server-dir]
set -euo pipefail
HOST=${1:-pi}; DIR=${2:-puppycam}
read -rp "TURN key ID: " ID
read -rsp "TURN API token (hidden): " TOKEN; echo
[[ $ID =~ ^[A-Za-z0-9]+$ && -n $TOKEN ]] || { echo "That does not look like a key ID and token."; exit 1; }
# Sent over stdin, so the token never shows up in a process list or shell history.
printf '%s\n%s\n' "$ID" "$TOKEN" | ssh "$HOST" "DIR=$DIR bash -s" <<'REMOTE'
set -euo pipefail
read -r ID; read -r TOKEN
cd ~/"$DIR"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d '{"ttl":60}' "https://rtc.live.cloudflare.com/v1/turn/keys/$ID/credentials/generate-ice-servers")
[[ $code == 2* ]] || { echo "Cloudflare refused that key ($code). Nothing was changed."; exit 1; }
touch .env; chmod 600 .env
grep -v '^TURN_KEY_ID=\|^TURN_KEY_TOKEN=' .env > .env.new || true
printf 'TURN_KEY_ID=%s\nTURN_KEY_TOKEN=%s\n' "$ID" "$TOKEN" >> .env.new
mv .env.new .env; chmod 600 .env
# The server caches its ICE list for 6 hours; clear it so the relay is used at once.
node/bin/node -e 'const {DatabaseSync}=require("node:sqlite");new DatabaseSync("data/puppycam.db").prepare("DELETE FROM kv WHERE k=?").run("ice")'
pm2 restart puppycam --update-env >/dev/null && pm2 save >/dev/null
echo "Relay is on. Live view now falls back to Cloudflare's relay when a direct call is blocked."
REMOTE
