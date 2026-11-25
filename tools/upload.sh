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

call() { # method path [curl args...]; prints the body, returns non-zero on HTTP errors
  local method=$1 path=$2; shift 2
  local out code
  out=$(curl -sS -X "$method" -b "$jar" -c "$jar" -H 'X-Present: 1' -H 'Expect:' -w '\n%{http_code}' "$@" "http://$tv$path") || {
    echo "Can't reach the TV at $tv. Is Present open on it?" >&2; return 1; }
  code=${out##*$'\n'}
  body=${out%$'\n'*}
  printf '%s\n' "$body"
  [ "$code" = 200 ] || return 1
}

if ! call GET /api/list >/dev/null 2>&1; then
  pin=${PRESENT_PIN:-}
  [ -n "$pin" ] || read -r -p "PIN shown on the TV: " pin
  call POST /api/login --data-binary "$pin" >/dev/null || { echo "Login failed (wrong PIN?)" >&2; exit 1; }
  chmod 600 "$jar"
fi

name=$(basename "$file")
query=$(python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$name")
result=$(call POST "/api/upload?name=$query" --data-binary "@$file") || { echo "Upload failed: $result" >&2; exit 1; }
id=$(printf '%s' "$result" | python3 -c 'import json, sys; print(json.load(sys.stdin)["id"])')
echo "Uploaded $name as \"$id\""

if [ $show = 1 ]; then
  call POST "/api/open?id=$id" >/dev/null && echo "Showing it on the TV" || echo "Uploaded, but could not show it: open Present on the TV" >&2
fi
