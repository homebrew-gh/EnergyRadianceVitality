# ERV server: specification and schema

Status: **accepted by Sam (24 Dec 2026).** The server core (§1 to §5) and the importer (§8) are built in `server/`;
the `/ai` routes, the phone and the web app aren't. Sam's answers to the five questions are in
[§12](#12-questions-for-sam). Milestone bars are in [`MILESTONES.md`](MILESTONES.md), the rules that
must stay true in [`INVARIANTS.md`](INVARIANTS.md), and changes to anything shared in
[`PROPOSALS.md`](PROPOSALS.md).

**What this file is.** ERV's own part of the backend. What every app's server has (data folder,
accounts, households, sign-in, tokens, change feed, drafts, secrets, jobs, notifications, backups,
MCP plumbing) is specified in `homebrew-transition/BACKEND.md` and built once in the shared crate
`homebrew-server`. This file adds what BACKEND §18 asks of each app, and says where ERV differs from
FiatLife and NoMoXcel, and why. It covers the phone too, because ERV is the first app in the suite
whose main copy lives on a phone.

"B §" is BACKEND.md, "HS §" is homebrew-server's `SPEC.md`, "FL §" and "NX §" are FiatLife's and
NoMoXcel's `SCHEMA.md`, "EF" is [`docs/EXPORT_FORMAT.md`](docs/EXPORT_FORMAT.md). **Detail** means a
workout's full GPS points and full heart rate samples. **App id** is defined in §1.3.

---

## 0. Ground rules

1. **Once a phone is connected, the server is the database of record for everything**: every workout
   with its full detail, reminders, the workout library, training profile, standards, coach reviews
   and body photos. `erv.db` and `files/` are the true copy.
2. **The phone never waits for the server.** Starting, recording, finishing and editing a workout is
   saved on the phone and works with no connection. Sending happens afterwards (§9).
3. **ERV works with no server and no sign-in.** Then the phone is the record. Connecting a server
   later uploads what is on the phone (§9.6).
4. **The phone drops nothing the server hasn't confirmed**, and only ever drops detail older than 12
   months (§9.5).
5. **Private to its owner by default**, also in a shared household (§1.6).
6. **The server holds no `nsec` and never uses relays.** Nostr is for signing in and for what a
   person chooses to share publicly, which the phone publishes itself (§11).
7. **Moving is a one-time import of two zips** (§8), then the phone is updated in place (§10).
   Relays, Blossom and the current apps stay untouched until Sam says the import is verified, and
   nothing is ever deleted from them.
8. **The training math stays in the clients.** Records, estimated one-rep max, zones, progress and
   coach context are worked out in Kotlin and TypeScript today. The server stores facts. It computes
   only the small previews of §2.4.

### Where ERV differs from FiatLife and NoMoXcel

| Difference | Why |
|---|---|
| Records refer to each other by app id, not by server id (§1.3) | A workout recorded offline can name a routine made offline. Nothing has to be sent in order or rewritten later |
| The phone is a full database with its own rules (§9), not a cache that may be thrown away | Their phones can start over from the server. ERV's may hold the only copy |
| Signing out, or signing in as someone else, never clears the phone (§9.6) | Same reason |
| A server restored from a backup gets missing records back from the phone (§9.7) | Same reason |
| The importer takes two zips, staged on disk (§8.1) | Photos and detail can be larger than fits in memory |
| Private by default even with two members | Sam's decision. Needs a crate change ([E1](PROPOSALS.md)) |

---

## 1. Records: what ERV adds to every row

### 1.1 The common columns

Every table in §2 starts with B §4's columns plus the crate's `creator_user_id`, exactly as NX §1.1.
They are written below as `-- RECORD COLUMNS`:

```sql
  id               TEXT PRIMARY KEY,   -- UUIDv7, assigned by the server
  household_id     TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  owner_user_id    TEXT NOT NULL REFERENCES users(id),
  visibility       TEXT NOT NULL CHECK (visibility IN ('private', 'household')),
  version          INTEGER NOT NULL DEFAULT 1,
  change_seq       INTEGER NOT NULL,
  created_utc      TEXT NOT NULL,
  updated_utc      TEXT NOT NULL,
  deleted_utc      TEXT,
  created_by       TEXT NOT NULL,      -- 'user:<id>', 'agent:<token id>', 'importer:erv'
  updated_by       TEXT NOT NULL,
  external_id      TEXT,               -- 'client:<app id>' (§1.3)
  extensions_json  TEXT NOT NULL DEFAULT '{}',
  creator_user_id  TEXT NOT NULL REFERENCES users(id)
```

Each table has the crate's three indexes (external id per household and creator, change number, list
order).

### 1.2 Value formats

| Value | Format |
|---|---|
| Day | `YYYY-MM-DD`, the phone's local day the entry was logged under. It is stored, not worked out from a time, so a trip across time zones doesn't move old workouts |
| Time | UTC with `Z`. The phone's epoch seconds convert exactly |
| Weight, length, distance | `REAL`, in kilograms, centimetres and metres, as ERV stores them today. Units are only for display |
| Durations | Whole seconds, or minutes where today's field is minutes |
| Lists and nested parts | JSON columns, with the field names ERV uses today |

Numbers must come back as the same double that went in. The crate's JSON reader can be off in the last
digit today ([E4](PROPOSALS.md)).

**Why nested parts stay JSON.** A lift's sets, a workout's segments and a program's week are always
read and saved whole, and most have no id of their own. Splitting them into rows would add tables
without a query that needs them. The one that does is served by an index table (§2.3).

### 1.3 App ids and references

Everything ERV makes already has an id of its own: a UUID made on the phone or in the browser, or a
catalog id. That is its **app id**.

