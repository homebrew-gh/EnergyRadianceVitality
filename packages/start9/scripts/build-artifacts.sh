#!/usr/bin/env bash
# Build the Vite site on the host and stage a runtime image context
# (the server itself is compiled inside the image, against Debian bookworm).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
IMAGE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../image" && pwd)"
OUT="$ROOT/packages/start9/.pack"

echo ">> vite build"
mkdir -p "$OUT"
rm -rf "$OUT/dist"
# Straight into .pack, so it doesn't replace the dist-server a local server may be showing.
(cd "$ROOT/apps/web/web" && npm ci && npx tsc -b && VITE_BACKEND=server npx vite build --outDir "$OUT/dist" --emptyOutDir)

rm -rf "$OUT/server"
mkdir -p "$OUT/server"
cp -a "$ROOT/server/Cargo.toml" "$ROOT/server/Cargo.lock" "$ROOT/server/src" "$ROOT/server/catalogs" "$OUT/server/"
cp "$IMAGE/entrypoint.sh" "$IMAGE/Dockerfile.runtime" "$OUT/"
mv "$OUT/Dockerfile.runtime" "$OUT/Dockerfile"
chmod 755 "$OUT/entrypoint.sh"
echo ">> wrote $OUT"
