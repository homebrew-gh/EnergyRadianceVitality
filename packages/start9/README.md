# ERV StartOS package (ERV's own server)

Runs [`server/`](../../server/), on the shared `homebrew-server` crate, as a `.s9pk` for **StartOS 0.4.x**. The server also serves the
web app (`VITE_BACKEND=server`). Its data folder is `/data/server` on the `main` volume.

It installs over the relay companion (`erv-web` 0.1) as an update and leaves that one's `state.json` and `cookie.key` alone.

- **Addresses:** the package reads every address StartOS gives the Web UI and passes them to the server (`ERV_PUBLIC_URL`,
  `ERV_ALSO_URLS`), restarting it when they change.
- **Actions:** Create First Account, Choose Link Address (which address links use), Reset an Account, Remove Old Key
  (the two files 0.1 left).
- **Backups** snapshot the database first and restore through `erv restore`, which makes every device reload.
- **Maple Proxy** is optional. When it is installed, the server may reach it for the AI coach.

Installing, importing and going back are in [`docs/START9_SERVER.md`](../../docs/START9_SERVER.md).

## Build

Needs start-cli 0.4+, Node.js 22+, Docker, jq, and `squashfs-tools` with `squashfs-tools-ng`. Run it in your own terminal:

```bash
RELEASE_NOTES="What changed." ./packages/start9/build.sh
```

It installs the web packages fresh, builds the web app, compiles the server inside the image and packs `erv-web_x86_64.s9pk`. StartOS takes a
sideload as an update only when the version is higher and the developer key is the same, so when the version in
the current file under `startos/versions/` was already built, `build.sh` raises the number after the colon. It
keeps the previous `.s9pk` beside the new one, for going back. `SMOKE=1` also runs the image test.

## Checks

```bash
cd packages/start9
npm run check && npm test
scripts/build-image-import.sh   # the image alone
scripts/test-image.sh           # runs it on made-up data
```

| Path | Purpose |
|------|---------|
| `startos/` | TypeScript SDK (manifest, main, actions, interfaces) |
| `image/` | The image that builds and runs the server and serves the web app |
| `scripts/` | Build and pack helpers, and the image test |
| `instructions.md` | Shown in StartOS |