- `external_id` is `client:<app id>`, B §4's form for records made offline. The importer writes the
  same ids, so when the phone connects after the import it finds its own records instead of making
  copies. (NoMoXcel's `nostr:<type>:<old id>` would hide that match: [E3](PROPOSALS.md).)
- A record made without one, by an agent for example, uses its server id as its app id.
- **References between ERV records hold app ids, as plain text, without a foreign key**: `routine_id`,
  `run_id`, and every `exerciseId` inside JSON. Many point at catalog entries, which aren't rows. A
  reference to something deleted stays as it is and the client shows the name saved beside it, as
  today.
- Records with a natural key use it: `day-2026-01-31` for a body day, `week-2026-01-26` for a weekly
  review, `me` for the training profile. The server fills the key in when a record comes without one, and
  refuses a wrong one, so a body day's `date` can't change (move the entry instead). Two devices that each make the same day offline then meet at
  one record, and §9.4 settles it.
- An old id that is over 180 characters or has spaces is replaced by its SHA-256. Old entries saved
  with no id get the one today's app works out for them (`stableLegacy…SessionId`), and single supplement
  intakes without one get a hash of the fields today's merge compares. A test holds the Rust version to the
  Kotlin one.

A private record's app id can appear in a shared record. It is random and answers no request.

### 1.4 Who may change what

The owner edits their own records. The crate's edit policy is "owner only": in a shared household,
nobody edits someone else's health data. Agents only draft (B §8).

### 1.5 What an edit may not do

- `date` can change (a workout logged on the wrong day), except a body day's (§1.3). The app id never can.
- **An edit can't lose detail by leaving it out.** `files` in an edit only adds. Removing a GPS route,
  heart rate recording or photo takes an explicit `remove_files: [<file id>]`.
- `unified_session` and `unified_routine` can only be deleted, never made or edited. A phone brings the ones it has through
  `/sync/history` (§3.2).

### 1.6 Who sees what

- Every type is `private` unless its owner shares that record. This holds when a second person joins.
- **Shareable one by one** (Sam, 24 Dec 2026): workouts, plans and equipment. That is `workout`, `program`,
  the lift, cardio and stretch routines, `cardio_quick_launch`, the exercises, stretches and cardio
  activities they use, `equipment`, and recorded workouts (`workout_run`, `weight_workout`,
  `cardio_session`, `stretch_session`). Sharing a recorded workout shares its totals. The GPS route, the map
  preview and the heart rate samples stay with the owner unless they tick "Include route and heart rate"
  (`share_detail`). A saved picture of the route (`route_image_url`) counts as the route.
- **Never shareable:** every other type. That includes `body_day`, `fast`, supplements, light, sauna and cold
  plunge, `training_profile`, `coach_review`, `goal`, `reminder`, `standard`, `standard_result`,
  `program_mark` and the old unified ones.
- **Body photos** are served only to their owner, only to a request with a bearer token of a person's
  session, which is how the phone signs in. The web app uses a cookie, and gets neither the photos nor
  their file ids, only `photos_on_phone: <n>`. No key, card, agent or export-to-peer carries them.
- Leaving parts out depending on who asks needs one more thing from the crate ([E7](PROPOSALS.md)).
- Hidden and missing give the same answer (B §16 rule 1).

---

## 2. Tables

32 record types. Each is `erv:<type>:<id>` with its plural as the route. Columns named `…_json` hold
today's structure unchanged; anything the server doesn't know goes to `extensions_json`. In the API their names
drop the `_json`. A JSON field holds 64 KiB; workout segments, a program's week, a lift's entries, a run's
workout snapshot and the old unified ones hold 1 MiB, and cardio segments, splits and a coach review 256 KiB
([E2](PROPOSALS.md)).

### 2.1 Library: what a person trains with

```sql
-- erv:exercise:<id>, /exercises. Custom exercises, and catalog ones a person has changed.
CREATE TABLE exercises (
  -- RECORD COLUMNS
  name                 TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 200),
  muscle_group         TEXT NOT NULL,
  push_or_pull         TEXT NOT NULL CHECK (push_or_pull IN ('push', 'pull')),
  equipment            TEXT NOT NULL CHECK (equipment IN ('barbell','dumbbell','kettlebell','machine','other')),
  exercise_pack_id     TEXT,
  hiit_capable         INTEGER NOT NULL DEFAULT 0,
  time_per_set_capable INTEGER NOT NULL DEFAULT 0,
  rep_per_set_capable  INTEGER NOT NULL DEFAULT 1,
  overrides_catalog    INTEGER NOT NULL DEFAULT 0
);

-- erv:stretch:<id>, /stretches. The same for the stretch catalog.
CREATE TABLE stretches (
  -- RECORD COLUMNS
  name TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'other',
  requires_both_sides INTEGER NOT NULL DEFAULT 0, default_hold_seconds INTEGER,
  procedure TEXT NOT NULL DEFAULT '', target_body_parts_json TEXT NOT NULL DEFAULT '[]',
  muscle_groups_json TEXT NOT NULL DEFAULT '[]', overrides_catalog INTEGER NOT NULL DEFAULT 0
);

-- erv:cardio_activity:<id>, /cardio-activities. Custom activity types and changed catalog ones.
CREATE TABLE cardio_activities (
  -- RECORD COLUMNS
  name TEXT NOT NULL, optional_met REAL, section TEXT,
  offers_hiit_interval_template INTEGER NOT NULL DEFAULT 0,
  supports_treadmill_modality INTEGER NOT NULL DEFAULT 0, overrides_catalog INTEGER NOT NULL DEFAULT 0
);

-- erv:workout:<id>, /workouts. The workout library: planned workouts, from the builder or the phone.
CREATE TABLE workouts (
  -- RECORD COLUMNS
  name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 200),
  description TEXT, source_label TEXT, tags_json TEXT NOT NULL DEFAULT '[]',
  segments_json TEXT NOT NULL DEFAULT '[]'          -- up to 1 MiB (E2)
);

-- erv:program:<id>, /programs. A week plan, from the planner or the phone.
CREATE TABLE programs (
  -- RECORD COLUMNS
  name TEXT NOT NULL, description TEXT, source_label TEXT,
  weekly_schedule_json TEXT NOT NULL DEFAULT '[]'   -- up to 1 MiB (E2)
);

-- erv:program_mark:<id>, /program-marks. One tick on one day. App id = today's completion key.
CREATE TABLE program_marks (
  -- RECORD COLUMNS
  date TEXT NOT NULL, program_id TEXT NOT NULL, block_id TEXT NOT NULL,
  item TEXT NOT NULL,                               -- 'done', or a checklist line's number
  done INTEGER NOT NULL
);

-- erv:weight_routine:<id>, /weight-routines
CREATE TABLE weight_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, exercise_ids_json TEXT NOT NULL DEFAULT '[]', notes TEXT
);

-- erv:cardio_routine:<id>, /cardio-routines
CREATE TABLE cardio_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, activity_json TEXT NOT NULL, modality TEXT NOT NULL, treadmill_json TEXT,
  target_duration_minutes INTEGER, steps_json TEXT NOT NULL DEFAULT '[]',
  repeat_days_json TEXT NOT NULL DEFAULT '[]', notes TEXT NOT NULL DEFAULT ''
);

-- erv:cardio_quick_launch:<id>, /cardio-quick-launches
CREATE TABLE cardio_quick_launches (
  -- RECORD COLUMNS
  name TEXT NOT NULL, activity_json TEXT NOT NULL, modality TEXT NOT NULL, treadmill_json TEXT,
  timer_mode TEXT NOT NULL, count_down_minutes INTEGER, outdoor_pace_speed REAL,
  outdoor_pace_speed_unit TEXT, default_ruck_load_kg REAL
);

-- erv:stretch_routine:<id>, /stretch-routines
CREATE TABLE stretch_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, stretch_ids_json TEXT NOT NULL DEFAULT '[]',
  hold_seconds_per_stretch INTEGER NOT NULL DEFAULT 30,
  hold_seconds_by_stretch_json TEXT NOT NULL DEFAULT '{}',
  gap_seconds INTEGER, settle_and_rest INTEGER NOT NULL DEFAULT 0
);
```

**Built-in catalogs** (exercises, stretches, cardio activities) stay in the apps. The server ships the
same lists as JSON files generated from them (`server/catalogs/`), and a test in the app fails when they differ. Only a person's own
entries and changes to built-in ones are records.

### 2.2 Recorded workouts

```sql
-- erv:workout_run:<id>, /workout-runs. One performance of a library workout. Its parts are the
-- sessions below that name it in run_id. App id = today's WorkoutSessionLink.sessionId.
CREATE TABLE workout_runs (
  -- RECORD COLUMNS
  date TEXT NOT NULL, workout_id TEXT NOT NULL, workout_name TEXT, display_ref TEXT NOT NULL,
  started_utc TEXT, finished_utc TEXT,
  workout_snapshot_json TEXT,                       -- the workout as it was then; new runs only
  heart_rate_json TEXT,                             -- summary only (§2.4)
  share_detail INTEGER NOT NULL DEFAULT 0           -- §1.6; a run holds the whole workout's heart rate
);

-- erv:weight_workout:<id>, /weight-workouts
CREATE TABLE weight_workouts (
  -- RECORD COLUMNS
  date TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('LIVE', 'MANUAL', 'IMPORTED')),
  started_utc TEXT, finished_utc TEXT, duration_seconds INTEGER,
  routine_id TEXT, routine_name TEXT,
  entries_json TEXT NOT NULL DEFAULT '[]',          -- exercises, sets, interval blocks
  estimated_kcal REAL, heart_rate_json TEXT,
  heart_rate_exercise_segments_json TEXT NOT NULL DEFAULT '[]',
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT,
  share_detail INTEGER NOT NULL DEFAULT 0
);

-- erv:cardio_session:<id>, /cardio-sessions
CREATE TABLE cardio_sessions (
  -- RECORD COLUMNS
  date TEXT NOT NULL,
  activity_json TEXT NOT NULL,
  activity_label TEXT NOT NULL,                     -- copied from activity_json, for lists and search
  modality TEXT NOT NULL, treadmill_json TEXT,
  source TEXT NOT NULL CHECK (source IN ('MANUAL', 'DURATION_TIMER', 'IMPORTED')),
  started_utc TEXT, ended_utc TEXT, logged_utc TEXT NOT NULL,
  duration_minutes INTEGER NOT NULL, distance_meters REAL, estimated_kcal REAL,
  elevation_gain_meters REAL, elevation_loss_meters REAL, ruck_load_kg REAL,
  routine_id TEXT, routine_name TEXT,
  segments_json TEXT NOT NULL DEFAULT '[]', splits_json TEXT NOT NULL DEFAULT '[]',
  erg_json TEXT, heart_rate_json TEXT, route_image_url TEXT,
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT,
  share_detail INTEGER NOT NULL DEFAULT 0
);

-- erv:stretch_session:<id>, /stretch-sessions
CREATE TABLE stretch_sessions (
  -- RECORD COLUMNS
  date TEXT NOT NULL, logged_utc TEXT NOT NULL, total_minutes INTEGER NOT NULL,
  routine_id TEXT, routine_name TEXT, stretch_ids_json TEXT NOT NULL DEFAULT '[]',
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT
);

-- History only: the old Unified Workouts. The importer writes them; nobody else can.
-- erv:unified_session:<id>, /unified-sessions and erv:unified_routine:<id>, /unified-routines
CREATE TABLE unified_sessions (
  -- RECORD COLUMNS
  date TEXT NOT NULL, routine_id TEXT NOT NULL, routine_name TEXT NOT NULL, display_ref TEXT NOT NULL,
  started_utc TEXT NOT NULL, finished_utc TEXT, session_json TEXT NOT NULL, heart_rate_json TEXT
);
CREATE TABLE unified_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, routine_json TEXT NOT NULL
);
```

**`workout_run` is new.** Today a finished composed workout leaves no record of itself: every part
carries a link, and a full copy of the whole workout's heart rate. The importer makes one run per
distinct `sessionId` and stores that recording once.

### 2.3 Exercise index

`GET /weight-workouts?exercise_id=` must stay quick over many years, so the server keeps which workouts
hold which exercise, and nothing worked out from it:

```sql
CREATE TABLE weight_workout_exercises (
  workout_id TEXT NOT NULL REFERENCES weight_workouts(id) ON DELETE CASCADE,
  exercise_id TEXT NOT NULL, date TEXT NOT NULL,
  PRIMARY KEY (exercise_id, date, workout_id)
) WITHOUT ROWID;
```

It is rewritten in the same transaction as the workout. `erv check` compares it with the workouts, says how many
rows were wrong and rebuilds it.

### 2.4 Detail: GPS routes and heart rate

An hour at one point a second is 3,600 points. As rows, ten years would be tens of millions of rows
that are only ever read one workout at a time. As a column, every list, feed page and nightly copy
would carry them.

**So detail is a file, and the row holds a summary.** Each recording is one gzip file in the crate's
file store, named by SHA-256, listed in `record_files` (§2.6). Lists, history, the feed and the nightly
copies never touch it. Opening one workout reads one file.

| Role | What is in the file, before gzip |
|---|---|
| `gps` | The phone's `gpsTrack` JSON object, byte for byte as the phone stored it |
| `heart_rate` | `{"samples": …}`, with the phone's `samples` list byte for byte |

Keeping the stored text means no rounding, no lost field and no format to convert. `content_sha256` is
the hash before gzip, so two copies can be compared however they were compressed.

- `heart_rate_json` on the row keeps everything but `samples`: average, highest, lowest, zones.
- **Previews.** When a `gps` or `heart_rate` file is attached, the server stores a small version: at
  most 200 route points, or 200 heart rate points, in the file's row (`preview_json`, §2.6). It comes with
  the record, so history can draw a small map and graph without opening the file, also offline. A
  preview is never used to work anything out. A route's is a list of `[lat, lon]` to five decimals (about a
  metre), a heart rate's a list of `[epoch seconds, bpm]`.
