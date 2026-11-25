#!/usr/bin/env bash
# Uploads a presentation (.html, .htm or .zip) to the Present app on a TV.
#
#   PRESENT_TV=192.168.1.50:8080 tools/upload.sh deck.html          # upload
#   PRESENT_TV=192.168.1.50:8080 tools/upload.sh --show deck.html   # upload and show it on the TV
#
# PRESENT_TV  the address and port shown at the top of Present's list on the TV (required)
# PRESENT_PIN the PIN shown next to it; asked for when needed, and the session is then remembered
#             in ~/.cache/present/<address>.cookies
# The Present app must be open on the TV.
set -euo pipefail

show=0
if [ "${1:-}" = "--show" ]; then show=1; shift; fi
if [ $# -ne 1 ] || [ ! -f "$1" ] || [ -z "${PRESENT_TV:-}" ]; then
  sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi

file=$1
tv=$PRESENT_TV
jar="$HOME/.cache/present/${tv//[:\/]/_}.cookies"
mkdir -p "$(dirname "$jar")"
chmod 700 "$(dirname "$jar")"

# call METHOD PATH [curl args...] sets $code (000 when the TV did not answer) and $body; true on HTTP 200.
# Android freezes Present when it is not on screen: the TV then accepts the connection but never answers,
# so give up after 15 seconds without any data instead of waiting forever.
code= body=
call() {
  local method=$1 path=$2 out; shift 2
  out=$(curl -sS -X "$method" -b "$jar" -c "$jar" -H 'X-Present: 1' -H 'Expect:' \
        --connect-timeout 5 --speed-limit 1 --speed-time 15 \
        -w '\n%{http_code}' "$@" "http://$tv$path" 2>/dev/null) || true
  code=${out##*$'\n'}
  body=${out%$'\n'*}
  [ "$code" = 200 ]
}
fail() { # message
  if [ "${code:-000}" = 000 ]; then
    echo "Present doesn't answer at $tv. Open Present on the TV: it only answers while it is on screen." >&2
  else
    echo "$1 (HTTP $code): $body" >&2
  fi
  exit 1
}

if ! call GET /api/list; then
  [ "$code" = 401 ] || fail "The TV refused the request"
  pin=${PRESENT_PIN:-}
  if [ -z "$pin" ]; then
    [ -t 0 ] || { echo "Not logged in: set PRESENT_PIN to the PIN shown on the TV." >&2; exit 1; }
    read -r -p "PIN shown on the TV: " pin
  fi
  call POST /api/login --data-binary "$pin" || fail "Login failed"
  chmod 600 "$jar"
fi

name=$(basename "$file")
query=$(python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$name")
call POST "/api/upload?name=$query" --data-binary "@$file" || fail "Upload failed"
id=$(printf '%s' "$body" | python3 -c 'import json, sys; print(json.load(sys.stdin)["id"])')
echo "Uploaded $name as \"$id\""

if [ $show = 1 ]; then
  if call POST "/api/open?id=$id"; then
    echo "Showing it on the TV"
  else
    echo "Uploaded, but could not show it (HTTP $code): open Present on the TV" >&2
    exit 1
  fi
fi
