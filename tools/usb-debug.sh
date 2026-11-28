#!/usr/bin/env bash
set -euo pipefail

if [ $# -eq 0 ]; then
  echo "Usage: tools/usb-debug.sh '<debugger command>'" >&2
  exit 2
fi

PKG="${BUCKET_PKG:-com.bucket}"
cmd="$*"
quoted="'${cmd//\'/\'\\\'\'}'"

out="$(adb shell "am broadcast -a com.bucket.DEBUG -p $PKG --es cmd $quoted")"

if ! grep -q 'Broadcast completed' <<<"$out"; then
  echo "$out" >&2
  exit 1
fi

result="$(sed -n 's/.*Broadcast completed: result=\(-\{0,1\}[0-9]*\).*/\1/p' <<<"$out" | head -1)"
if ! grep -q 'data="' <<<"$out"; then
  echo "No reply from the app: is the debug build running and past startup?" >&2
  exit 1
fi

awk 'BEGIN{p=0} { if (!p) { i=index($0, "data=\""); if (i) { p=1; $0=substr($0, i+6) } else next } print }' <<<"$out" |
  sed '$ s/"$//'

[ "$result" = "-1" ]
