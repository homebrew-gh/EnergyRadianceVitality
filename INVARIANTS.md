# Invariants

The rules ERV's server and phone app must never break. [`SCHEMA.md`](SCHEMA.md) says what the system is;
this file says what must stay true while it changes. Status: **accepted by Sam (24 Dec 2026).** The tests
of M1 exist, in `server/tests/`; every other test name here is planned. Each test lands in the milestone named in
[`MILESTONES.md`](MILESTONES.md).

**For anyone changing the code (people or agents):**
- A change that adds a route, a writer, a record type, a credential path, an import mapping or a place the
  phone stores data must still pass every test below.
- If a rule has to change, change this file and its test in the same commit, and say why.
- The reviewer owns these tests. Never weaken, skip or delete one to make it pass.
- Each test is written first and seen to fail (against the empty code, or with its guard taken out), then
  made to pass. Reports give exact pass and fail counts.
- Shared mechanisms are specified in `homebrew-transition/BACKEND.md` and `homebrew-server/SPEC.md`, ERV's
  own in `SCHEMA.md`. A new mechanism is proposed in [`PROPOSALS.md`](PROPOSALS.md) first.
- **Tests use synthetic data only.** Sam's exports are used by Sam, in M3, and never enter the repo, a
  fixture, a log or a test. That includes counts, dates, places and photos.

A failing test's message starts with the rule it guards, for example `[O3]`.

| Part | Rules |
|---|---|
| **O** | Offline and sync: the phone and the server together |
| **H** | ERV's data: import, detail, privacy |
| **B** | BACKEND §16, as it applies here |

---

## Part O: Offline and sync

The most important part. These tests run the phone's real storage and sync code against a real `erv` server
on made-up data. Between them sits a **faulty network** that can refuse connections, cut one before the
request arrives, cut one **after the server saved but before the answer arrives**, stall, answer with an error, and
stay down for a set time.

### O1. A workout never waits for the server
- Starting, recording, pausing, finishing, editing and deleting a workout make no network call and don't wait
  for one. With the server unreachable, stalled or answering errors, each step takes no longer than with no server set up.
- A sync that is running never holds a lock that saving a workout needs.
- Tests: `workout_path_makes_no_network_call`, `workout_steps_not_slowed_by_stalled_sync`.

### O2. Everything is on the phone first
- When the screen says a set, lap or finished workout is saved, it is on disk. GPS points and heart rate samples
  are at most 5 seconds behind.
- Killing the app at any moment of a workout, or restarting the phone, brings back the workout with everything up to that point.
- Finishing is all or nothing: killed at any step of it, the workout is either still in progress with all its data, or finished
  with all its data. Never both, never neither.
- A full disk is reported at once and loses nothing already saved.
- Tests: `kill_at_every_step_of_a_workout`, `kill_at_every_step_of_finishing`,
  `heart_rate_survives_process_death`, `disk_full_keeps_workout_open`.

### O3. The connection can go at any time
The same scripted workout (a lift with 20 sets, a cardio leg with GPS, heart rate throughout) is run with the
connection cut:

| When | Test |
|---|---|
| Before it starts, back after it ends | `cut_before_workout` |
| During it, back during it | `cut_during_workout_returns` |
| During it, back days later, with the app closed in between | `cut_during_workout_returns_days_later` |
| At the moment of finishing | `cut_at_finish` |
| After it, at **every** request of the sync, once before the request arrives and once before the answer does | `cut_at_every_sync_request` |
| During it, with the phone restarted before the connection returns | `cut_then_reboot` |
| Ten workouts, edits and deletions over 60 simulated days with no connection | `sixty_days_offline` |

After each, the server holds exactly one copy of every record, equal to the phone's, with every GPS point and
heart rate sample, and the phone has nothing left to send.

### O4. Nothing is lost
- A record or detail file made on the phone stays there, in full, until the server confirms it, however long that
  takes. An expired sign-in, a refused record, an expired upload, an app update or a changed address changes nothing about that.
- What is waiting is worked out from the data itself, so it can't drift from it.
- One refused record doesn't stop the others, and is shown to the person.
- Tests: `unsent_survives_everything`, `one_refused_record_does_not_block`, `expired_upload_is_sent_again`.

### O5. Nothing is doubled
- Any request can be sent twice, or its answer lost, without a second record, set, tick or file.
- A new record whose answer was lost, and which was then deleted elsewhere, isn't made again.
- Two devices that make the same body day offline end up with one.
- Tests: `every_request_twice`, `lost_answer_then_deleted_elsewhere`, `same_day_made_twice`.

