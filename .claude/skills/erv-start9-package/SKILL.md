---
name: erv-start9-package
description: Builds and ships the ERV StartOS .s9pk package with correct version bumps, release notes, and sideload update flow. Use when packaging StartOS, sideloading, bump-version, erv-web.s9pk, start-cli, packages/start9, or StartOS companion deployment.
---

# ERV StartOS package

Bundles ERV's own server (`server/`) and the web app built for it into a `.s9pk` for **StartOS 0.4.x**. It replaces the relay companion (`apps/web/server`) under the same package id, `erv-web`. Installing, importing and going back: [`docs/START9_SERVER.md`](../../../docs/START9_SERVER.md).

Also see `.claude/rules/start9-update-package.md` (path-scoped rule under `packages/start9/**`; Cursor copy in `.cursor/rules/start9-update-package.mdc`).

## Prereqs

- **start-cli** 0.4+ — [StartOS packaging guide](https://docs.start9.com/packaging/0.4.0.x/environment-setup.html)
- Node.js 22+, npm, Docker
- **squashfs-tools** + **squashfs-tools-ng** (`mksquashfs`, `tar2sqfs`), jq

## One-shot build (preferred)

**Run in an external terminal** — not via Claude Code or any other agent (CPU-heavy, competes with IDE).

From repo root:

```bash
RELEASE_NOTES="Short summary of this build." ./packages/start9/build.sh
```

What `build.sh` does:

1. Keeps the last built `.s9pk` under its version, and raises the revision (`1.0.0:0` → `1.0.0:1`) if this version was already built
2. `make x86-import`: installs the web packages fresh, builds the web app, compiles the server inside the image, packs `packages/start9/erv-web_x86_64.s9pk`
3. With `SMOKE=1`, `scripts/test-image.sh`: runs the image on made-up data

## Version bump rules

StartOS only upgrades in place when the new package has a **higher version**. Re-sideloading the same version forces uninstall first.

**Wrapper-only changes** (web UI + server binary): bump **downstream** in the current file under `packages/start9/startos/versions/` (e.g. `v1.0.0.0.ts`).

Edit `releaseNotes.en_US` to describe what changed. `build.sh` sets the notes when `RELEASE_NOTES` is set.

## Install / update

**UI:** StartOS → **Sideload** → upload `erv-web_x86_64.s9pk`.

**CLI (same LAN):**

```bash
start-cli package install erv-web 1.0.0:1 --sideload packages/start9/erv-web_x86_64.s9pk
```

Use the version printed by `build.sh`. ARM hardware: `make arm-import` in `packages/start9/`.

**First-time CLI config** (`~/.startos/config.yaml`):

```yaml
host: http://YOUR-START9-HOST.local
```

Then `cd packages/start9 && make install`.

## Schema migrations (rare)

Most ERV bumps are wrapper-only. If user data / store schema must migrate:

1. Rename current version file to match old version (e.g. `v1.0.0.0.ts`)
2. Add it to `other` in `startos/versions/index.ts`
3. Create new current version file with `up` / `down` migrations

See [StartOS Versions docs](https://docs.start9.com/packaging/0.4.0.x/versions.html).

## Layout

| Path | Purpose |
|------|---------|
| `packages/start9/startos/` | TypeScript SDK (manifest, main, interfaces) |
| `packages/start9/scripts/` | Host-build + docker-import helpers |
| `packages/start9/image/` | The image |
| `server/` | ERV's own server (Rust) |
| `apps/web/web/` | React SPA |


## Do not

- Ship a sideloadable rebuild without bumping version
- Skip release notes on builds the user will install
- Run full `build.sh` inside the agent unless explicitly requested

## Related skill

For Gradle / Vite / Cargo verification without packing: **erv-build-verify**.
