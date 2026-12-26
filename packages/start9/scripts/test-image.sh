#!/usr/bin/env bash
# Run the package's image the way StartOS does, on made-up data: beside what 0.1 left, first account, sign-in and saving at
# every kind of address, the coach's way to Maple, the import, a backup, a restore onto an empty volume,
# and a phone refilling what that restore was missing. Usage: test-image.sh [image]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GOLDEN="$(cd "$HERE/../../.." && pwd)/server/tests/golden"
IMAGE="${1:-start9/erv-web/main:local}"
NAME="erv-image-test-$$"
VOL="$NAME"
VOL2="$NAME-restored"
NET="$NAME"
TMP="$(mktemp -d)"
PASSWORD="a made-up test password"
PORT="${PORT:-18099}"
docker() { "$HERE/docker.sh" "$@"; }
trap 'docker rm -f "$NAME" "$NAME-maple" >/dev/null 2>&1 || true; docker volume rm "$NAME" "$VOL2" >/dev/null 2>&1 || true; docker network rm "$NET" >/dev/null 2>&1 || true; rm -rf "$TMP"' EXIT

oks=0
ok() { echo "ok    $1"; oks=$((oks + 1)); }
fail() { echo "FAIL  $1" >&2; docker logs --tail 20 "$NAME" >&2 2>/dev/null || true; exit 1; }
is() { [[ "$2" == "$3" ]] && ok "$1" || fail "$1: got '$2', want '$3'. The last answer: $(head -c 300 "$TMP/out" 2>/dev/null)"; }

# The addresses a box has at once: .local, a LAN IP with a port, StartTunnel, a domain, Tor.
MAIN="https://box.local:49443"
OTHERS=("https://192.168.1.50:49443" "https://10.59.0.2:49443" "https://erv.example.com" "http://abcdefexample.onion")
ALSO="$(IFS=,; echo "${OTHERS[*]}")"
# ERV_OUTBOUND_ALLOW is what startos/main.ts adds when Maple Proxy is installed.
ENV=(-e ERV_PUBLIC_URL="$MAIN" -e ERV_ALSO_URLS="$ALSO" -e ERV_TIMEZONE=America/New_York -e ERV_OUTBOUND_ALLOW=maple-proxy.startos)

run() { docker run --rm -i -v "$VOL:/data" "${ENV[@]}" "$IMAGE" "$@"; }
shell() { docker run --rm -v "$VOL:/data" "${ENV[@]}" --entrypoint /bin/sh "$IMAGE" -c "$1"; }
start() {
  docker run -d --name "$NAME" --network "$NET" -v "$VOL:/data" -p "127.0.0.1:$PORT:3000" "${ENV[@]}" "$IMAGE" serve >/dev/null
  for _ in $(seq 60); do curl -fsS "http://127.0.0.1:$PORT/api/v1/health" >/dev/null 2>&1 && return; sleep 0.5; done
  fail "the server started"
}
stop() { docker stop -t 20 "$NAME" >/dev/null; docker rm "$NAME" >/dev/null; }
# call <address> <method> <path> [curl args…]: as a browser on that address; sets $code and $body.
call() {
  local at="$1" method="$2" path="$3"; shift 3
  curl -sS -X "$method" -H "Origin: $at" -w '\n%{http_code}' "$@" "http://127.0.0.1:$PORT/api/v1$path" > "$TMP/out"
  code="$(tail -1 "$TMP/out")"; body="$(sed '$d' "$TMP/out")"
}
JSON=(-H 'Content-Type: application/json')
login() {
  local status
  status="$(curl -sS -o /dev/null -D "$TMP/head" -w '%{http_code}' -H "Origin: $1" "${JSON[@]}" \
    -d "{\"username\":\"sam\",\"password\":\"$PASSWORD\",\"remember_device\":false}" "http://127.0.0.1:$PORT/api/v1/auth/login")"
  # The cookies are for https; pass them on by hand, as curl won't over http.
  sed -n 's/^[Ss]et-[Cc]ookie: \([^;]*\).*/\1/p' "$TMP/head" | paste -sd';' | sed 's/^/Cookie: /' > "$TMP/cookies"
  AUTH=(-H "@$TMP/cookies")
  is "sign in at $1" "$status" 200
}
H=/households/home
goal() { echo "{\"title\":\"$1\",\"metric_type\":\"strength_workouts\",\"target\":3}"; }
count() { call "$MAIN" GET "$H/$1?limit=200" "${AUTH[@]}"; jq '[.[] | arrays][0] | length' <<< "$body"; }

