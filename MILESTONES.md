# Milestones and their bars

Each milestone closes against the bar written here **before work on it starts**. Only Sam marks a
milestone complete; until then a finished one stays **In review**. A bar changes only in writing, in this
file, with the reason, before the work it covers.

Rule names (`O3`, `H1`, `B1`) are in [`INVARIANTS.md`](INVARIANTS.md), section numbers and questions
(`Q1`) in [`SCHEMA.md`](SCHEMA.md), proposals (`E1`) in [`PROPOSALS.md`](PROPOSALS.md). These milestones
have nothing to do with the AI coach's own M0–M5 in `docs/architecture/`.

| # | Milestone | Where | State |
|---|---|---|---|
| — | Two full exports | `app/`, `apps/web` | Confirmed by Sam, 24 Dec 2026 |
| M0 | Spec | this repo | **Complete** (closed by Sam, 24 Dec 2026) |
| M1 | Server core on the shared crate | `server/`, plus crate changes | **Complete** (closed by Sam, 24 Dec 2026) |
| M2 | Importer, on synthetic exports | `server/` | **Complete** (closed by Sam, 26 Dec 2026) |
| M3 | Sam's real import | Sam's machine, then the box | Practice run passed 26 Dec 2026; the real run comes with M7's package |
| M4 | Web app on the server | `apps/web/web`, `server/` | Built, waiting for Sam |
| M5 | The phone's new database, with no server | `app/` | **In progress.** On Sam's phone since 27 Dec 2026, with all counts; its week of use is running |
| M6 | The phone and the server | `app/`, `server/`, plus crate changes | **In progress.** Built, and walked on an emulator; Sam's phone is open |
| M7 | Start9 package and switch-over | `packages/start9` | Package 1.0.0 is on the box (26 Dec 2026); its checks there and the switch-over remain |
| M8 | Equipment shown in CypherLog | `server/`, `apps/web/web`, `app/`, CypherLog | Not started |

**Order of work:** M1, M2, M3's practice run on Sam's machine, M4, M7's package with M3's real run on the
box, M5, M6, M7's switch-over, M8. M5 can go earlier, because it needs no server.

**Why the phone comes in two updates.** M5 changes where the phone keeps its data and nothing else. M6
adds the server. Each is a smaller step, and if something is wrong it is clear which one caused it. Sam
exports everything again before installing each.

**Every milestone's bar also includes:** `cargo test` and `cargo clippy -- -D warnings` pass in `server/`
(for Rust); `npm test`, `npm run typecheck` and `npm run build` pass (for web); `./gradlew testDebugUnitTest`
and `assembleDebug` pass (for Android). No earlier test was weakened, skipped or deleted. Each new test was
seen to fail first. The report gives exact pass and fail counts. The specs changed in the same commits as
the code that needed them. No test, fixture, log or commit holds Sam's real data. `apps/web/server`, the
relays, Blossom and the installed apps are untouched until M7 says otherwise, and nothing is ever deleted
from a relay or Blossom. Sam makes the signed Android releases and the Start9 builds.

## M0. Spec

**Bar:**
- `SCHEMA.md`, `INVARIANTS.md`, this file and `PROPOSALS.md` exist and agree with each other and with
  BACKEND.md, the crate and `docs/EXPORT_FORMAT.md`, or say where and why they differ.
- Every store and type in both exports has a place in SCHEMA §8.4, or the spec says why not.
- Every point Sam decided on 24 Dec 2026 is in the spec.
- Sam has answered SCHEMA §12 and accepted, changed or withdrawn each proposal.
- No server code was written.

## M1. Server core on the shared crate

**Bar:**
- `server/` builds one binary, `erv`, on `homebrew-server` at a pinned revision, with the commands of B §13.
- The accepted crate changes (E1, E2, E4, E7) are made in `homebrew-server` first, with their own tests.
  Nothing in the crate names ERV.
- Every table in SCHEMA §2 exists in migrations. Every route in §3 except the importer and `/ai` is served
  and listed in `docs/openapi.json`.
- Detail files, previews, `/series`, `/sync/match`, `/sync/held` and `/share` work as written.
- Cards (§4) and the MCP tools (§5) work.
- Rules **H6–H10** (server side) and Part B's M1 rows each have a passing test.
- The ten-year history is generated, its speed and its real size on disk are measured, and SCHEMA §2.4's
  estimate is replaced by the measured figure.

