# Proposals

Changes to something shared (BACKEND.md, homebrew-server, PLAN.md, another app) that ERV's spec needs, each
with a suggested fix. Choices that touch only ERV are in
[`SCHEMA.md`](SCHEMA.md), and questions for Sam in its §12. Numbered `E`, so they don't collide with
CypherLog's `P`, FiatLife's `F` and NoMoXcel's `N`.

Status: **E1 to E7 accepted by Sam (24 Dec 2026).** E1, E2, E4 and E7 are built and merged in homebrew-server. E5 is
built there with M4. E3 and E6 come with the milestone that needs them. E8 and E9 are built for M6, in homebrew-server pull request 12 (27 Dec 2026).

| # | Proposal | Changes | Needed by |
|---|---|---|---|
| E1 | Types that are private by default, or always | homebrew-server | M1 |
| E2 | A larger limit for chosen JSON fields | homebrew-server | M1 |
| E3 | Import with the id the phone already uses | BACKEND §15 | M2 |
| E4 | Read numbers exactly | homebrew-server | M1 |
| E5 | Stream an answer from an allowed address | homebrew-server | M4 |
| E6 | CypherLog shows ERV's equipment | CypherLog, PLAN.md | M8 |
| E7 | Let an app leave out parts of a record depending on who asks | homebrew-server | M1 |
| E8 | Replace a damaged file when it is uploaded again | homebrew-server | M6 |
| E9 | Build only the feed records that are sent | homebrew-server | M6 |

## E1. Types that are private by default, or always

**Today.** The crate makes a new record `private` while a household has one member, and `household` as soon as it
has two, unless the request says otherwise. A type can be `always_shared`. There is no opposite.

**Need.** Health data is private by default even in a shared household. If a second person joined, the next workout
from any client, agent or draft that didn't set a visibility would be shared.

**Proposal.** Two settings on a record type: `private_by_default()` and `always_private()`. The second refuses
`household` everywhere, as `always_shared` refuses `private`. BACKEND §4 already allows narrower rules for ERV.

**Other option.** Have every client always send `private`. One that forgets shares health data, and the server
couldn't tell.

## E2. A larger limit for chosen JSON fields

**Today.** A JSON field holds at most 64 KiB. A request body holds 2 MiB.

**Need.** ERV splits large library workouts over several relay events today because they get big. A long program or
workout can pass 64 KiB, and then couldn't be imported or saved.

**Proposal.** An optional limit per field, up to 1 MiB, with 64 KiB staying the default. ERV sets it for a workout's
segments, a program's week, a lift's entries and an old unified session.

**Other option.** One row per segment and item: more tables, and saving a workout becomes many writes.

## E3. Import with the id the phone already uses

**Today.** BACKEND §15 uses `nostr:<event id>`. NoMoXcel's N7 uses `nostr:<type>:<old id>` for entries of a list, and
asked ERV to check whether it has such lists. **It does:** day logs hold many workouts, and the workout library, exercises,
routines and programs are lists too.

**Need.** ERV's main source is a phone, not relays, and the same phone connects right after the import. The server has to see that
its workouts are the ones just imported.

**Proposal.** For an app whose records were made with their own ids on a device that will go on syncing, the importer uses that id in
the form BACKEND §4 gives for offline records: `client:<app id>`. The event id and a hash of the entry stay in `import_items`, as N7 has
it. BACKEND §15 gets one sentence.

**Text for BACKEND §15, after step 3** (that repo is read-only from here, so Sam or a session there adds it):

> An app whose records were made with their own ids on a device that goes on syncing imports them as
> `client:<app id>` (§4) instead of `nostr:<event id>`, so the device finds them again and makes no second copy. The
> event id, or a hash of the entry, stays in the app's import bookkeeping.

**Other option.** Keep `nostr:…` and add a table that maps the two. That is one more thing that can be wrong exactly where a mistake
makes doubles.

## E4. Read numbers exactly

**Today.** The crate reads JSON with `serde_json` without its `float_roundtrip` feature. Its documentation says a number may then
come out different in the last digit.

**Need.** Weights, distances and measurements are doubles. A value that changes in its last digit makes a record look edited, which can show
a clash nobody made. GPS points aren't affected, because their stored text is kept.

**Proposal.** Turn the feature on in the crate. It makes reading numbers somewhat slower. FiatLife's and NoMoXcel's amounts are text and don't change.

## E5. Stream an answer from an allowed address

**Today.** The crate's outbound client can post JSON to an address the admin allowed and return the whole answer.

**Need.** The coach shows its answer as it arrives, and an answer can take minutes. ERV's present server does this with its own client, which the
crate's rule against other ways out (B §16 rule 14) wouldn't allow.

**Proposal.** `post_json_admin_stream`: the same address check, redirect rule and size cap, with the answer handed on in pieces, a limit on
silence between pieces, and stopping when the browser goes away.

