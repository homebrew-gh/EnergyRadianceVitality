# ERV export formats (version 1)

ERV has two "Export everything" files. ERV's own server will import both instead of reading relays
or the phone, so it never needs the nsec. This document is the contract between the exports and that
importer.

| | Phone export | Relay export |
|---|---|---|
| Where | Android: Settings, Data Interchange + Backup, Export everything | Web app: Settings, Export everything |
| File | `erv-phone-export-YYYYMMDDTHHMMSSZ.zip` | `erv-relay-export-YYYYMMDDTHHMMSSZ.zip` |
| `kind` in the manifest | `erv-android-export` | `erv-relay-export` |
| What it is | Everything stored on the phone. The only source of full GPS routes and full heart rate | Everything on the relays and in the media library, for what the phone may not have, and one browser's unpublished drafts |
| Compression | DEFLATE or STORE | STORE |

Both are UTF-8 zips with `manifest.json` as the last entry. A file without it was cut off and must be
refused. Times in file names are UTC.

The relay export follows FiatLife's and NoMoXcel's format. The phone export is ERV's own, because
those apps had no data that lived only on a phone.

## Privacy

- **Both files are sensitive and not encrypted.** They hold health data, body photos and, in the
  phone export, where workouts took place. Both screens say so.
- **Both are read-only.** The phone export changes nothing in the app. The relay export sends relays
  only `REQ`, `CLOSE` and NIP-42 `AUTH`, and the Blossom server only `GET`.
- The server builds the relay export in memory and returns it only as the response to
  `POST /api/export`, which needs an unlocked session. It is never written to the server's data folder.
- Contents are never logged. The server logs counts. The phone logs nothing about the data.
- **Never exported:** the nsec, the passphrase, the AI API key, and the keys of encrypted Blossom
  files. If one of these turns up inside other data (an nsec in a note, a password in a URL) it is
  replaced by `[REDACTED]`, and the manifest says where.

---

## A. Phone export

| Path | What |
|------|------|
| `stores/<store>/values.json` | Every value in one of the app's stores, by key: `{"type": …, "value": …}`, or `{"type": "string", "file": "<path>"}` when the text has its own entry |
| `stores/<store>/<key>.json` | Stored JSON, byte for byte as it is on disk. Long text that is not JSON gets `.txt` |
| `raw/<store>.preferences_pb` | Only when a store's file is damaged: the file itself |
| `app/<file>` | Files the app keeps beside its stores: the cardio session being recorded, its GPS points, and the list of files backed up to Blossom |
| `before_update/…` | Only once the phone's data has moved to its database: the stores and photos as they were before that, in the same layout. A photo that is under `files/` isn't there twice |
| `files/<sha256>` | Body photos, named by their SHA-256 |
| `manifest.json` | What was read, what is in the zip and what is missing |

**After the move to the database** (SCHEMA §9.1) `stores/` is read from the database, in the same layout, and an importer
needs nothing new for it. These are added:

- `before_update/`, which an importer ignores. It is not counted, and what is wrong with it is a warning.
- `app/live_heart_rate.csv` and `app/live_run_heart_rate.csv`: heart rate of a workout in progress. A first line
  `workout=<which>`, then `epoch seconds,bpm`.
- `app/deleted_records.json`: what was deleted since the move, as list, id and time. An importer ignores it; the phone
  tells its server itself.
- `app/kept_versions.json`: once connected to a server, the versions put aside when the two differed (SCHEMA §9.4). An
  importer ignores it.

Once connected, the full detail of a workout more than 12 months old can be on the server only. The export then has the
workout and says as a warning how many recordings it leaves out.

The stored JSON is not re-encoded through the app's models, so fields the app doesn't know survive.
The only change ever made to it is a `[REDACTED]` for a secret.

When the app cannot decode a store it keeps the text under a key containing `__unreadable_`. Those
copies are exported like any other key and listed under `unreadable_copies`.

### What is and is not taken

`StorageInventory.kt` lists every place the app stores data, each marked exported or left out with
the reason. `StorageInventoryTest` reads the app's source and fails when a store is not on the list.
Anything else found on disk during an export is named under `problems`, not copied, and makes the
export incomplete.

Two caches are left out: notification icons and temporary copies of shared files. Until the data has moved to the
database, heart rate of a live workout is only in memory and cannot be exported. The export takes what
is stored of a workout in progress and warns to finish it and export again.

### Manifest

| Field | What |
|------|------|
| `format`, `kind`, `exported_at`, `app`, `pubkey` | `format` is 1. `pubkey` is null when nobody is signed in |
| `complete` | True only when `problems` is empty |
| `problems` | Everything that could not be read, with the reason |
| `warnings` | Things to know that lose nothing, such as a workout in progress |
| `counts` | Per type: `count`, and `first_day` and `last_day` where it has dates |
| `gps` | `tracks`, `points`, and `live_points` of a session being recorded |
| `heart_rate` | `records_with_samples` and `samples`; `whole_workout_copies` and `whole_workout_samples` count the recording that every part of one composed workout carries a copy of |
| `photos` | `linked_from_logs`, `exported`, `bytes`, `missing`, `not_in_any_log`, and one item per photo |
| `unreadable_copies` | Store, key, path, size and whether it is valid JSON |
| `stores` | Every store on the list and what happened to it |
| `left_out` | What was left out or redacted, and why |
| `entries` | Path, size and SHA-256 of every other entry |

An importer checks every entry against `entries` before using the file.

### Limits

- Large values are streamed, so memory use does not grow with the history.
- Stores are read one after another. Each is read from one version of its file, but something logged
  during the export can be in one store and not yet in another. Don't log while it runs.
- After saving, the app reads the file back and checks every entry. A file that fails is reported as
  not to be relied on.