- A row that carries `samples`, or a create or edit with `gpsTrack` in it, is refused, so detail can't end up
  in a list by mistake. An empty `samples` list, as the phone's models write, is fine.
- A recording over 64 MiB of JSON is refused by the server and stays on the phone, which says so. At
  one point a second that is more than a week of recording.

**Size, measured on made-up data** (`ten_year_history_is_fast`): an hour at one point a second is 41 KB of GPS and
10.5 KB of heart rate. Ten years of 5,000 workouts, 1,500 of them with a one-hour route and 3,000 with an hour of heart
rate, is 92 MB of files and a 39 MB database, about 13 MB a year. The first estimate was 25 MB a year.

### 2.5 Health logs, goals and profile

```sql
-- erv:heat_cold_session:<id>, /heat-cold-sessions
CREATE TABLE heat_cold_sessions (
  -- RECORD COLUMNS
  date TEXT NOT NULL, mode TEXT NOT NULL CHECK (mode IN ('SAUNA', 'COLD_PLUNGE')),
  duration_seconds INTEGER NOT NULL, temp_value REAL, temp_unit TEXT,
  logged_utc TEXT NOT NULL, contrast_id TEXT
);
-- erv:light_device:<id>, /light-devices; erv:light_routine:<id>, /light-routines;
-- erv:light_session:<id>, /light-sessions
CREATE TABLE light_devices (
  -- RECORD COLUMNS
  name TEXT NOT NULL, brand TEXT NOT NULL DEFAULT '', device_type TEXT NOT NULL,
  wavelengths TEXT NOT NULL DEFAULT '', power_output TEXT NOT NULL DEFAULT '',
  recommended_duration_minutes INTEGER, notes TEXT NOT NULL DEFAULT ''
);
CREATE TABLE light_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, time_of_day TEXT NOT NULL, duration_minutes INTEGER NOT NULL,
  device_id TEXT, repeat_days_json TEXT NOT NULL DEFAULT '[]', notes TEXT NOT NULL DEFAULT ''
);
CREATE TABLE light_sessions (
  -- RECORD COLUMNS
  date TEXT NOT NULL, minutes INTEGER NOT NULL, device_id TEXT, device_name TEXT,
  routine_id TEXT, routine_name TEXT, logged_utc TEXT NOT NULL
);
-- erv:supplement:<id>, /supplements; erv:supplement_routine:<id>, /supplement-routines
CREATE TABLE supplements (
  -- RECORD COLUMNS
  name TEXT NOT NULL, brand TEXT NOT NULL DEFAULT '', dosage_plan_json TEXT NOT NULL DEFAULT '{}',
  notes TEXT NOT NULL DEFAULT '', product_id TEXT, info_json TEXT
);
CREATE TABLE supplement_routines (
  -- RECORD COLUMNS
  name TEXT NOT NULL, time_of_day TEXT NOT NULL, steps_json TEXT NOT NULL DEFAULT '[]',
  notes TEXT NOT NULL DEFAULT ''
);
-- erv:supplement_log:<id>, /supplement-logs. A routine run, or a single intake (a list of one).
CREATE TABLE supplement_logs (
  -- RECORD COLUMNS
  date TEXT NOT NULL, kind TEXT NOT NULL CHECK (kind IN ('routine', 'single')),
  routine_id TEXT, routine_name TEXT, taken_utc TEXT, intakes_json TEXT NOT NULL
);
-- erv:fast:<id>, /fasts. The current fast is the one with status ACTIVE, at most one per person.
CREATE TABLE fasts (
  -- RECORD COLUMNS
  kind TEXT NOT NULL CHECK (kind IN ('EXTENDED', 'INTERMITTENT')),
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED')),
  started_utc TEXT NOT NULL, target_end_utc TEXT NOT NULL, ended_utc TEXT,
  target_days INTEGER NOT NULL DEFAULT 0, target_hours INTEGER NOT NULL DEFAULT 0,
  fasting_hours INTEGER NOT NULL DEFAULT 0, eating_hours INTEGER NOT NULL DEFAULT 0,
  protocol_label TEXT NOT NULL DEFAULT '', mood TEXT, weight TEXT NOT NULL DEFAULT '',
  notes TEXT NOT NULL DEFAULT ''
);
-- erv:body_day:<id>, /body-days. One per person and day; photos in record_files.
-- The date can't change, and there is one a day (a unique index), as there is one ACTIVE fast and one profile.
CREATE TABLE body_days (
  -- RECORD COLUMNS
  date TEXT NOT NULL, weight_kg REAL, measurements_cm_json TEXT NOT NULL DEFAULT '{}',
  note TEXT NOT NULL DEFAULT ''
);
-- erv:reminder:<id>, /reminders. The server only keeps them; the phone still rings.
CREATE TABLE reminders (
  -- RECORD COLUMNS
  routine_id TEXT NOT NULL, routine_name TEXT NOT NULL, enabled INTEGER NOT NULL,
  hour INTEGER NOT NULL CHECK (hour BETWEEN 0 AND 23), minute INTEGER NOT NULL CHECK (minute BETWEEN 0 AND 59),
  frequency TEXT NOT NULL, repeat_days_json TEXT NOT NULL DEFAULT '[]'
);
-- erv:goal:<id>, /goals
CREATE TABLE goals (
  -- RECORD COLUMNS
  title TEXT NOT NULL, metric_type TEXT NOT NULL, target INTEGER NOT NULL,
  cardio_filter TEXT NOT NULL DEFAULT 'any', selected INTEGER NOT NULL DEFAULT 1
);
-- erv:equipment:<id>, /equipment. The place of record for training gear (§4.1).
CREATE TABLE equipment (
  -- RECORD COLUMNS
  name TEXT NOT NULL, catalog_kind TEXT NOT NULL, modalities_json TEXT NOT NULL DEFAULT '[]',
  details_json TEXT NOT NULL DEFAULT '{}',          -- barbell, plates, rack, … as today
  show_in_cypherlog INTEGER NOT NULL DEFAULT 0
);
-- erv:training_profile:<id>, /training-profiles. One per person.
CREATE TABLE training_profiles (
  -- RECORD COLUMNS
  profile_json TEXT NOT NULL                        -- today's profile, heart rate limits included
);
-- erv:standard:<id>, /standards (custom ones); erv:standard_result:<id>, /standard-results
CREATE TABLE standards (
  -- RECORD COLUMNS
  name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', source_json TEXT,
  events_json TEXT NOT NULL DEFAULT '[]'
);
CREATE TABLE standard_results (
  -- RECORD COLUMNS
  date TEXT NOT NULL, standard_id TEXT NOT NULL, event_id TEXT NOT NULL, value REAL NOT NULL, note TEXT
);
-- erv:coach_review:<id>, /coach-reviews
CREATE TABLE coach_reviews (
  -- RECORD COLUMNS
  kind TEXT NOT NULL CHECK (kind IN ('review', 'weekly')), week_start TEXT,
  period_label TEXT NOT NULL DEFAULT '', period_start TEXT, period_end TEXT,
  generated_utc TEXT NOT NULL, weight_unit TEXT, model TEXT, prompt_version TEXT,
  review_json TEXT NOT NULL, lift_targets_json TEXT NOT NULL DEFAULT '[]'
);
```