### O6. Both versions are shown, and neither is lost
- The same field changed on the phone and the server gives one record that needs a choice, with both versions readable
  on the phone. Nothing is overwritten on either side until the person chooses.
- Different fields changed: both changes are in the result (Q3).
- Deleted on one side and changed on the other always asks.
- The version not chosen can still be seen and put back.
- **Keep both** gives two records, each with its own detail.
- Randomized: 10,000 made-up runs of edits, deletions, cuts and restarts on two sides. At the end every value ever typed is in the
  record, in a kept version, or was replaced by a later value on the same side.
- Tests: `clash_shows_both`, `different_fields_combine`, `delete_against_edit_asks`, `loser_can_be_put_back`,
  `random_histories_lose_nothing`, `a_form_opened_before_a_change_came_in_loses_nothing`, `matched_then_cut_then_deleted_elsewhere`.

### O7. The phone drops only what the server really has
- Only detail, only past 12 months, and only when every condition of SCHEMA §9.5 holds. Each condition has a test that
  breaks just that one and sees nothing dropped.
- If the server's file is missing or damaged on disk, `/sync/held` says so, nothing is dropped, and the phone sends it again.
- Dropped detail comes back byte for byte when the workout is opened.
- Every workout, of any age, opens offline with its summary and previews.
- With no server, nothing is ever dropped.
- Tests: `drop_needs_every_condition`, `damaged_server_file_is_not_held`, `dropped_detail_round_trips`,
  `old_workouts_open_offline`, `no_server_never_drops`.

### O8. No server, no sign-in
- Every feature of today's app that doesn't need a relay works with no account, no server and no network.
- Connecting later uploads everything: every record and detail file on the phone is on the server, once.
- Stopping that upload at any request and starting again gives the same result.
- Tests: `app_works_without_server`, `connect_later_uploads_all`, `connect_cut_at_every_request`.

### O9. Nothing but a person's own choice clears the phone
- Signing out, an expired sign-in, a new address, a different account, an empty answer from the server, a `410`, a restored
  server and a damaged local database never remove a record from the phone.
- A different person's account neither receives this phone's data nor shows theirs on it.
- After a server restore, what the server lost and the phone still has goes back, and what was deleted on record stays deleted.
- Tests: `phone_is_never_cleared_by_the_server_side`, `other_account_uploads_nothing`, `restored_server_is_refilled`,
  `damaged_local_db_is_set_aside`.
- **Delete all data** is that person's own choice about the phone. The server is told nothing, then or when the phone connects again:
  `deleting_everything_on_the_phone_deletes_nothing_on_the_server`.

### O10. The move happens in place
- The new version installs over the current one: same package id, same certificate, higher version code. The build check fails
  otherwise.
- Made-up old stores of every kind (empty, large, with unknown fields, with `__unreadable_` copies, with a workout in progress) move
  with every count, GPS point, heart rate sample and photo hash equal. Killed at any step, the next start finishes or starts over.
- If a check fails, the app runs on the old stores and loses nothing.
- The old stores are byte for byte unchanged until the person taps **Remove Old Copy**, which is offered only when everything is confirmed.
- Tests: `release_is_an_update`, `old_stores_move_whole`, `kill_at_every_step_of_the_move`, `failed_move_keeps_old_app_working`,
  `old_stores_untouched`.

---

## Part H: ERV's own data

### H1. The import's counts match
- For every type in each export, the outcomes add up to the manifest's count.
- GPS tracks and points, heart rate recordings and samples, and photos written equal the manifest's, as SCHEMA §8.6 says.
- If one differs, nothing is written. The test plants one missing point, one missing sample, one missing set, one missing photo and
  one wrong day, and each must be caught.
- The generator that made the files works out the same numbers from what it put in.
- Tests: `import_counts_match_manifests`, `import_catches_planted_errors`, `import_rolls_back_when_counts_differ`.

### H2. A reduced copy never replaces a fuller one
- With both exports holding the same workout, the stored one has the phone's GPS, heart rate and photos, whichever file is read first and
  whichever was changed last.
- A relay copy that differs only by lacking detail isn't reported as a difference. One that really differs is, with the fields named and the
  other copy kept.
