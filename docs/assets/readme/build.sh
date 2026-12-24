#!/usr/bin/env bash
# Renders the README's hero pictures and download button from hero.html.
# Run it again after docs/screenshots was recorded again; it reads
# docs/screenshots/home/home_ready-phone_car-landscape_dark.webp and the app's own font.
#
# Usage: docs/assets/readme/build.sh      (needs Chrome or Chromium, and ImageMagick with WebP)
#   CHROME=/path/to/chrome docs/assets/readme/build.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

chrome="${CHROME:-}"
for name in google-chrome chromium chromium-browser; do
  [[ -n "$chrome" ]] || chrome="$(command -v "$name" || true)"
done
[[ -n "$chrome" ]] || { echo "Chrome or Chromium not found; set CHROME" >&2; exit 1; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

render() { # output width height query quality
  "$chrome" --headless --no-sandbox --disable-gpu --hide-scrollbars --allow-file-access-from-files \
    --user-data-dir="$work/profile" --default-background-color=00000000 --virtual-time-budget=3000 \
    --window-size="$2,$3" --screenshot="$work/shot.png" "file://$PWD/hero.html?$4" 2>/dev/null
  magick "$work/shot.png" -crop "$2x$3+0+0" +repage -define webp:method=6 -define webp:alpha-quality=100 -quality "$5" "$1"
  printf '%s %s bytes\n' "$1" "$(stat -c %s "$1")"
}

render hero.webp 1680 880 "layout=wide" 88
render hero-phone.webp 1080 836 "layout=phone" 88
render download.webp 900 160 "layout=button" 95