Today a new coach review replaces the last one. From now on each is kept, and the phone shows the newest.

### 2.6 Files

One table for every type, as FL §2.13, with ERV's roles:

```sql
CREATE TABLE record_files (
  id             TEXT PRIMARY KEY,
  household_id   TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  record_type    TEXT NOT NULL,       -- cardio_session, weight_workout, workout_run, unified_session, body_day
  record_id      TEXT NOT NULL,
  role           TEXT NOT NULL CHECK (role IN ('gps', 'heart_rate', 'photo')),
  app_id         TEXT,                -- a photo's id on the phone
  sha256         TEXT CHECK (length(sha256) = 64),  -- of the stored bytes; NULL only when missing
  content_sha256 TEXT CHECK (length(content_sha256) = 64),  -- before gzip; same as sha256 for photos
  status         TEXT NOT NULL CHECK (status IN ('stored', 'missing')),
  bytes          INTEGER,
  item_count     INTEGER,             -- points or samples, counted by the server
  first_utc      TEXT, last_utc TEXT, added_utc TEXT,
  preview_json   TEXT,                -- at most 200 points, made by the server
  position       INTEGER NOT NULL DEFAULT 0,
  created_utc    TEXT NOT NULL, created_by TEXT NOT NULL
);
CREATE INDEX idx_record_files_record ON record_files (record_id);
CREATE UNIQUE INDEX idx_record_files_once ON record_files (record_id, role, content_sha256);
CREATE UNIQUE INDEX idx_record_files_app_id ON record_files (record_id, role, app_id) WHERE app_id IS NOT NULL;
```

- The phone uploads the file first (`POST …/files`, B §11), then sends the record naming it. Both can be
  repeated safely. The server opens the file, checks `content_sha256`, counts the points itself and
  refuses a wrong one.
- `missing`: a photo the phone lists but could not read when it was exported. Nobody has its bytes, so nobody has its
  hash either: it is known by its `app_id`, which it must have. A photo sent later with the same `app_id` fills it in.
- In a create or edit, an entry of `files` is `{role, sha256, content_sha256, app_id?, added_utc?, item_count?}`, or
  `{role: "photo", app_id, status: "missing"}`. A client may send back the list it was given: what is already there is
  left alone. A record holds at most 200 files. A file must be the caller's own upload.
- Only the owner's signed-in phone (or the importer) adds or removes a photo.
- Adding or removing a file is a write to its record (new version, new change number).

### 2.7 Links

The crate's `record_links`, unchanged. ERV makes no links of its own at first. CypherLog's records can link to ERV
equipment (§4.1). Links between ERV's own records are the app ids of §1.3.

### 2.8 Preferences

The crate's per-person preferences hold what applies to a person on any device: units, the active program and
program strategy, the fasting schedule, tracked measurements, exercise packs, saved sensors, wheel size,
gym membership, bar per exercise, launch pad order, local profile, coach settings.

The phone compares each key with what the server last had, as it does fields (§9.4). Changed on both sides, the phone's
goes on and the server's is kept in Kept Versions, without asking.

Theme, sounds, notification choices and "seen this" flags stay on each device. Relay lists, media server
addresses and upload settings aren't kept on the server.

---

## 3. Routes

Under `/api/v1`, listed with their credential in `docs/openapi.json`, with the crate's drift test.

### 3.1 Record routes

`/api/v1/households/{slug}/<plural>`, as B §6. Every list takes `owner=`. Types with a `date` take
`from=` and `to=` and list newest first; the rest list by name or creation. Extra filters:

| Type | Filters |
|---|---|
| weight_workout | `exercise_id`, `run_id`, `routine_id` |
| workout_run | `workout_id` |
| cardio_session, stretch_session | `run_id`, `routine_id` |
| heat_cold_session | `mode` |
| program_mark | `program_id` |
| fast | `status`, `kind` |
| standard_result | `standard_id` |
| coach_review | `kind` |

A record's answer lists its files with `role`, `status`, `content_sha256`, `item_count`, times and preview,
never the full points.

### 3.2 ERV's own routes

| Route | Needs | Does |
|---|---|---|
| `GET …/<plural>/{id}/files/{file id}` | `read`; photos as §1.6 | The stored bytes. How the phone gets old detail back |
| `GET …/<plural>/{id}/series?role=&points=` | `read` | `{role, item_count, items}`: a `gps` or `heart_rate` recording as JSON, thinned to at most `points` (default 1,000, highest 5,000). For the web app's maps and graphs |
| `POST …/sync/match` | session | `{type, app_ids: […]}`, at most 500. For each: `here` (with id, version, and whether anyone edited it since the import), `deleted`, or `unknown`. Only the caller's own records (§9.6) |
| `POST …/sync/held` | session | `{files: [{record_id, content_sha256}]}`, at most 100. The server **reads each file from disk**, checks its hash, and answers which it really holds (§9.5) |
| `GET …/sync/counts` | session | `{counts: {type: number}}`: the caller's own live records, for the phone to compare with |
| `POST …/sync/history` | session | `{type, record}`: takes an old unified session or routine from the phone, which nobody can make any other way |
| `POST …/share` | session, owner | As FL §3.2: changes the visibility of many own records at once, all or none. Refuses never-shareable types |
| `GET /link-targets?type=equipment&q=` | `peer` | `{targets: [{ref, type, name}]}`: the caller's equipment that is switched on for CypherLog, by name (§4.1). The same shape CypherLog answers with |
| `GET /ai/settings`, `GET /ai/models`, `GET /ai/status`, `POST /ai/complete`, `POST /ai/stream`, `POST /ai/cancel` | session | Maple (§11.2). One request at a time for each person. The settings never hold the key, and only an admin sees the address |
| `PUT /ai/settings`, `POST /ai/test` | session, admin | The service's address, key and models |
| `GET /agents`, `PATCH /agents/{id}` | session | The caller's own agent keys, and whether each may see heart rate (§5) |
| `PUT /coach` | session | `{coach: MAPLE, AGENT or OFF}`: who coaches the caller (§11.2) |
| `GET /coach-guide` | `read` | How an agent writes a review. The same for everyone |
| `POST …/import/files`, then each part and a delete at `…/import/files/{id}`, and `POST …/import/runs` | session, household `owner` | The importer (§8). `docs/openapi.json` has each request |
| `GET …/import/runs`, `GET …/import/runs/{id}`, `GET …/import/items`, `POST …/import/items/accept` | session | Past runs and reports, and accepting held back entries (§8.7) |

**Deleted app ids.** The crate forgets a hard-deleted record's external id, and a create that repeats a
soft-deleted one makes a new record. For `match` to say `deleted`, ERV keeps:

```sql
CREATE TABLE deleted_app_ids (
  household_id TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id),
  record_type TEXT NOT NULL, app_id TEXT NOT NULL, deleted_utc TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('server', 'phone_export', 'relay_export')),
  PRIMARY KEY (household_id, user_id, record_type, app_id)
) WITHOUT ROWID;
```

Hard deletes and the importer's deletion markers add rows. Restoring a record removes its row.

### 3.3 What leaves the API

Full GPS routes, samples and photos leave only through the first two routes above, and those two answer an agent's
MCP key with the same `404` as for nothing there. The one exception is a heart rate recording, for a key that was given heart rate (§5). Errors and logs never hold a
record's content, a place, a date of a workout or a count of anything.

---

## 4. Cards

PLAN's interop contract (v0), built by the crate. `url` is `<public URL>/<plural>/<id>`.

| Type | `title` | `summary` | `date` | `figures` |
|---|---|---|---|---|
| weight_workout | routine name, else "Lifting" | "<n> exercises" | `date` | Sets, Duration |
| cardio_session | activity | — | `date` | Duration, Distance |
| stretch_session | routine name, else "Stretching" | — | `date` | Duration |
| workout_run | workout name | "<n> parts" | `date` | Duration |
| workout, program, routines | name | — | — | — |
| equipment | name | kind | — | — |

An exercise, stretch or cardio activity's card is its name too. A run counts only the parts the caller can see.
Every other type's card is only its kind ("Body log", "Fast") and its date. No card carries a weight, a
measurement, a heart rate, a place, a note, a supplement name or a photo. Private records' cards are
answered only to their owner.