docker volume create "$VOL" >/dev/null
docker volume create "$VOL2" >/dev/null
docker network create "$NET" >/dev/null
# A pretend Maple Proxy, at a private address as on StartOS.
docker run -d --name "$NAME-maple" --network "$NET" --network-alias maple-proxy.startos python:3.12-alpine sh -c \
  'mkdir -p /w/v1 && echo "{\"object\":\"list\",\"data\":[{\"id\":\"made-up-model\",\"object\":\"model\"}]}" > /w/v1/models && cd /w && python3 -m http.server 8080' >/dev/null

# What the relay companion leaves on the volume.
shell 'echo "{\"old\":true}" > /data/state.json; echo old > /data/cookie.key'
key="$(unzip -p "$GOLDEN/phone.zip" manifest.json | jq -r .pubkey)"
echo "$PASSWORD" | run bootstrap --username sam --npub "$key" --password-stdin --household home --title Home >/dev/null
ok "create the first account"
# The two made-up exports carry different keys, unlike a real person's, so the account gets both.
docker run --rm -v "$VOL:/data" python:3.12-alpine python -c "import sqlite3,sys
c=sqlite3.connect('/data/server/erv.db')
c.execute(\"INSERT INTO user_nostr_keys (pubkey,user_id,label,added_utc) SELECT ?,id,'test','2024-01-01T00:00:00.000Z' FROM users\",(sys.argv[1],))
c.commit()" "$(unzip -p "$GOLDEN/relay.zip" manifest.json | jq -r .pubkey)"
start
curl -s "http://127.0.0.1:$PORT/" > "$TMP/page"
is "the web app is served" "$(grep -c '<div id="root"' "$TMP/page")" 1
script="$(grep -o '/assets/[^"]*\.js' "$TMP/page" | head -1)"
is "and its script" "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT$script")" 200

for at in "$MAIN" "${OTHERS[@]}"; do
  login "$at"
  call "$at" POST "$H/goals" "${AUTH[@]}" "${JSON[@]}" -d "$(goal "from $at")"
  is "save a change at $at" "$code" 201
done
call "https://evil.example" POST "$H/goals" "${AUTH[@]}" "${JSON[@]}" -d "$(goal no)"
is "another website can't save" "$code" 403
login "$MAIN"

call "$MAIN" GET /ai/settings "${AUTH[@]}"
maple="$(jq -r '[.. | objects | select(.label? == "Maple Proxy") | .base_url][0]' <<< "$body")"
is "Settings finds Maple Proxy" "$maple" http://maple-proxy.startos:8080
call "$MAIN" PUT /ai/settings "${AUTH[@]}" "${JSON[@]}" -d "{\"enabled\":true,\"provider\":\"MAPLE\",\"base_url\":\"$maple\",\"key_mode\":\"PROXY_HELD\"}"
is "turn on Maple" "$code" 200
call "$MAIN" GET /ai/models "${AUTH[@]}"
[[ "$code" == 200 && "$body" == *made-up-model* ]] && ok "the coach reaches Maple Proxy" || fail "the coach reaches Maple Proxy: $code $body"

# As the Import page does: both files up, a check, then the import, then the same again.
send() {
  call "$MAIN" POST "$H/import/files" "${AUTH[@]}" "${JSON[@]}" -d '{}'
  file="$(jq -r .id <<< "$body")"
  call "$MAIN" PUT "$H/import/files/$file?offset=0" "${AUTH[@]}" -H 'Content-Type: application/octet-stream' --data-binary "@$1"
  [[ "$code" == 200 ]] || fail "send $1: $code $body"
}
import() {
  call "$MAIN" POST "$H/import/runs" "${AUTH[@]}" "${JSON[@]}" -d "{\"phone\":\"$phone\",\"relay\":\"$relay\",\"dry_run\":$1}"
  echo "$code $(jq -r .status <<< "$body")"
}
send "$GOLDEN/phone.zip"; phone="$file"; send "$GOLDEN/relay.zip"; relay="$file"
none="$(count weight-workouts)"
is "check the made-up exports" "$(import true)" "200 ok"
is "a check writes nothing" "$(count weight-workouts)" "$none"
is "import them" "$(import false)" "200 ok"
lifts="$(count weight-workouts)"; runs="$(count cardio-sessions)"
(( lifts > none && runs > 0 )) && ok "$lifts weight workouts and $runs cardio sessions came in" || fail "workouts came in: $lifts, $runs"
send "$GOLDEN/phone.zip"; phone="$file"; send "$GOLDEN/relay.zip"; relay="$file"
is "import them again" "$(import false)" "200 ok"
is "and nothing is doubled" "$(count weight-workouts) $(count cardio-sessions)" "$lifts $runs"
goals="$(count goals)"
call "$MAIN" GET "$H/changes?limit=1" "${AUTH[@]}"; cursor="$(jq -r .next_cursor <<< "$body")"

