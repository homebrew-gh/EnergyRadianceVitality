#!/usr/bin/env bash
# Build ERV's StartOS package, from any folder: RELEASE_NOTES="…" ./packages/start9/build.sh
# StartOS takes a sideload as an update only when its version is higher, so when this version was
# already built, the number after the colon goes up.
set -euo pipefail

PKG="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="$PKG/erv-web_x86_64.s9pk"
VERSION_FILE="$PKG/startos/versions/$(sed -nE "s/.*current: v_([0-9_]+),.*/v\\1/p" "$PKG/startos/versions/index.ts" | tr _ .).ts"
export PATH="$HOME/.local/bin:$PATH"
cd "$PKG"

npm ci
# BUILT: the version built last, when its file isn't here (the Start9 release on GitHub).
if [[ -f "$OUT" ]]; then
  BUILT="$(start-cli s9pk inspect "$OUT" manifest | jq -r .version)"
  # Kept, because going back means sideloading it.
  cp -n "$OUT" "${OUT%.s9pk}_${BUILT/:/.}.s9pk"
fi
if [[ -n "${BUILT:-}" ]]; then node scripts/bump.mjs "$VERSION_FILE" "$BUILT"; fi
if [[ -n "${RELEASE_NOTES:-}" ]]; then node scripts/bump.mjs --notes "$VERSION_FILE" "$RELEASE_NOTES"; fi

make x86-import
make verify
if [[ -n "${SMOKE:-}" ]]; then scripts/test-image.sh; fi
echo ">> done: $OUT ($(start-cli s9pk inspect "$OUT" manifest | jq -r .version))"
echo ">> StartOS, Sideload, and pick that file"