- The relay export alone is refused.
- After the import, an edit that leaves out `files` leaves them attached.
- Tests: `phone_detail_always_wins`, `reduction_is_not_a_difference`, `real_differences_are_listed`, `edit_cannot_drop_files`.

### H3. Deletions stay deleted
- An entry with a deletion marker newer than its last change is never written, by any order of files, later run, phone connection or lost answer.
- An entry edited after its marker is kept, as the apps do.
- An emptied or signed-deleted relay record speaks only for relay copies, never against an entry the phone still has.
- Everything that is only on the relays with no marker is written and listed. If Sam then deletes it, no later run or phone brings it back.
- A leftover copy the apps already hide is held back and listed, and written only when Sam accepts it.
- Tests: `deleted_never_returns`, `edited_after_delete_is_kept`, `relay_only_is_written_and_listed`, `leftover_is_held_back`.

### H4. Running the import twice adds nothing
- The same files again change no row, version, change number, file or preference, also after records were edited or deleted in between.
- A newer export adds only what is new and overwrites nothing.
- After the import, connecting the phone that made the export creates no record.
- Tests: `import_twice_changes_nothing`, `every_entry_has_an_outcome`, `newer_export_overwrites_nothing`, `phone_finds_its_imported_records`.

### H5. Nothing in the exports is lost
- Every entry in both files ends in one outcome, and every outcome but `written` says why.
- Rebuilding each phone entry from its rows, `extensions_json` and files gives the exported JSON: numbers equal as doubles, detail equal byte for byte.
- Unknown fields, unreadable copies and unknown types are kept and can be read back.
- Tests: `import_round_trips`, `every_entry_has_an_outcome`, `unreadable_is_kept`.

### H6. Private by default, and some things always
- A record made by a person, a draft, the importer or a phone is private unless the request says otherwise, with one member or two.
- Types that can't be shared refuse it on every path: create, edit, `/share`, draft, import.
- A shared session gives other members no route, preview, samples or place unless its owner included them.
- Tests: `private_by_default_with_two_members`, `never_shareable_types`, `shared_session_hides_detail`.

### H7. Body photos
- Photo bytes are answered only to their owner's signed-in phone. Every other caller, including the owner's browser, any key and another
  member, gets the same `404` as for no such file.
- No list, feed page, card, search hit, draft, MCP result or log names a photo's id or hash to them either.
- Tests: `photos_only_to_the_owners_phone`, `web_app_never_sees_photo_ids`.

### H8. Sensitive content stays where it belongs
- No log line, error, notification, card or job payload holds a coordinate, heart rate, weight, note, exercise, date of a workout or photo hash. The test
  plants marked values in every field of every type and searches everything the server wrote outside its data folder.
- Import uploads are removed after the run, after a refusal and after a crash.
- What goes to Maple is exactly what the preview showed, and never holds coordinates, photos or body log notes.
- Tests: `planted_values_never_leak`, `import_says_nothing_of_the_content`, `import_staging_is_cleaned`, `coach_context_is_what_was_shown`,
  `what_may_not_be_sent_is_not`.
- A person's own agent sees heart rate only while they allow it for that key, and never a route or a photo. Someone who chose another coach
  sends Maple nothing.
- Tests: `agent_heart_rate_is_off_until_its_person_says_so`, `heart_rate_off_covers_every_session_type`, `an_agent_cannot_give_itself_heart_rate`,
  `another_coach_means_nothing_is_sent`.

### H9. Long histories stay fast
- Lists, the feed and the nightly copy never open a detail file.
- On a made-up ten years (5,000 workouts, 1,500 GPS routes, 3,000 heart rate recordings): a page of 200 workouts, an exercise's whole history and
  one workout with its full route each answer in under 200 ms on Sam's machine. The phone opens its history in under one second.
- Tests: `lists_never_open_detail`, `ten_year_history_is_fast`.

### H10. The clients and the server agree
- The built-in catalogs in the server equal the app's. App ids for old entries without one are the same in Kotlin and Rust. JSON written by the web builder
  opens on the phone, and the other way round.
- Tests: `catalogs_match`, `legacy_ids_match_kotlin`, `workout_json_round_trips_both_clients`.

### H11. Relays
- The server never opens a relay connection. Once connected to a server, the phone publishes nothing under `erv/`. No code path deletes anything from a relay or Blossom.
- A public share goes out only after a tap on its preview, and holds only what the preview showed.
- Tests: `server_has_no_relay_code`, `connected_phone_publishes_nothing_private`, `share_is_what_was_shown`.