# A run with its heart rate, as the phone sends one: the file, then the session naming it.
printf '{"samples":[{"epochSeconds":1717236000,"bpm":90},{"epochSeconds":1717236001,"bpm":95}]}' > "$TMP/hr"
gzip -nc "$TMP/hr" > "$TMP/hr.gz"
content="$(sha256sum "$TMP/hr" | cut -d' ' -f1)"
phone_sends() {
  call "$MAIN" POST "$H/files" "${AUTH[@]}" -H 'Content-Type: application/gzip' --data-binary "@$TMP/hr.gz"
  [[ "$code" == 20[01] ]] || fail "send the heart rate: $code $body"
  local sha; sha="$(jq -r .sha256 <<< "$body")"
  call "$MAIN" POST "$H/cardio-sessions" "${AUTH[@]}" "${JSON[@]}" -d "{\"external_id\":\"client:late-run\",\"date\":\"2024-06-01\",\"started_utc\":\"2024-06-01T10:00:00Z\",\"ended_utc\":\"2024-06-01T10:30:00Z\",\"logged_utc\":\"2024-06-01T10:30:00Z\",\"modality\":\"OUTDOOR\",\"source\":\"DURATION_TIMER\",\"duration_minutes\":30,\"activity\":{\"displayLabel\":\"Run\",\"builtin\":\"RUN\"},\"files\":[{\"role\":\"heart_rate\",\"sha256\":\"$sha\",\"content_sha256\":\"$content\"}]}"
  [[ "$code" == 20[01] ]] || fail "send the run: $code $body"
  run_id="$(jq -r .id <<< "$body")"
}
held() {
  call "$MAIN" POST "$H/sync/held" "${AUTH[@]}" "${JSON[@]}" -d "{\"files\":[{\"record_id\":\"$run_id\",\"content_sha256\":\"$content\"}]}"
  jq -r '.files[0].held' <<< "$body"
}
stop

# The same commands as startos/backups.ts, with a new, empty volume for the restore.
shell 'set -e; p=$(/usr/local/bin/erv-run backup); mv -f "$p" /data/server/backups/startos-backup.db'
docker run --rm -v "$VOL:/from:ro" -v "$VOL2:/to" --entrypoint /bin/sh "$IMAGE" -c 'cp -a /from/. /to/'
ok "back up"
is "the backup holds the database, files and secrets" \
  "$(docker run --rm -v "$VOL2:/data" --entrypoint /bin/sh "$IMAGE" -c 'cd /data/server; [ -s erv.db ] && [ -n "$(find files -type f)" ] && [ -n "$(find secrets -type f)" ] && echo yes')" yes
start; login "$MAIN"
call "$MAIN" POST "$H/goals" "${AUTH[@]}" "${JSON[@]}" -d "$(goal "after the backup")"
is "a goal made after the backup" "$code" 201
phone_sends
is "the phone's late run is held" "$(held)" true
stop

VOL="$VOL2"
run restore --from /data/server/backups/startos-backup.db >/dev/null
start; login "$MAIN"
is "the restore has every workout and goal" "$(count weight-workouts) $(count cardio-sessions) $(count goals)" "$lifts $runs $goals"
call "$MAIN" GET "$H/changes?limit=1&cursor=$cursor" "${AUTH[@]}"
is "devices are told to reload" "$code" 410
is "the late run is not held any more" "$(held)" false
phone_sends
is "the phone sends it again, and it is held" "$(held)" true
is "once" "$(count cardio-sessions)" "$((runs + 1))"
stop

is "0.1's files were left alone" "$(shell 'cat /data/state.json /data/cookie.key | tr -d "\n"')" '{"old":true}old'
is "the data folder is private" "$(shell 'stat -c %a /data/server')" 700
link="$(run reclaim sam | grep -o 'https://[^ ]*' | head -1)"
[[ "$link" == "$MAIN"/* ]] && ok "an account reset gives a link at the chosen address" || fail "reset link: $link"
start
call "$MAIN" GET /me/profile "${AUTH[@]}"
is "and signs the account out" "$code" 401
stop
run check >/dev/null && ok "the server's own check passes"
echo "all $oks ok"
