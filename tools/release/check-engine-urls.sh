#!/usr/bin/env bash
# Release gate (#113): every file the app downloads must be live. Reads
# tools/release/engine-urls.txt (the engine catalog's downloads, pinned to
# SttEngineCatalog by SttEngineCatalogTest) and sends each URL an HTTP HEAD,
# following redirects. Fails unless every one answers 200 with the listed size
# as its Content-Length (when the server sends one). A draft engines release
# answers 404, so an app release can't ship a catalog that points at one.
#
#   tools/release/check-engine-urls.sh [<rev>]
#
#   <rev>   read the list from this commit of the repo in the current
#           directory (default: this checkout's working tree)
#
# HEAD requests only, as User-Agent marmalade-research-bot: curl -q reads no
# ~/.curlrc, and no auth header or other identity is sent. publish-public.sh
# runs this before it exports anything.
set -euo pipefail

die() { echo "check-engine-urls: $*" >&2; exit 2; }

LIST=tools/release/engine-urls.txt
if [ $# -gt 0 ]; then
  list=$(git show "$1:$LIST") || die "no $LIST in $1"
else
  list=$(cat "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)/$LIST")
fi

total=0 bad=0
while read -r url size; do
  case $url in ''|'#'*) continue ;; esac
  [[ $url == https://* && $size =~ ^[0-9]+$ ]] || die "bad line: $url $size"
  total=$((total + 1))
  # A failed connection leaves code 000; curl's own error goes to stderr.
  read -r code length < <(curl -q -sS -I -L --max-time 60 --retry 2 -A marmalade-research-bot \
    -o /dev/null -w '%{http_code} %header{content-length}\n' "$url" || true)
  length=${length//$'\r'/}
  if [ "${code:-000}" != 200 ]; then
    echo "FAIL ${code:-000} $url"; bad=$((bad + 1))
  elif [ -n "$length" ] && [ "$length" != "$size" ]; then
    echo "FAIL size $length, catalog says $size: $url"; bad=$((bad + 1))
  else
    echo "ok   $url"
  fi
done <<< "$list"

[ "$total" -gt 0 ] || die "$LIST lists no URLs"
if [ "$bad" -gt 0 ]; then
  echo "check-engine-urls: $bad of $total downloads are not live: publish their engines release (or fix the catalog) before releasing the app" >&2
  exit 1
fi
echo "check-engine-urls: all $total downloads live"