---

## Part B: BACKEND.md §16, as they apply here

Rules 1–19 hold exactly as written there. Where the mechanism lives in the crate, its own test proves it in general, and ERV's test proves it over ERV's
routes and types.

| Rule | What ERV's test adds | Planned tests | Milestone |
|---|---|---|---|
| B1 Hidden is the same as missing | Every route and tool, for each of the 32 types, answers byte-identically for a missing id, another household's, another member's private, a deleted one, and one a token can't see. Also `/files`, `/series`; `/sync/match` and `/sync/held` answer `unknown` and "not held" for another person's | `inv_hidden_equals_missing`, `inv_match_is_no_oracle`, `others_imports_look_missing` | M1, M2 |
| B2 Derived data follows its source | Previews, the exercise index, cards, search and backlinks never count or name a hidden record | `inv_derived_follows_source` | M1 |
| B3 Import ids never cross owners | Two members with equal app ids (both have `me`, both have the same body day) each get their own and learn nothing | `inv_external_id_no_cross_owner`, `two_members_import_the_same_ids` | M1, M2 |
| B4 Unknown fields survive | On create, edit, import, draft, export, and through the phone's database and back | `inv_unknown_fields_survive`, `every_type_comes_back_as_it_was` | M1, M2, M5 |
| B5 Validate before writing | Every create, edit, file attach, share, approval and import writes all or nothing, with a failure injected after every statement | `inv_failed_write_leaves_nothing`, `inv_failed_import_leaves_nothing` | M1, M2 |
| B6 Tokens can't become people | No token reaches account, token, agent setting, coach choice, admin, share, `/sync`, `/ai` or import routes; agents only draft | `inv_tokens_cant_become_people`, `no_token_can_import`, `an_agent_cannot_give_itself_heart_rate` | M1 |
| B7 Every route is classified | The sweep fails on an unclassified route; `openapi.json` matches | `inv_every_route_classified`, `openapi_matches_routes` | M1 |
| B8, B9, B10, B15 | Crate tests | crate | — |
| B11 Cookie writes need Origin and JSON | Every ERV write route, and the binary uploads (Origin still required) | `inv_cookie_writes_need_origin` | M1, M2 |
| B12 Secrets stay encrypted | Maple's key is in no response, log, export or backup in the clear | `inv_ai_key_never_shown` | M4 |
| B13 Background work is never lost | Crate jobs only; crate test | crate | — |
| B14 The server reaches out only where allowed | Only Maple Proxy at its allowed address, and granted peers. The importer makes no request. A picture address in a record is never fetched | `inv_outbound_only_where_allowed`, `inv_import_makes_no_requests` | M2, M4 |
| B16 Migrations are crash-safe | ERV's own re-run after a crash part way | `inv_migrations_rerunnable` | M1 |
| B17 A backup restores | Back up, keep writing, restore: cursors answer `410`, a full listing equals the restored database, `check` names any detail file that is missing, and a phone refills it (O9) | `drill_restore` | M1, M5 |
| B18 Kill -9 never corrupts | At least 200 kills under mixed writes, uploads and imports; afterwards `integrity_check` is `ok`, every acknowledged write is there, and no row names a file that isn't | `drill_kill_loop` | M2 |
| B19 Every sweep proves it exercised something | Each test fails below its own floor of routes, types, callers, kills, cuts or entries | in each test | all |

---

## Test data

- **The builder.** `PhoneExportBuilder` and `RelayExportBuilder` make zips from a described set of records and work out the expected numbers on their own. They cover
  every type and every outcome of SCHEMA §8.5.
- **The golden files.** One phone zip and one relay zip made by the **real** exporters from made-up data, checked in. They prove the builders and the exporters agree.
- **The large pair.** Ten made-up years, built when the test runs, not checked in.
- Coordinates are drawn on open ocean. Photos are generated images. Keys are made for the test. Names are plainly invented.
- **Shared vectors** in `shared/test-cases/` (and the built-in lists in `server/catalogs/`) hold catalog, legacy id and workout JSON cases that Kotlin, TypeScript and Rust all read.

## Where each part is tested

| Rules | Milestone |
|---|---|
| H6–H10 on the server, Part B | M1 |
| H1–H5, B18 | M2 |
| H8 (coach) | M4 |
| O1–O10, H9 on the phone | M5, M6 |
| H11 | M6, M7 |