### 4.1 Equipment, and what CypherLog sees

Sam decided on 24 Dec 2026: **ERV is the place of record for training equipment.** New gear is added in ERV, on
the phone or the web, and edited only there. CypherLog can show it, and never holds a copy.

- **All gear is in ERV**, including parallettes, rings and bands, because the coach and the workout builder choose
  exercises from it. None of that needs CypherLog.
- **Each item has a Show In CypherLog switch, off at first** (`show_in_cypherlog`). Turning it on puts the item in
  the list CypherLog can ask for. Turning it off takes it out again.
- **CypherLog reads, ERV answers.** `GET /link-targets?type=equipment&q=` (scope `peer`) lists the caller's own
  items that are switched on, and CypherLog shows them as ERV cards that open in ERV. If ERV can't be reached,
  CypherLog says so. The switch decides what that list offers, not who may see an item (§1.6).
- **A warranty or maintenance task for gear** stays in CypherLog, which already has those, and links to
  `erv:equipment:<id>`. On the item, ERV shows what links to it through the crate's `/peer-cards`. The phone shows
  the last cards it saw when offline, with their date.
- Gear that is already in CypherLog isn't changed or imported.
- CypherLog's side is [E6](PROPOSALS.md).

**Mealie** comes later, through the adapter in PLAN step 6. It needs no table here: meals will be cards
beside a day.

---

## 5. MCP

The six common tools come from the crate. ERV adds:

| Tool | Route | Needs |
|---|---|---|
| `list_records` `{household, type, filters?, limit?, cursor?}` | `GET …/<plural>` | `read` |
| `exercise_history` `{household, exercise_id, from?, to?}` | `GET …/weight-workouts?exercise_id=` | `read` |
| `coach_guide` `{}` | `GET /coach-guide` | `read` |
| `workout_guide` `{}` | `GET /workout-guide` | `read` |
| `training_context` `{household}` | `GET …/training-context` | `read` |
| `list_catalog` `{household, type, q?, muscle_group?, equipment?, pack?, include_disabled_packs?, limit?}` | `GET …/catalog` | `read` |
| `check_workout` `{household, workout}` | `POST …/drafts/check-workout` | `read` |
| `list_drafts` `{household}` | `GET …/drafts` | `read` |
| `revise_draft` `{household, draft_id, content, note?}` | `PUT …/drafts/{id}` | `draft` |
| `discard_draft` `{household, draft_id}` | `DELETE …/drafts/{id}` | `draft` |
| `heart_rate` `{household, type, id, points?}` | `GET …/<plural>/{id}/series?role=heart_rate` | `read`, and heart rate allowed |

Agents draft every type except the two unified ones, and Sam approves. No tool returns GPS points, a
route preview or a photo, and none reaches the importer, sharing, `/sync` or `/ai`. A
key sees private records only if Sam ticks that when making it, so by default an agent sees nothing here.

**Heart rate is a setting on each key, off until Sam turns it on** (`agent_access`, `GET /agents`, `PATCH /agents/{id}`, signed-in
people only, and only for their own keys). Off, a logged session reaches the agent without its averages, zones, per-exercise
figures or recordings. On, it has all of them. A heart rate target in a workout's plan, and the maximum and resting heart rate
in the training profile, are settings Sam typed, not measurements, and come with the record either way. The setting goes when the key does.

```sql
CREATE TABLE agent_access (
  token_id   TEXT PRIMARY KEY REFERENCES auth_tokens(id) ON DELETE CASCADE,
  heart_rate INTEGER NOT NULL CHECK (heart_rate IN (0, 1))
);
CREATE TABLE coach_choices (
  user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  coach   TEXT NOT NULL CHECK (coach IN ('MAPLE', 'AGENT', 'OFF'))
);
```

## 6. Jobs

None of ERV's own at first. The crate's `notify`, `backup_db` and `cleanup` run. `cleanup` also removes
import uploads older than a day.

## 7. Notification events

None at first (B §10). Reminders ring on the phone, with no server.

---

## 8. The importer

### 8.1 What it reads

Both files of EF: the phone export and the relay export. **The phone export is required; the relay export
is optional and can be added in a later run.** They are uploaded in parts of at most 16 MiB into the data
folder's `staging/`, and removed when the real run ends, or after a day. A dry run or a refusal keeps them, so the
same upload can be used again. (FiatLife and NoMoXcel hold their zip
in memory. ERV's holds photos and years of detail.) From the command line:
`erv import --data <dir> --household <slug> --user <username> --phone <zip> [--relay <zip>] [--dry-run=yes] [--json]`,
which prints the report to read, or as JSON.

| Route (a signed-in person, for themself only) | Does |
|---|---|
| `POST …/import/files`, `PUT …/import/files/{id}?offset=` | Upload a file in parts. Sending a part again is harmless; a gap is refused |
| `POST …/import/runs {phone, relay?, dry_run?, accept_incomplete?}` | Run it and answer with the report. If the browser stops waiting, the run goes on and its report is in the list |
| `GET …/import/runs`, `GET …/import/runs/{id}` | Earlier runs and their reports |
| `GET …/import/items?outcome=`, `GET …/import/items/file?sha256=` | The entries behind the report, both copies side by side, and what was too large for a row |
| `POST …/import/items/accept {record_type, app_id?}` | Bring in one held back entry, or every leftover of a type |

It refuses, writing nothing, when:
- a file has no `manifest.json` (cut off), breaks EF's layout, or an entry's size or SHA-256 differs from
  the phone manifest's `entries`;
- the counts it finds differ from the manifest's;
- the relay export's key isn't one of the person's Nostr keys, or a record's event id or signature doesn't
  verify, or the phone export names a different key. (A phone export with no key is allowed: ERV works
  without signing in. The report says whose it is can't be checked.)
- a file says `complete: false`. The report lists the reasons and the run can be repeated with
  `accept_incomplete=phone|relay`.

It makes no outbound request.

### 8.2 How it runs

- Everything is read and mapped first. Then detail and photos are stored as files, then all rows are
  written through the crate's `import_rows` in **one transaction**, then the counts of §8.6 are checked
  inside it. If one is off, everything rolls back. A dry run does the same and always rolls back.
- Rows are private, `created_by = 'importer:erv'`, `version = 1`. `created_utc` and `updated_utc` come from
  the entry's own times.
- One run at a time per person.
- Recordings and photos are flushed to disk before the transaction, eight at a time, so nothing else waits for them.
  Their names are in a journal in the run's own folder first. After every run, and before a restarted server
  answers anyone, files in a journal that have no row are removed.
- An entry the server's own rules refuse (a day that isn't one, a name that is too long) is held back with its
  content and the reason, and the rest goes in.
- Preferences fill in only what isn't set yet, the phone's before the relays'.
- *Measured (made-up data):* 2.05 GB of phone export with 5,000 workouts, 1,500 one-hour routes, 3,000 heart rate
  recordings and 300 photos, plus its relay export, took 53 seconds and at most 133 MB of memory.

### 8.3 When the two exports disagree

Entries are matched by type and app id.

| Case | What is written |
|---|---|
| Same, once detail is set aside | The phone's |
| Only on the phone | The phone's |
| Both, different, in a type that records when it was last changed (workouts, programs, weight routines, program marks, body days, fasts, sauna and cold plunge, standard results, training profile) | The one changed last, which is what the apps do today. **Detail, photos and any field the relay copy lacks always come from the phone** |
| Both, different, in any other type | The phone's |
| Only on the relays, with a deletion marker | Not written (see deletions below) |
| Only on the relays, no marker | **Written, all of them** (Sam, 24 Dec 2026), whatever the type. The report lists them under "Only On The Relays", so Sam can delete one they had removed on the phone. That deletion then stays |
| A leftover: a split copy the relay's own list no longer names, and older than that list | Held back and listed. Today's apps hide it, which is a sign it was removed |

**A reduced relay copy never replaces the phone's.** The relay's day logs have no GPS and no heart rate
samples. To compare fairly the importer reduces the phone's copy the same way first, so only a real
difference is reported. A copy that differs only in when it was last saved isn't one. Neither is a value
that one copy leaves out because it is the app's default. The copy that wasn't written is kept in `import_items.other_json`, and the report
lists the fields that differ.

**Deletions stay deleted.** Markers are the phone's (`deletedWorkouts`, `deletedSessionIds` in fasting and
sauna, `deletedResults` and `deletedStandards` for standards). An entry is deleted when a marker is
newer than its last change. Then it isn't written, its app id goes to `deleted_app_ids`, and a later run
or phone connection can't bring it back. If a later export shows that it was edited after its marker, it is written then.

The relay's emptied records and signed deletion events count too, but **only against copies that are only on the
relays**. They never remove an entry the phone still has. The phone is the main copy: keeping one too many costs Sam a
tap, and removing one too many could lose it.