## M2. Importer, on synthetic exports

**Bar:**
- The import routes and `erv import` do everything in SCHEMA §8: both files, dry run, report, count check,
  held back entries, second run.
- The builders, the golden files from the real exporters and the large pair exist.
- Rules **H1–H5** and **B3, B4, B5, B11, B14, B18** (the importer's parts) each have a passing test, and
  every planted error is caught.
- E3 is carried into BACKEND §15.
- Memory stays under 300 MB while importing a phone export of 2 GB.
- Sam has seen the golden files' report, to know what the real one will look like.

## M3. Sam's real import

Sam runs it. The files stay on Sam's machines. What Claude needs from it, Sam reads out.

**Bar:**
- **Practice, on Sam's machine:** a dry run of both exports, then a real run into a throwaway data folder, then
  the same again, which adds nothing.
- Sam compares the report with the phone's Export screen and the app: workouts, cardio, GPS routes and points,
  heart rate samples, body days, photos, fasts, library, programs. A sample of workouts is opened and looks
  right, one with a route and one with heart rate among them.
- Sam has gone through what was only on the relays, what was held back and what differed.
- **For real, on the box,** with fresh exports made that day, with the same checks.
- The real run is confirmed by Sam in writing here, with the date and no numbers.

## M4. Web app on the server

**Bar:**
- Every page works from the server: library, builder, planner, routines, catalogs, equipment, profile, standards,
  progress, media, settings. Sign-in with a browser signer, a bunker or a password.
- The builder saves with `expected_version`, shows both versions on a clash, and keeps unfinished work in drafts that
  follow Sam to another browser. Drafts from the relay export are there.
- Maps and heart rate graphs show full recordings. Body photos appear nowhere (H7).
- E5 is in the crate. Maple works through the new server with the key encrypted, a review is saved as a record, and the preview equals what is sent.
- Each person can choose Maple, an agent of their own, or no coach. Agent keys are made and removed in Settings, and heart rate is a setting on each, off at first.
- The approval list shows agents' drafts.
- The shared visual design, light and dark, and title-case labels are kept.
- Relay code is switched off, and removed when Sam says.

## M5. The phone's new database, with no server

**Bar:**
- Rules **O1, O2, O8** (without the connecting part) and **O10** each have a passing test.
- Heart rate of a workout in progress survives the app being killed.
- The whole app works on the new database: a written checklist is walked on a **test phone or emulator with made-up data**, with an
  update over today's release, with aeroplane mode on throughout.
- "Export everything" reads the new database and the old stores, and the importer takes the result.
- The storage list test covers the new database and folder.
- **On Sam's phone:** Sam exports everything, installs the signed update over the current app, and compares the counts it shows with
  that export. The old stores are still there. Sam uses it for at least a week, with workouts, before M6 is installed.

**Checklist on the emulator**, 26 Dec 2026: Android 14, made-up data (82 cardio sessions, 96,050 GPS points, 192,075 heart rate
samples), debug builds, aeroplane mode on throughout.

| Step | Result |
|---|---|
| Export everything in today's app, then install the update over it | Installs; data moves once |
| Compare the counts in Settings and a new export with the export from before | Same counts and the same records; only the order of days differs |
| Old stores and photos after the move | Byte for byte the same (SHA-256) |
| Import both exports into two empty test servers | Same report; importing again adds nothing |
| Run with GPS, the app killed twice | Comes back at the right time with its points; saved with route and heart rate (samples put in the live log by hand: the emulator has no sensor) |
| Weight workout, killed right after a set was ticked | Set is there; finishing saves it once |
| Fast finished; supplement, light session, body weight logged; photo added and removed; Activity shows the day | Works |
| Update while a weight workout is open | Opens on the old stores and says so; finished, then moved at the next start |
| App killed twice during the move | Next start does it again, complete |
| New database overwritten with noise | Set aside under another name, old copy moved again, and ERV says so |

Not walked on the emulator, only in tests: a full disk. For Sam's phone: a real heart rate strap and Bluetooth equipment.

## M6. The phone and the server

**Bar:**
- Rules **O3–O9**, **H2** (the phone's part) and **H11** each have a passing test, including the connection cut at every request and
  the 10,000 random histories.
- Connecting to a server that already holds the import makes no copies. Connecting to an empty one uploads everything.
- **Needs Your Choice**, **Deleted On The Server** and **Everything Is On Your Server** work, and their words make sense to Sam.
- Sign-in with Amber, a bunker, the phone's own key and a password.
- **It trusts the box's own certificate:** a `network_security_config` accepting `system` and `user` certificates, cleartext off. If the
  box's certificate isn't installed, the address screen says so, with the steps. The relay-era "trust self-signed" switch has no
  effect on the server connection.
- Old detail is dropped and loaded again, tested by moving the clock.
- **On a real phone:** a workout recorded in aeroplane mode, one with the connection lost half way, one finished and then the phone restarted
  before the connection returns. Each arrives once, complete.
- With a server connected nothing private goes to a relay. Sharing publicly still works.

**Checklist on the emulator**, 27 Dec 2026: Android 14, made-up data (120 records, 82 of them cardio sessions with routes and heart
rate), a server on this computer with a certificate of its own.

| Step | Result |
|---|---|
| Update from M5's version | All 120 records kept |
| Address with a certificate the phone doesn't trust | Says so, with the steps; works once the certificate is installed |
| Sign in with a password, a wrong one, and the phone's own key | Works; the wrong one is explained |
| Connect to a server that holds the import | Counts shown first; no copies; **Everything Is On Your Server** after about 14 seconds |
| Two records deleted on the server before connecting | Listed under **Deleted On The Server**; one sent again, one deleted here |
| Run in aeroplane mode, phone restarted before the connection returned, ERV not opened | Arrived once, complete, after 24 seconds |
| Run with the connection lost half way | Arrived once, complete |
| One supplement changed on the phone and on the web | Only the field both changed is asked; the one not chosen is in **Kept Versions** |
| Sign out | Everything stays; says who has to sign in |
| Old recordings | The five from 2024 left the phone after 31 simulated days; a workout without its recordings opens offline with its short version, and the full one loads when the connection returns |

Not walked on the emulator, only in tests with a made-up relay and signer: a bunker. Not tested by anything here: Amber. For Sam's phone: the three workouts of
the bar, Amber, and the box's own certificate.

## M7. Start9 package and switch-over

**Bar:**
- The package builds from a **new Dockerfile** on the crate's toolchain and runs `erv serve` with the web app, its data on the package volume
  and StartOS backups covering `erv.db`, `files/` and `secrets/`. The build installs the web packages fresh, so an old `node_modules` can't
  break it.
- Same package id, next major version. Installing over today's leaves the old server's files alone. Until M6 the web and the phone don't
  meet, which Sam chose on 26 Dec 2026: what the phone records meanwhile comes over with M6.
- **It answers at every address StartOS gives it:** `.local`, each LAN IP, a tunnel or domain, Tor, through `ERV_ALSO_URLS`. Link-local
  and malformed IPv6 addresses are skipped, because one of those put an earlier suite package into a restart loop.
- An action makes the first account without a shell. **Remove Old Key** removes the old sealed key, after Sam confirms the key is in a signer.
  Maple Proxy is an optional dependency.
- An image test on made-up data covers sign-in and saving at five kinds of address, an import, a backup, and a restore after which a phone
  refills what was missing.
- On the box: the actions, each address, a StartOS backup and restore, and M3's real run.
- Rolling back the server is written down (`docs/START9_SERVER.md`) and tried on the image. The phone keeps everything throughout, so no rollback needs its data.
- **Switch-over:** Sam's phone is connected, shows Everything Is On Your Server, and Sam says the import is verified. After that, Sam decides when
  `apps/web/server` and the relay code are removed, and when to tap Remove Old Copy.
- Zapstore isn't part of any release here (Sam, 23 Dec 2026).

## M8. Equipment shown in CypherLog

**Bar:**
- CypherLog's part of E6 is made in its own repo, with its own tests.
- Gear is added in ERV, on the phone or the web, and nothing has to be done in CypherLog. An item switched on with Show In
  CypherLog appears there and opens in ERV. One that isn't switched on doesn't appear.
- CypherLog can't change ERV's equipment and stores no copy of it. A change in ERV shows there the next time it is opened.
- A CypherLog warranty can cover an ERV item, and ERV shows that warranty on the item.
- Only the owner sees their own items there, unless they shared them.
- With either app stopped or not connected, the other works and says so.
- Checked on Sam's Start9.

## Later

Mealie meals (PLAN step 6), workout suggestions from Maple (AI M4, M5), notifications, editing logged workouts on the web.