**As built.** `post_json_admin_stream`, with limits on silence, total time and size. Dropping it hangs up. Two small additions came with it:
`get_json_admin_open`, for a model list at an address that needs no key, and `set_server_credential`, so an app can store a server's key
encrypted from its own settings page. Nothing changes for an app that uses none of them.

**Other option.** Wait for the whole answer. Simpler, but a minute or more with nothing on screen.

## E6. CypherLog shows ERV's equipment

**Today.** PLAN lists "equipment (including gym gear)" as CypherLog's, and has an ERV workout link to "the CypherLog
squat rack". CypherLog has `link-targets` for its own companies and projects, for FiatLife to pick from.

**Need.** Sam decided on 24 Dec 2026 that training gear is added and kept in ERV, and that CypherLog can show it. Most of
it (parallettes, rings, bands) has no reason to be in a home app, but the coach needs all of it.

**Proposal.**
- PLAN: training equipment belongs to ERV, and the rack example turns around. CypherLog keeps home equipment.
- ERV answers `link-targets?type=equipment` in the same form CypherLog's route has.
- CypherLog lists that gear in its equipment area as cards from ERV, read-only, with a link to open each in ERV. It
  stores no copy.
- CypherLog lets a warranty (`covers`) or a maintenance task link to an `erv:equipment` item.

**Other option.** Copy the gear into CypherLog. Then two apps hold it and one of them goes out of date.

**Gaps in the contract that are still open, from N9:** PLAN writes the change feed as `/api/v1/changes` while it is built per household; cards name the
group `household` in the Rust apps and `archive` in TimeStamp; there is no conformance test. None blocks ERV. `link-targets` and asking another app
are both built since N9 was written.

## E7. Let an app leave out parts of a record depending on who asks

**Today.** An app can add to a record's answer (`read_extras`), but isn't told who is asking, and a caller doesn't say whether it came with a browser
cookie or a phone's token.

**Need.** Two of ERV's rules depend on it: body photos never reach the web app, and a shared workout keeps its route from other
members unless the owner included it. This has to hold in every answer, the change feed included.

**Proposal.** Pass the caller to that hook, as `list_filter_for` already does for filters, and add to the caller whether it came by cookie. The old form stays as
the default, so other apps don't change.

**Other option.** Let the web app hide them. The server would still send them.

## E8. Replace a damaged file when it is uploaded again

**Today.** An upload whose file already exists on disk is answered as stored without looking at the file. If the file is gone, it is
written again. If it is there but damaged (a bad disk, a half copied restore), it stays damaged, whatever is uploaded.

**Need.** `/sync/held` notices the damage and says "not held", so the phone keeps its own copy and nothing is lost. But sending it again
doesn't mend the server's copy, and the web app can't open that route.

**Proposal.** When the file exists, compare it with the upload, and put the upload in its place if they differ. The name is the hash of
the content, so the upload is right by definition.

**Other option.** Mend it by hand: `erv check` names the workout, the damaged file is deleted, and the phone sends it again.

## E9. Build only the feed records that are sent

**Today.** For a page of 200 changes, the crate reads and builds up to 201 records of **each** type, then sorts them and keeps 200.

**Need.** ERV has 32 types, and its workouts carry previews. On ten made-up years a feed page takes about 130 ms, where a list of 200
workouts takes about 50. It works, but a phone's first sync asks for every page.

**Proposal.** Find the 200 changes first, from their numbers alone, and build only those. The answer is the same.

**Other option.** Leave it: a first sync of ten years is about 25 pages.

---

## Findings in today's code

Seen while reading for this spec. Nothing was changed. The new design avoids 1 to 6.

1. **Heart rate of a workout in progress is only in memory.** If Android closes ERV during a workout, the workout itself comes back but the heart rate up to then is
   gone (`hr/HeartRateBleViewModel.kt`). GPS points are written to a file as they arrive.
2. **A workout deleted on the phone may come back.** Day logs have no deletion markers for lifts and cardio, and merging keeps everything either
   side has (`nostr/LibraryStateMerge.kt`, `mergeWeightDay`, `mergeSessionsByIdLoggedAt`). If a relay still has the old day, the workout returns.
3. **A relay copy can replace the phone's fuller one.** The same merge takes the relay's cardio session or lift when its time is later, and that copy has no GPS
   points or heart rate samples. It needs the two times to differ, which is rare.
4. **The whole workout's heart rate is stored once per part.** A composed workout with six logged parts keeps six copies.
5. **Every change rewrites the whole history.** Each area is one JSON value in one file, so saving a set gets slower as the history grows.
6. **Unpublished web drafts live in one browser at one address,** and logging out deletes them.
7. **The Start9 build doesn't refresh the web packages,** which is what broke Sam's build. In M7's bar.
8. **The GitHub release notes print a wrong line as the signing certificate.** The certificate itself is fine.