### 8.4 What becomes what

| From the phone export | Becomes |
|---|---|
| `erv_weight_training` | `exercise` (own and changed ones), `weight_routine`, `weight_workout` with a `heart_rate` file. `sessionSummaries` are worked out again by the clients and dropped |
| `erv_cardio` | `cardio_routine`, `cardio_quick_launch`, `cardio_activity`, `cardio_session` with `gps` and `heart_rate` files |
| `workoutLink` on any session | `run_id` and its places, plus one `workout_run` per session id with the shared recording stored once. If copies differ, the longest is the run's, and each other one is kept as a further file on the run and reported |
| `unifiedLink` | `unified_session_id`, `unified_block_id` |
| `erv_workouts` | `workout`, deletion markers |
| `erv_programs` | `program`, `program_mark` (old checklist ticks too), preferences (active program, strategy) |
| `erv_unified_routines` | `unified_session`, `unified_routine` |
| `erv_stretching`, `erv_heat_cold`, `erv_light_therapy`, `erv_supplements` | Their types in §2 |
| `erv_fasting` | `fast` (current and past), the schedule to preferences, deletion markers |
| `erv_body_tracker`, `files/` | `body_day` with photos; photos in no log are listed and held back |
| `erv_routine_reminders` | `reminder` |
| `erv_prefs` | `goal`, `equipment`, `training_profile`, `standard`, `standard_result`, `coach_review`, preferences |
| `erv_relay_catalogs` | Entries that differ from the built-in catalogs become `exercise`, `stretch`, `cardio_activity` |
| A workout in progress, in `erv_prefs`, `erv_workouts` or `app/`, and dashboard launches | Nothing. It is still on the phone, which sends it when it is finished. Reported as `in_progress` |
| `__unreadable_` copies, `raw/` | No row. Kept in `import_items.kept_json` up to 1 MiB, larger ones as a file only the owner can fetch from the report. Reported |
| `erv_relay_publish_outbox` and the relay status and digest stores, `erv_catalog_sync`, `erv_secure_prefs`, `media_library_manifest.json`, device settings | `dropped`, with the reason: copies of what is stored elsewhere, or only about relays or this device |

| From the relay export | Becomes |
|---|---|
| `weight/day`, `cardio/day` lists and other day logs | The same types, by §8.3; `leftover` is held back |
| `workouts/library` | `workout` for `listed` and `unlisted_newer`; `leftover` is held back; `deleted` is a marker |
| `catalog/*`, `programs/master`, `equipment`, `training-profile`, `standards/*`, `coach/*` | The same types as above |
| `media/library` and `files/` | A file with the hash of one of the phone's photos is `already_present`. Route pictures and others are held back and listed |
| `browser.json` workout drafts | Drafts in the workout builder (§11.1), `drafted_by = importer:erv` |
| A type this document doesn't name | `refused_unknown_type`, content kept |

Any field not named in §2 is kept in `extensions_json`. A test rebuilds every phone entry from its rows and
files and compares it with the export.

### 8.5 Outcomes