---

## B. Relay export

| Path | What |
|------|------|
| `raw.jsonl` | Every in-scope event from every relay, every version, as received |
| `records.json` | The latest version of each record, decrypted, and split data put back together |
| `browser.json` | What ERV keeps in the browser that ran the export |
| `files/<sha256>` | The media library's files, decrypted, named by the SHA-256 of the plain file |
| `manifest.json` | What was read, what is in the zip and what is missing |

No ZIP64, so at most 4 GiB. A larger export fails instead of being cut short.

### Scope and reading

Only events signed by the user's key whose id and signature verify:

| Kind | Which |
|------|-------|
| 30078 | `d` tag starts with `erv/` |
| 5 | Deletions with an `a` tag naming such an address, or an `e` tag naming such an event |

Every relay in the web app's Settings is read in turn. Relays set only on the phone are not; add them
in the web app first. The server pages with `until` and `limit` 500 until a page brings nothing new. A
relay is **incomplete**, with reasons, when it cannot be reached, drops the connection, sends no `EOSE`
within 60 seconds, closes the subscription, may be hiding events that share one second, needs more
than 2,000 pages, or has a URL the server refuses. What it did return is still exported. The export
fails outright only when no relay could be read.

### `raw.jsonl`

One event per line, byte for byte as the relay sent it, deduplicated by id and sorted by kind, `d`
tag, `created_at`, id. A literal line break inside an event (only ever whitespace between tokens) is
replaced by a space and the event id is listed under `raw_whitespace_normalized`.

### `records.json`

`types` holds one record per address, grouped by type; `lists` holds the split types put back
together; `deletions` the kind-5 events with their targets; `failures` every version that could not be
read.

**Type:** the `d` tag without `erv/`. Addresses with a date become `<silo>/day` (`weight/day`,
`cardio/day`, `sauna/day`, …), weekly reviews `coach/review/week`, and everything under
`erv/workouts/library` is `workouts/library`. Other addresses use their first two parts, so a type
this document doesn't name is still exported.

**Record:** `d_tag`, `kind`, `event_id`, `created_at`, `status`, `data`, `plaintext`, `error`, `tags`,
`versions`, `deleted_by`, `redacted`.

- `status` is `live`, `tombstoned` (published empty) or `failed`.
- `data` is the decrypted JSON, embedded as it was. It is re-serialized only when `redacted` is true.
- `plaintext` holds decrypted text that is not valid JSON.
- `deleted_by` lists kind-5 events that cover this version. The record stays in the export so the
  importer can honour the deletion.
- Stages in `failures`: `decrypt`, `parse`, and `shape` (valid JSON not laid out like its type).

**`lists["weight/day"]` and `lists["cardio/day"]`:** `items_key` (`workouts` or `sessions`) and one entry
per `date` with its `items`, `sources` and `failed` addresses. A large day is stored as
`erv/weight/<date>/session/<id>` addresses. Items are united by `id`, as the apps do, and the newest
event's copy is kept.

> **A missing session address cannot be detected.** Nothing on the relay says how many a day was split
> into. The phone export is the check for this.

**`lists["workouts/library"]`:** `deleted_workouts` and one entry per workout with its `status`:

| `status` | Meaning | Counted |
|---|---|---|
| `listed` | In the library index (or in an old single-record library, or there is no index) | yes |
| `unlisted_newer` | Not in the index but newer than it. The phone shows it | yes |
| `leftover` | Not in the index and older than it. The apps hide it | no |
| `deleted` | Has a delete marker and was not edited after it | no |

Large workouts are stored in segments; `missing_segments` names those not found and `complete` is then
false. Workouts the index names that are nowhere are listed in the manifest.

### `files/`

The items of the latest `erv/media/library`. Each file is fetched from the Blossom address of a
configured relay, or else from the address the phone stored it at, then checked against `encryptedSha256`, decrypted, and checked
against `sha256`. File keys are redacted in `records.json`, so the plain files here are what an
importer uses. A file that fails is listed under `files.missing` with the reason.

### `browser.json`

`storage` maps each ERV key in the browser's `localStorage` to its stored text, untouched.

| Key | What | Anywhere else? |
|---|---|---|
| `erv-workout-drafts:<account>`, `erv-workout-draft:<account>` | Unpublished workouts and unpublished changes | **No** |
| `erv-coach-review:<period>:<hash>` | Last coach review per period | Only if it was sent to the phone |
| `erv-plate-bar:<exercise>`, `erv-weight-training-load-unit`, `erv-coach-*`, `erv.sidebarCollapsed` | Preferences | No |

This storage belongs to one browser **and one address**. The same web app opened by its LAN address and
by another address has separate drafts in each. Logging out of the web app deletes the drafts.

### Manifest

`format`, `kind`, `exported_at`, `app`, `pubkey`, `npub`, `complete`, `problems`, `relays`, and:

| Field | What |
|------|------|
| `counts.by_type` | `items` (what the apps show, for the split types), `records`, `live`, `tombstoned`, `failed`, `deleted_by_kind5`, `versions`, `entries` (length of each list inside the live records), `first_day`, `last_day` |
| `lists` | For the split types: days split, days with both a whole log and split ones, repeated and differing copies, missing workouts and segments, leftovers, delete markers |
| `files` | `listed`, `exported`, `unique`, `bytes`, `by_source`, `missing` |
| `browser` | `included`, `keys`, `workout_drafts` |
| `unsent` | Changes made in the web app that no relay has confirmed. They are only in the server's memory |
| `left_out` | Redacted fields by record, and what is never exported |

`complete` is true only when every relay was read fully, every latest version was readable, no
library workout or segment is missing, every file was exported, nothing is unsent and the browser's
storage was included.