Every entry in either file gets exactly one: `written`, `already_present`, `changed_since_import`,
`same_in_both`, `other_copy_used`, `deleted`, `held_back`, `in_catalog` (an unchanged built-in exercise),
`shared_recording` (a copy of a run's heart rate), `in_progress`, `unreadable_kept`, `dropped`,
`refused_unknown_type`.

### 8.6 What must match

Checked inside the transaction, against the manifests:
- entries per type: the outcomes add up to the manifest's `counts`;
- **GPS:** tracks and points written equal `gps.tracks` and `gps.points`;
- **heart rate:** recordings and samples written equal `heart_rate.records_with_samples` and `samples`, plus
  one recording per run; `whole_workout_copies` equals the runs' copies found;
- **photos:** files stored equal `photos.exported`, each with its hash;
- first and last day per type.

The report shows the same numbers per type as the phone's Export screen, so Sam can compare them. It names
an entry by type and position, never by content, and is shown only to the person who ran it. For held back
and differing entries, a separate page shows both copies side by side.

### 8.7 Running it twice

`import_runs` is as NX §8.8, with `phone_sha256`, `relay_sha256` and `phone_complete`, `relay_complete`.

```sql
CREATE TABLE import_items (
  household_id  TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id       TEXT NOT NULL REFERENCES users(id),
  source        TEXT NOT NULL CHECK (source IN ('phone', 'relay')),
  record_type   TEXT NOT NULL,       -- '' for what is no entry of a list; 'workout_draft' for a browser draft
  app_id        TEXT NOT NULL,       -- '<id>~2' for a repeated id; the place when record_type is ''
  place         TEXT NOT NULL,       -- the list and position the report names it by
  entry_sha256  TEXT NOT NULL,       -- detail replaced by its content_sha256, key order ignored
  outcome       TEXT NOT NULL,
  why           TEXT,                -- the fields that differ, or why it was held back
  target_id     TEXT,
  kept_json     TEXT,                -- an entry that became no row, up to 1 MiB
  kept_sha256   TEXT,                -- a larger one, as a file
  other_json    TEXT,                -- the copy that wasn't used (§8.3), without detail
  first_run_id  TEXT NOT NULL REFERENCES import_runs(id),
  PRIMARY KEY (household_id, user_id, source, record_type, app_id)
);
```

- **The same files again:** every entry matches and nothing is written, not a row, version or change
  number. This holds after Sam edited or deleted imported records in between.
- **A newer export:** new entries import. Changed ones are `changed_since_import` and listed; they never
  overwrite, because the phone itself will send them (§9.6).
- **Held back entries** keep their content in `kept_json`, so Sam can accept them later, one by one, or all
  leftovers of a type, without the files: `POST …/import/items/accept`. An accepted entry becomes `written`.
- The app keeps the newest weekly review in two places. Equal copies are one review; if they differ, the second is held back.
- The same picture added twice to one day is stored once, and its second id is kept in `extensions_json`.
- Held back *files* (a photo in no log, a route picture) are only listed. They stay on the phone, on
  Blossom and in the export.

---

## 9. The phone and the server

### 9.1 What the phone keeps

One SQLite database, `erv_local.db`, and a folder `details/` with recordings and photos named by hash. It replaces the
single large JSON values in the stores ERV had before (`DataStore`), which were rewritten whole on every change. The
sign-in token is kept as in the other two apps, encrypted with a key in Android's keystore. The database is protected as
those stores are: private to the app, and never in Android's cloud backup.

```sql
CREATE TABLE facts (key TEXT PRIMARY KEY, value TEXT NOT NULL);   -- when the data moved here, and the counts
CREATE TABLE settings (                -- a value that isn't a list of records, and what is left of one that is
  store TEXT NOT NULL, key TEXT NOT NULL, kind TEXT NOT NULL, value TEXT NOT NULL,
  PRIMARY KEY (store, key)
);
CREATE TABLE records (
  part TEXT NOT NULL,                  -- which list of the app it belongs to
  app_id TEXT NOT NULL,
  type TEXT NOT NULL,                  -- the server's record type
  date TEXT, position INTEGER NOT NULL, map_key TEXT,
  json TEXT NOT NULL,                  -- the record as the screens show it, without its recordings
  server_id TEXT, server_version INTEGER,
  base_json TEXT,                      -- what the server had when this was changed here; NULL if unchanged
  state TEXT NOT NULL,                 -- see below
  sent_json TEXT,                      -- what was last put on the wire, until it is answered
  changed_at INTEGER NOT NULL, confirmed_at INTEGER,
  -- added in M6 (user_version 2):
  run_id TEXT,                         -- the workout it was part of
  note TEXT,                           -- why it needs the person
  server_json TEXT,                    -- the server's version while a choice is open
  files_json TEXT, derived_json TEXT,  -- the server's files of it; what a run was last worked out as
  ask INTEGER NOT NULL DEFAULT 0,      -- how far /sync/match got with it
  seen INTEGER NOT NULL DEFAULT 0,     -- listed since the server went back in time (§9.7)
  came_at INTEGER,                     -- when a change made elsewhere was last put in here
  PRIMARY KEY (part, app_id)
);
CREATE TABLE details (
  part TEXT NOT NULL, app_id TEXT NOT NULL, role TEXT NOT NULL,
  content_sha256 TEXT NOT NULL, item_count INTEGER NOT NULL,
  item_id TEXT NOT NULL DEFAULT '',    -- the photo's id
  on_phone INTEGER NOT NULL, confirmed_at INTEGER,   -- when the server last said it holds it
  loaded_at INTEGER,                   -- when old detail was loaded again (M6)
  PRIMARY KEY (part, app_id, role, content_sha256, item_id)
);
CREATE TABLE live (                    -- the cardio timer, and which workout each recording belongs to
  id TEXT PRIMARY KEY, kind TEXT NOT NULL, state_json TEXT NOT NULL, updated_at INTEGER NOT NULL
);
CREATE TABLE live_samples (            -- GPS points and heart rate, as they arrive
  live_id TEXT NOT NULL, seq INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY (live_id, seq)
);
CREATE TABLE kept_versions (           -- the copy not chosen in a clash (added in M6)
  id INTEGER PRIMARY KEY, type TEXT NOT NULL, app_id TEXT NOT NULL, part TEXT NOT NULL, date TEXT, map_key TEXT,
  json TEXT NOT NULL, side TEXT NOT NULL, why TEXT NOT NULL, at INTEGER NOT NULL
);
```

**States:** `phone_only`, `same`, `changed`, `deleted_here`, `needs_choice`, `refused` (with the server's reason), `deleted_there`
(deleted on the server before this phone connected), `built_in` (an untouched catalog entry, never sent), `copy` (a second
place the app lists the same record) and `unreadable`.

**Hidden rows** under `erv_sync/` hold what the app has no list for: the runs, worked out from the workouts that name one, catalog
stretches and cardio activities, and older coach reviews.

**How the app uses it.** The screens and repositories didn't change. Each still reads and writes a store with named
values, through the same interface as before. Under it, a value that holds lists is taken apart into one row per record,
as text and not through the app's models, and only the rows that differ are written. A recording is taken out of its
record and filed by hash. What was stored comes back character for character, except that the days of one log are in
date order.

- **`date`** is the day of the day log a record came from, and empty where the app keeps no day logs.
- **`part`** is finer than the type: saunas and cold plunges are one type and two lists.
- **A field this version doesn't know** is kept when it edits the record.
- **A value that can't be taken apart** (damaged, or not what ERV expects) is kept whole in `settings`, and the app
  treats it as before: it sets a `__unreadable_` copy aside. Its records don't count as deleted.
- **A deleted record** leaves its row with state `deleted_here` and no content, for the server to be told of.
- **Not moved:** the four stores about relays (catalogs, outbox, its status, digests), the encrypted settings, and the
  list of files on Blossom. They end with relay sync in M6.

**No Room.** FiatLife's phone uses it. ERV writes its few statements itself, behind a small interface, so the tests
that stop the app at every write run on real SQLite on any computer instead of needing a phone. Android's own SQLite is
used with a write-ahead log and `synchronous = FULL`: a save that has returned is on disk.

Plus one row with the server address, whose data this is, and the feed cursor.

**There is no separate queue.** What has to be sent is every record whose `state` isn't `same`, and every
detail with no `confirmed_at`. The list can't be lost, get out of step with the data or need rebuilding. With
no server, everything is `phone_only`, and connecting one later is ordinary sending.

### 9.2 Recording a workout

1. **Start** saves the workout in progress: a `live` row for the cardio timer, and the run or the open weight workout
   in the store it always was in. Nothing on this path touches the network or waits for sync.
2. **Every set, lap, pause and step** is saved before the screen moves on. GPS points and heart rate samples are
   appended as they arrive, at most 5 seconds behind. **This is new for heart rate**, which was only in
   memory until the workout was saved (PROPOSALS, Findings 1).
3. If the app is killed or the phone restarts, ERV opens on the workout where it was.
4. **Finish** writes the detail files and syncs them to disk, then in one database transaction adds the records
   (a run and its parts, or a single session), their `details` rows, and removes the workout in progress. A crash before
   that transaction leaves the workout in progress. A crash after it leaves it finished. There is no third state.
5. If the phone's storage is full, ERV says so at once and keeps the workout in progress open, with the heart rate, route
   and sensor totals that were about to be saved.

Editing a finished workout is one transaction on the phone, online or not.

### 9.3 Sending and fetching

**When:** on opening the app, after each change, every minute while it is open, and through Android's
WorkManager when there is a network, which survives closing the app and restarting. Away from home the server may
not be reachable for days. Each failed try waits longer, up to an hour, and it never gives up. Sync runs at low
priority and never reads or writes `live`.

**Order in one round:**
1. Ask `/sync/match` for every record the server was never asked about, then fetch the change feed page by page, saving
   each page and its cursor in one transaction. A record that was matched but isn't in the feed is asked about again.
2. Send deletions and changes with `expected_version`, new records with their `external_id`.
3. For each record with detail: upload its files, then send the record naming them.
4. Fetch again, for what sending changed.

**Why nothing is doubled.** Every request can be repeated. A new record carries its app id; an upload is named
by its hash; an edit carries the version it was made from. If an answer was lost, `sent_json` tells the phone
that the values now on the server are its own. Before re-sending a **new** record whose answer was lost, the
phone asks `/sync/match`, so one that was deleted elsewhere meanwhile isn't made again.

**One bad record doesn't hold up the rest.** If the server refuses a record it is marked `refused` with the
reason, shown under **Not Accepted**, and sending goes on. If the sign-in has ended (30 days unused), everything stays, recording goes on, and ERV
asks to sign in.

### 9.4 When both sides changed

- The phone compares three copies: what it last had from the server (`base_json`), its own, and the server's now.
- **Different fields changed:** both changes are kept, without asking (Q3). A list such as a workout's sets counts as
  one field.
- **The same field changed:** the record becomes `needs_choice`. Both versions stay, the phone keeps showing its own,
  and a **Needs Your Choice** screen shows them side by side: **Keep mine**, **Keep the server's**, or **Keep both**
  (for sessions and library items: the phone's becomes a second record).
- **Deleted on one side, changed on the other:** asked the same way. Nothing is deleted until answered.
- The copy not chosen goes to `kept_versions` and can be looked at and put back. It is removed after a year.
- Until a choice is made, new edits still work and the rest still syncs.
- **Everything is compared as the server's body for it,** field by field. Times stamped by the app never clash. With nothing to compare
  with, a blank gives way to a value and anything else is asked.
- **A form that was open when a change came in** saves over it without knowing. The first edit within a day of such a change therefore
  puts the server's version into `kept_versions`.
- An exercise nobody changed from the built-in catalog never clashes; the server's is taken.
- A record deleted on the server that was `same` here goes from the phone too, and stays in `kept_versions` for a year.

### 9.5 What the phone may drop

Records, summaries and previews are never dropped. **Only detail is, and only when all of these are true:**
1. the workout is more than 12 months old;
2. the record is `same`, with nothing waiting or undecided;
3. the server confirmed the file at least 30 days ago;
4. it confirms it **again, right now**, by reading it from disk (`/sync/held`);
5. the phone is connected to a server. In no-server mode nothing is ever dropped.

Opening an older workout shows its summary, small map and small graph at once, and loads the full detail from the
server. Offline it says **Full detail is on your server**. Loaded detail is kept for 30 days. Body photos stay on the
phone.

Today's setting that turns off keeping GPS routes stays as it is: a route it leaves out was never saved anywhere.

### 9.6 Connecting, signing out, changing person

**Connecting** (enter the address, sign in with Amber, a bunker or a password):
1. ERV shows whose account it is and what will happen, with counts, before anything is sent.
2. For every record it asks `/sync/match`:

| Server says | The phone |
|---|---|
| `unknown` | Uploads it |
| `here`, same content | Marks it `same` |
| `here`, different, not edited since the import | The phone's is newer: sends it as an edit |
| `here`, different, edited on the server | §9.4 |
| `deleted` | Moves it to a **Deleted On The Server** list. Kept until the person agrees or uploads it again |

3. Then it fetches everything the phone doesn't have.
4. This can stop at any point and carries on where it was. Recording works throughout.

**Signing out** keeps everything on the phone and says how much hasn't been sent. New workouts wait there. Private data does not go back
to the relays: once a phone has connected, they stay off for it, also when the sign-in has ended.

**A new server for the same person** (the same Nostr key, another account id) is asked about first, and then met as in the table
above. The sign-in is never shown to a new address.

**Delete all data** on a connected phone deletes only the phone's copy, signs out and tells the server nothing. The marks of
what was deleted go too, also when ERV was stopped half way, so connecting later brings everything back. Deleting **one section** is an
ordinary deletion and reaches the server; the dialog says so.

**Signing in as someone else.** The phone's data has an owner. If the account is a different person, ERV uploads
nothing and shows nothing of theirs, and says that this phone holds another person's data. A second person uses their
own phone.

### 9.7 When the server went back in time

After a restore the feed answers `410` and the phone lists everything again. FiatLife's and NoMoXcel's phones then drop
what the server no longer has. **ERV's doesn't.** A record or detail file the phone holds and the server doesn't, with no
deletion on record, is uploaded again if the phone had it confirmed. The phone says how many. Records changed on the
phone's side since the backup follow §9.4.

If the phone's own database can't be opened, ERV sets the damaged file aside, never deletes it, and never treats
"empty" as "deleted". It fetches from the server and says what happened.

---

## 10. Moving Sam's phone in place

The new version installs over the old one: same package id (`com.erv.app`), same signing key, higher version code.
Sam never uninstalls, clears data or restores a backup.

1. **Before:** the server is installed and both exports are imported and compared (M3).
2. **First start of the new version.** If a workout is in progress, ERV opens it as before, on the old stores, and moves
   nothing until the first start after it is finished or discarded. Then it copies the old stores into `erv_local.db`, reading the stored text and not the app's
   models, so unknown fields survive. Photos that are in no log, and `__unreadable_` copies, move too and are listed.
3. **It checks before switching:** per type the counts, GPS points, heart rate samples and photo hashes in the new
   database must equal the old stores'. Every value is also read back and compared with the old
   one. Only then does ERV start using the new one. It is all one transaction, so a move that is stopped begins again at the
   next start. If anything differs or fails, it goes on using the
   old stores, fully working, and shows what went wrong.
4. **The old stores stay on the phone, unchanged.** Nothing writes to them again. Settings shows the counts of what moved,
   next to "Export everything". The one thing that removes them earlier than step 8 is the person deleting all their data.
   Deleting one section, or one record, changes only the database; the app says that the old copy still has it.
5. **ERV works with no server at this point**, on the new database. Relay sync goes on as before until a server is
   connected.
6. **Sam connects the server.** §9.6 finds the imported records and sends whatever was logged after the export.
7. **Settings shows Everything Is On Your Server** only when every record is `same` and every detail file is
   confirmed, with counts per type to compare.
8. **The old stores go only when Sam taps Remove Old Copy.** It is offered 30 days after step 7 at the earliest, and only while
   step 7 still holds. "Export everything" stays, and is updated to export the new database too.

An update can't be undone on Android without uninstalling. So the fallback is step 3 and step 4, not going back to an old version.

---

## 11. The web app, Maple and Nostr

### 11.1 Workout builder and planner

- **Builder.** Saving writes the `workout` record with `expected_version`. **Publish** goes: saved means it is on the
  server, and the phone gets it at its next sync. If the phone changed it meanwhile, the builder shows both.
- **Unfinished work** moves from one browser's `localStorage` to the crate's drafts, which B §8 has for a person's own
  unfinished work. It then follows Sam to any browser and survives logging out. The browser keeps a copy only while the server
  can't be reached.
- **Planner.** The week is a `program` record; which one is active is a preference. The phone shows it offline.
- **Shapes stay the same.** `segments_json` and `weekly_schedule_json` are today's structures, so the phone's live workouts
  and JSON import keep working.
- A workout in progress on the phone uses the copy it started with. A change in the builder can't alter it.
- The web app shows history, maps, graphs and progress from the server's full data, which it never had before. Body weight and
  measurements show; photos don't (§1.6).
- **Maps have no background.** A route is drawn as a line with its distance and start. Map pictures would come from an outside
  service, which would learn where the person was. A recording of more than 5,000 points is thinned to 5,000, and the figure
  says so.
- **Only the signed-in person's own records are shown**, except in the approval list. What others share is on the server but
  has no page yet.
- **A draft remembers which version it began from**, in its note. That is how the builder knows of a clash, also in another
  browser, and also when the workout was deleted meanwhile.
- **Light, dark or as the device** is chosen in each browser, and starts light.
- **Two builds from one source** until M7's switch-over: `VITE_BACKEND=server` makes the app for this server, and without it
  the relay app is built as before.

### 11.2 AI coach

**Each person chooses who coaches them** in Settings (`PUT /coach`): Maple, which is the default, an agent of their own, or
nobody. With anything but Maple the server refuses to send that person's data to it, and the app writes no weekly update.

An agent of their own runs elsewhere and uses `/mcp` with a key (§5). It reads `coach_guide` for a review's shape and drafts a
`coach_review`, which counts once its person approves it. The Approvals page shows the review as it will look, and says so when
it isn't in a shape the app can show. Reviews from either coach are listed in the same place, with the name the writer gave in `model`.

The rest of this section is about Maple.

- **Stays as built** (M0–M3 of the AI plan): the browser builds the training context, shows exactly what will be sent, and the
  server adds its instructions and passes it to Maple Proxy.
- **One service for the server, set by an admin.** Once it is on, everyone who can sign in may ask the coach, about their own
  records only, and the admin's Maple account pays. For anyone but an admin the weekly review stays off until they turn it on.
- **The server checks too.** It refuses a context with a field it doesn't know, or with a place, a photo, a key or a relay
  address at any depth.
- **What changes:** the provider's key goes to the crate's encrypted server credentials. The address must be in
  `ERV_OUTBOUND_ALLOW`, which the package sets for `maple-proxy.startos`. Answers are streamed with the
  crate's outbound client ([E5](PROPOSALS.md)). Closing the page or cancelling hangs up on the service.
- **Reviews are records.** A finished review is saved as a `coach_review` and reaches the phone with the next sync, readable
  offline. The separate "send to phone" step goes.
- **The weekly review** still runs when the web app is open, because the context is built in the browser.
- **It isn't a job**, though B §12 names `ai_request` as one: a person is watching the answer arrive, and nothing half finished is
  saved.
- Off by default. No prompt or answer is logged. **The context never holds GPS points, places, photos or notes from the body
  log.** AI output is always a draft the person saves.
- Workout and weekly-plan suggestions (AI M4, M5) share the builder's drafts and approvals across both Maple and MCP agents:
  agents read `program_guide`, validate paired workout/program drafts (`external_id: "client:<id>"`) with `check_program`,
  and check/fulfill queued athlete requests and draft feedback via `coach_requests` (`list_requests` / `complete_request`).

### 11.3 What stays on Nostr

| Stays | How |
|---|---|
| Signing in | NIP-07 and bunker on the web, Amber, bunker or the phone's own key on Android. Password works too. The server never sees a secret key |
| Sharing a workout publicly | From the phone, on a tap, signed on the phone, to the person's public relays, with an optional picture on their public media server. The preview shows exactly what will be public |
| Everything under `erv/` (kind 30078), deletions, private Blossom uploads | **Stops** when a server is connected. The code goes after Sam says so. What is already there is never deleted by ERV |

---

## 12. Questions for Sam

| # | Question | Answer |
|---|---|---|
| Q1 | Can some health data never be shared with the household, even by choice? | **Yes** (Sam, 24 Dec 2026). Only workouts, plans and equipment can be shared; everything else is personal (§1.6) |
| Q2 | A logged workout that is only on the relays, with no sign it was deleted: import it, or hold it back? | **Import them all** (Sam, 24 Dec 2026). They are listed in the report (§8.3) |
| Q3 | If the phone and the web app changed different parts of the same record, may ERV combine them without asking? | **Yes** (Sam, 24 Dec 2026) |
| Q4 | Should syncing through relays end for everyone? | **Yes** (Sam, 24 Dec 2026). Sam believes nobody else uses the app |
| Q5 | How does training equipment relate to CypherLog? | **ERV is the place of record** (Sam, 24 Dec 2026). Gear is added and edited in ERV, and CypherLog can show it (§4.1). Recorded workouts can be shared (§1.6) |

Sam also accepted proposals **E1 to E7** in [`PROPOSALS.md`](PROPOSALS.md) (24 Dec 2026).

---

## 13. What each part of BACKEND.md means for ERV

| B § | For ERV |
|---|---|
| §1 Start | A new binary, `erv`, on the crate, in a new `server/` folder. `apps/web/server` stays until Sam says it can go |
| §2, §3 Storage, configuration | Database is the record: `erv.db`, `files/`. `ERV_DATA`, `_LISTEN`, `_PUBLIC_URL`, `_ALSO_URLS`, `_TRUSTED_PROXIES`, `_OUTBOUND_ALLOW`, `_TIMEZONE`, and the crate's others |
| §4 Records | §1, §2. Narrower visibility, as B §4 allows for ERV |
| §5 Accounts | Invitation only; signer or password |
| §6, §7 API, change feed | §3; the feed unchanged |
| §8 Drafts | Agents' proposals, and the builder's unfinished work |
| §9 Secrets | Maple's key |
| §10 Notifications | None at first |
| §11 Files | Detail and photos. Import uploads in parts, because tus isn't built in the crate |
| §12 Jobs, outbound | No own jobs. Maple Proxy, and the peers a person connects |
| §13 Backups | Crate, plus `erv import`. The nightly copy covers `erv.db`; `files/` is covered by StartOS backups |
| §14 MCP | §5; migrations are `erv_0001…` |
| §15 Importer | §8, from two zips instead of relay batches |
| §16 Rules | INVARIANTS Part B |
| §17 Shared crate | At a pinned revision, with the accepted proposals added there first |
