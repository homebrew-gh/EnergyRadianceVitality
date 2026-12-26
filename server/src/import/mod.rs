//! The importer (SCHEMA §8): the phone's export, and the relay export if there is one, into this
//! server's records. It reads those two files alone, checks all of them, then writes all of it in
//! one transaction or nothing.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex};

use rusqlite::{params, Connection, OptionalExtension, Transaction};
use serde_json::{json, Map, Value};

use homebrew_server::accounts::{household_tx, Household};
use homebrew_server::auth::Caller;
use homebrew_server::cli::AppCommand;
use homebrew_server::records::{import_rows, Created, ImportRow};
use homebrew_server::util::new_id;
use homebrew_server::{ApiError, ApiResult, State};

pub mod map;
pub mod phone;
pub mod relay;
pub mod routes;
pub mod settle;
pub mod summary;
pub mod walk;
pub mod zip;

use phone::{Item, Phone};
use relay::Relay;
use settle::{Fate, Plan, Prior};

pub use routes::register;

const IMPORTER: &str = "erv";
/// What becomes no record is kept in the database up to here, and as a file beyond.
const KEEP_IN_ROW: usize = 1024 * 1024;

/// Test switch: a number in the count check made wrong, to see that the run is refused.
#[cfg(feature = "drills")]
pub static MISCOUNT: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Why the write transaction ended without a commit.
enum Stop {
    /// A dry run, or counts that don't add up: the report, and nothing kept.
    Report(Value),
    Api(ApiError),
}
impl From<ApiError> for Stop {
    fn from(e: ApiError) -> Self {
        Stop::Api(e)
    }
}
impl From<rusqlite::Error> for Stop {
    fn from(e: rusqlite::Error) -> Self {
        Stop::Api(e.into())
    }
}
impl From<homebrew_server::db::DbError> for Stop {
    fn from(e: homebrew_server::db::DbError) -> Self {
        Stop::Api(e.into())
    }
}

#[derive(Clone, Default)]
pub struct Options {
    pub dry: bool,
    /// Import a file that says it is incomplete: `phone`, `relay`.
    pub accept_incomplete: Vec<String>,
}

struct Job {
    id: String,
    caller: Caller,
    slug: String,
    opts: Options,
    started: String,
    dir: PathBuf,
}

/// One run at a time per person: whose, and which run.
static RUNNING: LazyLock<Mutex<HashMap<String, String>>> = LazyLock::new(Default::default);
struct Turn(String);
impl Turn {
    fn take(user: &str, run: &str) -> ApiResult<Turn> {
        let mut r = RUNNING.lock().unwrap_or_else(|p| p.into_inner());
        if r.contains_key(user) {
            return Err(ApiError::Conflict);
        }
        r.insert(user.to_string(), run.to_string());
        Ok(Turn(user.to_string()))
    }
}
impl Drop for Turn {
    fn drop(&mut self) {
        RUNNING.lock().unwrap_or_else(|p| p.into_inner()).remove(&self.0);
    }
}

/// The household of a person who may import into it. Anyone else gets the answer for a missing one.
fn allowed(tx: &Transaction<'_>, caller: &Caller, slug: &str) -> ApiResult<Household> {
    let h = household_tx(tx, caller, slug)?;
    if !h.role.writes() || !caller.is_person() {
        return Err(ApiError::NotFound);
    }
    Ok(h)
}

/// Import as `caller`. The report says what happened; its `status` is `refused` when nothing was
/// written because something in the files has to be decided or fixed first.
pub async fn run(s: &State, caller: &Caller, slug: &str, phone: &Path, relay: Option<&Path>, opts: Options) -> ApiResult<Value> {
    let id = new_id();
    let turn = Turn::take(&caller.user_id, &id)?;
    let (c, sl) = (caller.clone(), slug.to_string());
    let (household_id, keys) = s
        .db
        .read(move |tx| -> ApiResult<(String, Vec<String>)> {
            let h = allowed(tx, &c, &sl)?;
            let mut st = tx.prepare("SELECT pubkey FROM user_nostr_keys WHERE user_id = ?1")?;
            let keys = st.query_map([&c.user_id], |r| r.get(0))?.collect::<Result<_, _>>()?;
            Ok((h.id, keys))
        })
        .await?;
    let data = s.data.as_ref().ok_or_else(|| ApiError::internal("no data folder"))?;
    let dir = data.staging().join(format!("import-{id}"));
    std::fs::create_dir(&dir).map_err(ApiError::internal)?;
    let job = Arc::new(Job { id, caller: caller.clone(), slug: slug.into(), opts, started: s.now(), dir });

    let (a, b, d) = (phone.to_path_buf(), relay.map(Path::to_path_buf), job.dir.clone());
    let read = tokio::task::spawn_blocking(move || -> Result<_, zip::Refused> { Ok((phone::read(&a, &d)?, b.map(|b| relay::read(&b, &d)).transpose()?)) }).await;
    let done = match read.map_err(ApiError::internal).and_then(|r| r.map_err(ApiError::BadRequest)) {
        Ok((p, r)) => checked(s, &job, &household_id, &keys, Arc::new(p), r.map(Arc::new)).await,
        Err(e) => Err(e),
    };
    // Whatever happened, this run's folder goes, and any file that never got its row.
    drop(turn);
    cleanup(s);
    done
}

async fn checked(s: &State, job: &Arc<Job>, household_id: &str, keys: &[String], p: Arc<Phone>, r: Option<Arc<Relay>>) -> ApiResult<Value> {
    let theirs = |k: &Option<String>| k.as_ref().is_none_or(|k| keys.contains(k));
    if !theirs(&p.pubkey) || !r.as_ref().is_none_or(|r| theirs(&r.from.pubkey)) {
        return Err(ApiError::BadRequest("this export belongs to a different Nostr key"));
    }
    let accepted = |k: &str| job.opts.accept_incomplete.iter().any(|a| a == k);
    let short = (!p.complete && !accepted("phone")) || r.as_ref().is_some_and(|r| !r.from.complete && !accepted("relay"));
    if !short {
        let (j, p2, r2) = (job.clone(), p.clone(), r.clone());
        let store = s.data.as_ref().ok_or_else(|| ApiError::internal("no data folder"))?.files();
        tokio::task::spawn_blocking(move || place(&j, &store, &p2, r2.as_deref())).await.map_err(ApiError::internal)??;
    }
    let (st, j, p2, r2) = (s.clone(), job.clone(), p.clone(), r.clone());
    let done = if short {
        let mut rep = heading(s, job, &p, r.as_deref(), "refused");
        rep["why"] = json!("incomplete");
        Err(Stop::Report(rep))
    } else {
        s.db.write(move |tx| -> Result<Value, Stop> { write(tx, &st, &j, &p2, r2.as_deref()) }).await
    };
    match done {
        Ok(v) => Ok(v),
        Err(Stop::Api(e)) => Err(e),
        Err(Stop::Report(v)) => {
            let (st, j, h, rep) = (s.clone(), job.clone(), household_id.to_string(), v.clone());
            s.db.write(move |tx| -> ApiResult<()> { Ok(save_run(tx, &st, &j, &h, &p, r.as_deref(), &rep)?) }).await?;
            Ok(v)
        }
    }
}

fn save_run(tx: &Transaction<'_>, s: &State, job: &Job, household_id: &str, p: &Phone, r: Option<&Relay>, report: &Value) -> rusqlite::Result<()> {
    tx.execute(
        "INSERT INTO import_runs (id, household_id, user_id, started_utc, finished_utc, dry_run, status, phone_sha256, relay_sha256, phone_complete, relay_complete, report_json)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
         ON CONFLICT(id) DO UPDATE SET finished_utc = excluded.finished_utc, status = excluded.status, report_json = excluded.report_json",
        params![
            job.id, household_id, job.caller.user_id, job.started, s.now(), job.opts.dry, report["status"].as_str(), p.sha256, r.map(|r| &r.from.sha256), p.complete,
            r.map(|r| r.from.complete), report.to_string()
        ],
    )?;
    Ok(())
}

fn heading(s: &State, job: &Job, p: &Phone, r: Option<&Relay>, status: &str) -> Value {
    let file = |f: &Phone| json!({"sha256": f.sha256, "exported_at": f.exported_at, "complete": f.complete, "problems": f.manifest["problems"], "key_known": f.pubkey.is_some()});
    json!({
        "run_id": job.id, "status": status, "dry_run": job.opts.dry, "started_utc": job.started, "finished_utc": s.now(),
        "phone": file(p), "relay": r.map(|r| file(&r.from)),
    })
}

/// The body `import_rows` takes for an item.
fn body(rt: &homebrew_server::records::RecordType, i: &Item) -> Map<String, Value> {
    let mut b = map::row(rt, &i.entry);
    let mut own = Map::new();
    // Old ids the server can't hold: the reference follows the record's new id.
    for (k, v) in b.iter_mut().filter(|(k, _)| k.ends_with("_id")) {
        if let Some(id) = v.as_str().map(str::to_string) {
            let usable = phone::usable_id(&id);
            if usable != id {
                own.insert(k.clone(), json!(id));
                *v = json!(usable);
            }
        }
    }
    if let Some(l) = &i.link {
        for (from, to) in [("sessionId", "run_id"), ("segmentId", "run_segment_id"), ("itemId", "run_item_id")] {
            if let Some(v) = l.get(from).and_then(Value::as_str) {
                b.insert(to.into(), json!(phone::usable_id(v)));
            }
        }
    }
    if let Some(l) = i.entry.get("unifiedLink") {
        for (from, to) in [("sessionId", "unified_session_id"), ("blockId", "unified_block_id")] {
            if let Some(v) = l[from].as_str() {
                b.insert(to.into(), json!(phone::usable_id(v)));
            }
        }
    }
    if !own.is_empty() {
        b.entry(map::IMPORTED).or_insert_with(|| json!({}))["ids"] = Value::Object(own);
    }
    if !i.files.is_empty() {
        // The same picture added twice to a day is held once, and its other name kept.
        let first = |f: &phone::Detail| i.files.iter().find(|g| g.role == f.role && g.content_sha256.is_some() && g.content_sha256 == f.content_sha256).is_none_or(|g| std::ptr::eq(g, f));
        let again: Vec<Value> = i.files.iter().filter(|f| !first(f)).map(|f| json!({"app_id": f.app_id, "added_utc": f.added.and_then(map::time_of), "content_sha256": f.content_sha256})).collect();
        if !again.is_empty() {
            b.entry(map::IMPORTED).or_insert_with(|| json!({}))["same_photos"] = json!(again);
        }
        let files = i.files.iter().filter(|f| first(f)).map(|f| {
            let added = f.added.and_then(map::time_of);
            match &f.sha256 {
                None => json!({"role": f.role, "status": "missing", "app_id": f.app_id, "added_utc": added}),
                Some(sha) => json!({"role": f.role, "sha256": sha, "content_sha256": f.content_sha256, "app_id": f.app_id, "added_utc": added}),
            }
        });
        b.insert("files".into(), files.collect());
    }
    b.insert("visibility".into(), json!("private"));
    b
}

fn import_row(s: &State, i: &Item, fallback: &str) -> ApiResult<ImportRow> {
    let rt = s.app.record(i.rtype).ok_or_else(|| ApiError::internal("record type"))?;
    let at = |t: Option<i64>| t.and_then(map::time_of);
    let created = at(i.created).or_else(|| at(i.seen)).unwrap_or_else(|| fallback.to_string());
    let updated = at(i.modified).or_else(|| at(i.seen)).filter(|u| *u >= created).unwrap_or_else(|| created.clone());
    Ok(ImportRow { rtype: i.rtype.into(), id: new_id(), external_id: format!("client:{}", i.app_id), created_utc: created, updated_utc: updated, body: body(rt, i) })
}

/// Write `items`, or as many of them as the server accepts. An answer for each: its record's id, or
/// why not.
fn write_items(tx: &Transaction<'_>, s: &State, job: &Job, items: &[&Item]) -> Result<Vec<Result<String, String>>, Stop> {
    if items.is_empty() {
        return Ok(vec![]);
    }
    tx.execute_batch("SAVEPOINT items")?;
    let rows = items.iter().map(|i| import_row(s, i, &job.started)).collect::<ApiResult<Vec<_>>>()?;
    match import_rows(tx, s, IMPORTER, &job.caller, &job.slug, rows) {
        Ok(made) => {
            tx.execute_batch("RELEASE items")?;
            Ok(made.into_iter().map(|c| match c { Created::New(r) | Created::Existing(r) => Ok(r.id) }).collect())
        }
        // One of them isn't acceptable: halve until it is found.
        Err(e @ (ApiError::Validation(_) | ApiError::Conflict | ApiError::TooLarge)) => {
            tx.execute_batch("ROLLBACK TO items; RELEASE items")?;
            if items.len() == 1 {
                return Ok(vec![Err(e.to_string())]);
            }
            let (a, b) = items.split_at(items.len() / 2);
            let mut out = write_items(tx, s, job, a)?;
            out.extend(write_items(tx, s, job, b)?);
            Ok(out)
        }
        Err(e) => Err(e.into()),
    }
}

fn write(tx: &Transaction<'_>, s: &State, job: &Job, p: &Phone, r: Option<&Relay>) -> Result<Value, Stop> {
    let h = allowed(tx, &job.caller, &job.slug)?;
    let user = &job.caller.user_id;
    let mut prior: HashMap<(String, String, String), Prior> = HashMap::new();
    {
        let mut st = tx.prepare("SELECT source, record_type, app_id, entry_sha256, outcome, why FROM import_items WHERE household_id = ?1 AND user_id = ?2")?;
        let mut rows = st.query(params![h.id, user])?;
        while let Some(r) = rows.next()? {
            prior.insert((r.get(0)?, r.get(1)?, r.get(2)?), Prior { hash: r.get(3)?, outcome: r.get(4)?, why: r.get(5)? });
        }
    }
    // What the server has, or has deleted, however it came here.
    let mut there: HashMap<(String, String), &'static str> = HashMap::new();
    let mut gone: HashMap<(String, String), (bool, i64)> = HashMap::new();
    {
        let mut st = tx.prepare("SELECT record_type, app_id, source = 'server', deleted_utc FROM deleted_app_ids WHERE household_id = ?1 AND user_id = ?2")?;
        let mut rows = st.query(params![h.id, user])?;
        while let Some(r) = rows.next()? {
            gone.insert((r.get(0)?, r.get(1)?), (r.get(2)?, map::epoch_of(&r.get::<_, String>(3)?).unwrap_or(i64::MAX)));
        }
        for rt in &s.app.records {
            // The live one last, where there are both.
            let mut st = tx.prepare(&format!(
                "SELECT external_id, deleted_utc IS NULL FROM {} WHERE household_id = ?1 AND creator_user_id = ?2 AND external_id LIKE 'client:%' ORDER BY deleted_utc IS NULL",
                rt.table
            ))?;
            let mut rows = st.query(params![h.id, user])?;
            while let Some(r) = rows.next()? {
                there.insert((rt.name.into(), r.get::<_, String>(0)?[7..].into()), if r.get(1)? { "already_present" } else { "deleted" });
            }
        }
    }
    let here = |i: &Item| {
        let key = (i.rtype.to_string(), i.app_id.clone());
        // Deleted here, it stays deleted. A marker from an export counts only until the entry's next change.
        let by_marker = || gone.get(&key).filter(|(server, at)| *server || *at >= settle::changed_at(i).unwrap_or(0)).map(|_| "deleted");
        there.get(&key).copied().or_else(by_marker)
    };
    let mut plan = settle::settle(p, r, &prior, &here);

    // Composed workouts, from the parts that will be written.
    let names: HashMap<String, String> =
        p.items.iter().filter(|i| i.rtype == "workout").filter_map(|i| Some((i.entry.get("id")?.as_str()?.to_string(), i.entry.get("name")?.as_str()?.to_string()))).collect();
    let copies: Vec<_> = p.run_heart_rates.iter().chain(r.into_iter().flat_map(|r| &r.from.run_heart_rates)).collect();
    let runs: Vec<Item> = settle::runs(&mut plan, &copies, &names).into_iter().filter(|i| here(i).is_none()).collect();

    // Their recordings and photos are in the file store already (see `place`); these are their rows.
    let wanted: HashSet<&str> = plan.writes.iter().map(|w| &w.item).chain(&runs).flat_map(|i| &i.files).filter_map(|f| f.sha256.as_deref()).collect();
    let store = s.data.as_ref().ok_or_else(|| ApiError::internal("no data folder"))?.files();
    for sha in &wanted {
        let bytes = std::fs::read(blob(&store, sha)).map_err(|_| ApiError::internal("a recording is gone"))?;
        let (kept, ..) = homebrew_server::files::store(s, tx, &bytes)?;
        if kept != **sha {
            return Err(ApiError::internal("a recording changed").into());
        }
    }

    let items: Vec<&Item> = plan.writes.iter().map(|w| &w.item).chain(&runs).collect();
    let made = write_items(tx, s, job, &items)?;
    let mut targets: HashMap<usize, String> = HashMap::new();
    let mut run_ids = vec![];
    let mut wrong = vec![];
    for (n, done) in made.into_iter().enumerate() {
        match (plan.writes.get(n), done) {
            (Some(w), Ok(id)) => {
                targets.insert(w.fate, id);
            }
            (Some(w), Err(why)) => {
                let f = &mut plan.fates[w.fate];
                f.outcome = "held_back";
                f.why = Some(why);
                f.kept = Some(json!({"entry": w.item.entry, "link": w.item.link, "files": w.item.files.len()}));
            }
            (None, Ok(id)) => run_ids.push(id),
            (None, Err(why)) => wrong.push(format!("composed workout {}: {why}", n + 1 - plan.writes.len())),
        }
    }

    preferences(tx, s, &h, user, p, r)?;
    let drafts = drafts(tx, s, job, &h, r, &prior, &mut plan)?;
    save_run(tx, s, job, &h.id, p, r, &json!({"status": "ok"}))?;
    for (t, id, at) in &plan.gone {
        let from = if p.deleted.contains_key(&(*t, id.clone())) { "phone_export" } else { "relay_export" };
        let at = map::time_of(*at).unwrap_or_else(|| job.started.clone());
        tx.prepare_cached("INSERT OR IGNORE INTO deleted_app_ids (household_id, user_id, record_type, app_id, deleted_utc, source) VALUES (?1, ?2, ?3, ?4, ?5, ?6)")?
            .execute(params![h.id, user, t, id, at, from])?;
    }
    for (n, f) in plan.fates.iter().enumerate() {
        note(tx, s, job, &h, f, targets.get(&n).or(drafts.get(&n)))?;
    }

    let mut rep = report(s, job, p, r, &plan, runs.len());
    wrong.extend(check(tx, p, r, &plan, &targets, &runs, &run_ids, &mut rep)?);
    if !wrong.is_empty() {
        rep["status"] = json!("refused");
        rep["why"] = json!("counts");
        rep["counts_off"] = json!(wrong);
        return Err(Stop::Report(rep));
    }
    save_run(tx, s, job, &h.id, p, r, &rep)?;
    if job.opts.dry {
        return Err(Stop::Report(rep));
    }
    Ok(rep)
}

/// Remember what happened to an entry, so the next run knows it.
fn note(tx: &Transaction<'_>, s: &State, job: &Job, h: &Household, f: &Fate, target: Option<&String>) -> Result<(), Stop> {
    if matches!(f.outcome, "already_present" | "changed_since_import") {
        return Ok(());
    }
    let text = f.kept.as_ref().map(|k| k.as_str().map_or_else(|| k.to_string(), str::to_string));
    let (row, file) = match text {
        Some(t) if t.len() > KEEP_IN_ROW => {
            let sha = homebrew_server::util::sha256_hex(t.as_bytes());
            journal(job, &HashSet::from([sha.as_str()]))?;
            (None, Some(homebrew_server::files::store(s, tx, t.as_bytes())?.0))
        }
        t => (t, None),
    };
    tx.prepare_cached(
        "INSERT INTO import_items (household_id, user_id, source, record_type, app_id, place, entry_sha256, outcome, why, target_id, kept_json, kept_sha256, other_json, first_run_id)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
         ON CONFLICT(household_id, user_id, source, record_type, app_id) DO UPDATE SET place = excluded.place, entry_sha256 = excluded.entry_sha256, outcome = excluded.outcome,
           why = excluded.why, target_id = excluded.target_id, kept_json = excluded.kept_json, kept_sha256 = excluded.kept_sha256, other_json = excluded.other_json
         WHERE entry_sha256 <> excluded.entry_sha256 OR outcome <> excluded.outcome",
    )?
    .execute(params![h.id, job.caller.user_id, f.source, f.rtype, f.app_id, f.place, f.hash, f.outcome, f.why, target, row, file, f.other.as_ref().map(Value::to_string), job.id])?;
    Ok(())
}

/// Preferences both files hold, the phone's first. What the person already chose here stays.
fn preferences(tx: &Transaction<'_>, s: &State, h: &Household, user: &str, p: &Phone, r: Option<&Relay>) -> Result<(), Stop> {
    let have: Option<(String, i64)> = tx
        .query_row("SELECT prefs_json, version FROM user_preferences WHERE user_id = ?1 AND household_id = ?2", params![user, h.id], |r| Ok((r.get(0)?, r.get(1)?)))
        .optional()?;
    let (text, version) = have.unwrap_or(("{}".into(), 0));
    let mut prefs: Map<String, Value> = serde_json::from_str(&text).unwrap_or_default();
    let before = prefs.len();
    for (k, v) in p.preferences.iter().chain(r.into_iter().flat_map(|r| &r.from.preferences)) {
        prefs.entry(k.clone()).or_insert_with(|| v.clone());
    }
    if prefs.len() == before {
        return Ok(());
    }
    let new = Value::Object(prefs).to_string();
    if new.len() > 256 * 1024 {
        return Err(ApiError::internal("preferences too large").into());
    }
    tx.execute(
        "INSERT INTO user_preferences (user_id, household_id, prefs_json, version, updated_utc) VALUES (?1, ?2, ?3, ?4, ?5)
         ON CONFLICT(user_id, household_id) DO UPDATE SET prefs_json = excluded.prefs_json, version = excluded.version, updated_utc = excluded.updated_utc",
        params![user, h.id, new, version + 1, s.now()],
    )?;
    Ok(())
}

/// The browser's unpublished workouts, as drafts in the workout builder.
fn drafts(tx: &Transaction<'_>, s: &State, job: &Job, h: &Household, r: Option<&Relay>, prior: &HashMap<(String, String, String), Prior>, plan: &mut Plan) -> Result<HashMap<usize, String>, Stop> {
    let mut made = HashMap::new();
    // One per workout: the one saved last.
    let mut newest: BTreeMap<&str, &relay::Draft> = BTreeMap::new();
    for d in r.into_iter().flat_map(|r| &r.drafts) {
        let have = newest.entry(&d.app_id).or_insert(d);
        if d.saved > have.saved {
            *have = d;
        }
    }
    for (n, d) in newest.values().enumerate() {
        let content = Value::Object(d.content.clone()).to_string();
        let hash = homebrew_server::util::sha256_hex(content.as_bytes());
        let was = prior.get(&("relay".into(), "workout_draft".into(), d.app_id.clone()));
        let mut f = Fate {
            source: "relay", rtype: "workout_draft", counted: "workout_drafts".into(), place: format!("workout_drafts {}", n + 1), app_id: d.app_id.clone(), hash,
            outcome: "written", why: None, kept: None, other: None,
        };
        if let Some(w) = was {
            f.outcome = if w.hash == f.hash { "already_present" } else { "changed_since_import" };
            plan.fates.push(f);
            continue;
        }
        let target: Option<(String, i64)> = tx
            .query_row(
                "SELECT id, version FROM workouts WHERE household_id = ?1 AND creator_user_id = ?2 AND external_id = ?3 AND deleted_utc IS NULL",
                params![h.id, job.caller.user_id, format!("client:{}", d.app_id)],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let id = new_id();
        let at = d.saved.and_then(map::time_of).unwrap_or_else(|| s.now());
        let done = tx.execute(
            "INSERT INTO drafts (id, user_id, household_id, record_type, target_id, base_version, content_json, drafted_by, note, created_utc, updated_utc)
             VALUES (?1, ?2, ?3, 'workout', ?4, ?5, ?6, 'importer:erv', ?7, ?8, ?8)",
            params![id, job.caller.user_id, h.id, target.as_ref().map(|t| &t.0), target.as_ref().map(|t| t.1), content, "From the web app's unpublished workouts", at],
        );
        match done {
            Ok(_) => {
                made.insert(plan.fates.len(), id);
            }
            Err(rusqlite::Error::SqliteFailure(e, _)) if e.code == rusqlite::ErrorCode::ConstraintViolation => {
                f.outcome = "held_back";
                f.why = Some("this workout already has a draft".into());
                f.kept = Some(Value::Object(d.content.clone()));
            }
            Err(e) => return Err(e.into()),
        }
        plan.fates.push(f);
    }
    Ok(made)
}

// ---- The report and its numbers ----

/// A day as the report may show it: whatever else stood there is content.
fn a_day(d: &str) -> Option<&str> {
    homebrew_server::clock::parse_utc(&format!("{d}T00:00:00Z")).filter(|_| d.len() == 10).map(|_| d)
}

fn report(s: &State, job: &Job, p: &Phone, r: Option<&Relay>, plan: &Plan, runs: usize) -> Value {
    let mut rep = heading(s, job, p, r, "ok");
    let mut by: BTreeMap<&str, BTreeMap<&str, BTreeMap<&str, u64>>> = BTreeMap::new();
    let mut other: BTreeMap<&str, BTreeMap<&str, u64>> = BTreeMap::new();
    let mut rows: BTreeMap<&str, u64> = BTreeMap::new();
    let mut lists: BTreeMap<&str, Vec<Value>> = ["only_on_the_relays", "differences", "changed_since_import", "deleted", "held_back", "unreadable", "unknown_types", "in_progress"].map(|l| (l, vec![])).into();
    for f in &plan.fates {
        if f.counted.is_empty() {
            *other.entry(f.source).or_default().entry(f.outcome).or_default() += 1;
        } else {
            *by.entry(f.source).or_default().entry(&f.counted).or_default().entry(f.outcome).or_default() += 1;
        }
        if f.outcome == "written" && !f.rtype.is_empty() {
            *rows.entry(f.rtype).or_default() += 1;
        }
        let list = match f.outcome {
            "written" if f.why.is_some() => "only_on_the_relays",
            "other_copy_used" => "differences",
            "refused_unknown_type" => "unknown_types",
            "unreadable_kept" => "unreadable",
            o @ ("changed_since_import" | "deleted" | "held_back" | "in_progress") => o,
            _ => continue,
        };
        // Which entry, never what it says.
        let mut e = json!({"source": f.source, "place": f.place});
        if let Some(w) = &f.why {
            e["why"] = json!(w);
        }
        lists.entry(list).or_default().push(e);
    }
    rows.insert("workout_run", runs as u64);
    let types: Map<String, Value> = by
        .get("phone")
        .into_iter()
        .flatten()
        .map(|(t, o)| {
            let days = p.days.get(*t);
            (t.to_string(), json!({"in_export": p.counts.get(*t), "outcomes": o, "first_day": days.and_then(|d| a_day(&d.0)), "last_day": days.and_then(|d| a_day(&d.1))}))
        })
        .collect();
    let relay_types: Map<String, Value> =
        by.get("relay").into_iter().flatten().map(|(t, o)| (t.to_string(), json!({"in_export": o.values().sum::<u64>(), "outcomes": o}))).collect();
    // Files no entry names: listed, and left where they are.
    let used: HashSet<&str> = p.items.iter().flat_map(|i| &i.files).filter_map(|f| f.sha256.as_deref()).collect();
    let items = p.manifest["photos"]["items"].as_array();
    let loose: Vec<Value> = items
        .into_iter()
        .flatten()
        .enumerate()
        .filter(|(_, i)| i["sha256"].as_str().is_some_and(|s| !used.contains(s)))
        .map(|(n, _)| json!({"source": "phone", "place": format!("photos {}", n + 1), "why": "in no log"}))
        .collect();
    let mut same = 0;
    let mut pictures = vec![];
    for (n, (sha, _)) in r.into_iter().flat_map(|r| &r.files).enumerate() {
        if used.contains(sha.as_str()) {
            same += 1;
        } else {
            pictures.push(json!({"source": "relay", "place": format!("files {}", n + 1), "why": "a file no entry holds"}));
        }
    }
    rep["types"] = Value::Object(types);
    rep["relay_types"] = Value::Object(relay_types);
    rep["other"] = json!(other);
    rep["rows"] = json!(rows);
    rep["preferences"] = json!(p.preferences.len());
    rep["lists"] = json!(lists);
    rep["files_left_out"] = json!({"held_back": loose.into_iter().chain(pictures).collect::<Vec<_>>(), "relay_files_already_here": same});
    rep
}

/// SCHEMA §8.6, inside the transaction. Returns what is off.
#[allow(clippy::too_many_arguments)]
fn check(tx: &Transaction<'_>, p: &Phone, r: Option<&Relay>, plan: &Plan, targets: &HashMap<usize, String>, runs: &[Item], run_ids: &[String], rep: &mut Value) -> Result<Vec<String>, Stop> {
    let mut wrong = vec![];
    // Every entry of the export has one outcome, and the export's own count agrees.
    for (name, said) in p.manifest["counts"].as_object().into_iter().flatten() {
        // One setting, and a list of the app's own files.
        if ["saved_sensors", "blossom_files_listed"].contains(&name.as_str()) {
            continue;
        }
        let n = &p.counts.get(name).copied().unwrap_or(0);
        let not_records = name.ends_with("_in_progress") && !name.starts_with("fast") || name.ends_with("_markers") || ["body_photos", "body_weights"].contains(&name.as_str());
        if let (Some((a, b)), Some(first)) = (p.days.get(name), said["first_day"].as_str()) {
            if (a.as_str(), Some(b.as_str())) != (first, said["last_day"].as_str()) {
                wrong.push(format!("{name}: the first or last day differs"));
            }
        }
        let got: u64 = plan.fates.iter().filter(|f| f.source == "phone" && f.counted == *name).count() as u64;
        if said["count"].as_u64() != Some(*n) || (!not_records && got != *n) {
            wrong.push(format!("{name}: {} in the export, {n} read, {got} settled", said["count"]));
        }
    }
    if let Some(r) = r {
        let got = plan.fates.iter().filter(|f| f.source == "relay" && f.rtype != "workout_draft" && !f.rtype.is_empty()).count();
        if got != r.from.items.len() {
            wrong.push(format!("relay entries: {} read, {got} settled", r.from.items.len()));
        }
    }

    // What the database now holds of the phone's entries, against what the export says.
    let ours: HashSet<(&str, &str)> = p.items.iter().map(|i| (i.rtype, i.app_id.as_str())).collect();
    let mut held: BTreeMap<String, (u64, u64)> = BTreeMap::new();
    let mut photos: HashSet<String> = HashSet::new();
    let mut st = tx.prepare("SELECT role, item_count, app_id, content_sha256 FROM record_files WHERE record_id = ?1 AND status = 'stored'")?;
    let mut add = |key: &str, id: &String| -> rusqlite::Result<()> {
        let mut rows = st.query([id])?;
        while let Some(r) = rows.next()? {
            let role: String = r.get(0)?;
            if role == "photo" {
                photos.insert(r.get::<_, Option<String>>(2)?.unwrap_or_default());
            }
            let e = held.entry(format!("{key}{role}")).or_default();
            e.0 += 1;
            e.1 += r.get::<_, Option<u64>>(1)?.unwrap_or(0);
        }
        Ok(())
    };
    for (n, id) in targets {
        if plan.fates.get(*n).is_some_and(|f| ours.contains(&(f.rtype, f.app_id.as_str()))) {
            add("", id)?;
        }
    }
    for id in run_ids {
        add("run_", id)?;
    }
    #[cfg(feature = "drills")]
    if MISCOUNT.load(std::sync::atomic::Ordering::SeqCst) {
        held.entry("gps".into()).or_default().1 += 1;
    }
    let written: HashSet<(&str, &str)> = plan.fates.iter().enumerate().filter(|(n, _)| targets.contains_key(n)).map(|(_, f)| (f.rtype, f.app_id.as_str())).collect();
    for i in p.items.iter().filter(|i| written.contains(&(i.rtype, i.app_id.as_str()))) {
        let stored: HashSet<_> = i.files.iter().filter(|f| f.app_id.as_ref().is_some_and(|id| photos.contains(id))).map(|f| &f.content_sha256).collect();
        photos.extend(i.files.iter().filter(|f| f.role == "photo" && f.sha256.is_some() && stored.contains(&f.content_sha256)).filter_map(|f| f.app_id.clone()));
    }
    let mut elsewhere: BTreeMap<&str, (u64, u64)> = BTreeMap::new();
    let mut other_photos: HashSet<&str> = HashSet::new();
    for i in p.items.iter().filter(|i| !written.contains(&(i.rtype, i.app_id.as_str()))) {
        for f in i.files.iter().filter(|f| f.sha256.is_some()) {
            other_photos.extend(f.app_id.as_deref().filter(|id| !photos.contains(*id)));
            let e = elsewhere.entry(f.role).or_default();
            e.0 += 1;
            e.1 += f.count as u64;
        }
    }
    let m = &p.manifest;
    let empty = p.items.iter().flat_map(|i| &i.files).filter(|f| f.role == "gps" && f.count == 0).count() as u64;
    let exported: HashSet<&str> = m["photos"]["items"].as_array().into_iter().flatten().filter(|i| i["in_a_log"] == true).filter_map(|i| i["photo_id"].as_str()).collect();
    let says = |a: &str, b: &str| m[a][b].as_u64().unwrap_or(0);
    let get = |k: &str| held.get(k).copied().unwrap_or_default();
    let mut totals = Map::new();
    for (name, role, want) in [
        ("gps", "gps", (says("gps", "tracks") + empty, says("gps", "points"))),
        ("heart_rate", "heart_rate", (says("heart_rate", "records_with_samples"), says("heart_rate", "samples"))),
        ("photos", "photo", (exported.len() as u64, 0)),
    ] {
        let (now, not) = match role {
            // A photo is one, however many days show it.
            "photo" => ((photos.len() as u64, 0), (other_photos.len() as u64, 0)),
            _ => (get(role), elsewhere.get(role).copied().unwrap_or_default()),
        };
        totals.insert(name.into(), json!({"in_export": want.0, "points_in_export": want.1, "stored": now.0, "points_stored": now.1, "in_entries_not_written": not.0}));
        if (now.0 + not.0, now.1 + not.1) != want {
            wrong.push(format!("{name}: {want:?} in the export, {now:?} stored, {not:?} in entries that weren't written"));
        }
    }
    let copies = says("heart_rate", "whole_workout_copies");
    let run = get("run_heart_rate");
    totals.insert("whole_workout_heart_rate".into(), json!({"copies_in_export": copies, "stored": run.0, "points_stored": run.1, "shared_recording": plan.shared_copies}));
    let meant = runs.iter().flat_map(|r| &r.files).fold((0, 0), |a, f| (a.0 + 1, a.1 + f.count as u64));
    if run != meant {
        wrong.push(format!("whole workout heart rate: {meant:?} to store, {run:?} stored"));
    }
    if says("heart_rate", "whole_workout_samples") != p.run_heart_rates.iter().map(|h| h.file.count as u64).sum::<u64>() {
        wrong.push("whole workout heart rate: the samples differ".into());
    }
    if p.run_heart_rates.len() as u64 != copies {
        wrong.push(format!("whole workout heart rate: {copies} copies in the export, {} read", p.run_heart_rates.len()));
    }
    rep["totals"] = Value::Object(totals);
    Ok(wrong)
}

// ---- Files on disk ----

fn blob(files: &Path, sha: &str) -> PathBuf {
    files.join(&sha[..2]).join(&sha[2..4]).join(sha)
}

/// Move this run's recordings and photos into the file store, several at a time. No transaction
/// covers files, so their names are in the run's journal first: `cleanup` removes any whose row never
/// came. This is the slow part (each file is flushed to disk), and nothing else waits for it.
fn place(job: &Job, files: &Path, p: &Phone, r: Option<&Relay>) -> ApiResult<()> {
    let from = |x: &Phone| -> Vec<String> { x.items.iter().flat_map(|i| &i.files).chain(x.run_heart_rates.iter().map(|h| &h.file)).filter_map(|f| f.sha256.clone()).collect() };
    let all: HashSet<String> = from(p).into_iter().chain(r.map(|r| from(&r.from)).unwrap_or_default()).collect();
    let new: Vec<&String> = all.iter().filter(|sha| !blob(files, sha).exists()).collect();
    journal(job, &new.iter().map(|s| s.as_str()).collect())?;
    const AT_ONCE: usize = 8;
    let each = |items: Vec<&Path>, f: &(dyn Fn(&Path) -> std::io::Result<()> + Sync)| -> ApiResult<()> {
        std::thread::scope(|t| {
            let hands: Vec<_> = (0..AT_ONCE).map(|n| (n, &items)).map(|(n, items)| t.spawn(move || items.iter().skip(n).step_by(AT_ONCE).try_for_each(|i| f(i)))).collect();
            hands.into_iter().try_for_each(|h| h.join().map_err(|_| ApiError::internal("a thread died"))?.map_err(ApiError::internal))
        })
    };
    let staged: Vec<PathBuf> = new.iter().map(|sha| phone::detail_path(&job.dir, sha)).collect();
    each(staged.iter().map(PathBuf::as_path).collect(), &|from| {
        std::fs::File::open(from)?.sync_all()?;
        let sha = from.file_name().and_then(|n| n.to_str()).and_then(|n| n.strip_prefix("detail-")).unwrap_or_default();
        let to = blob(files, sha);
        std::fs::create_dir_all(to.parent().unwrap_or(files))?;
        std::fs::rename(from, to)
    })?;
    // The folders last, each once.
    let folders: HashSet<PathBuf> = new.iter().flat_map(|sha| [files.join(&sha[..2]).join(&sha[2..4]), files.join(&sha[..2]), files.to_path_buf()]).collect();
    each(folders.iter().map(PathBuf::as_path).collect(), &homebrew_server::data::fsync_dir)
}

/// Note which files this run is about to store, so they can be found if it dies.
fn journal(job: &Job, shas: &HashSet<&str>) -> ApiResult<()> {
    use std::io::Write;
    if shas.is_empty() {
        return Ok(());
    }
    let mut f = std::fs::OpenOptions::new().create(true).append(true).open(job.dir.join("journal")).map_err(ApiError::internal)?;
    let mut text = shas.iter().copied().collect::<Vec<_>>().join("\n");
    text.push('\n');
    f.write_all(text.as_bytes()).and_then(|()| f.sync_all()).map_err(ApiError::internal)?;
    homebrew_server::data::fsync_dir(&job.dir).map_err(ApiError::internal)?;
    homebrew_server::data::fsync_dir(job.dir.parent().unwrap_or(&job.dir)).map_err(ApiError::internal)
}

/// Remove what an import left on disk: its folder, files it stored whose rows never came, and
/// uploads older than a day. Runs after every import and before the server answers anyone.
pub fn cleanup(s: &State) {
    let Some(data) = &s.data else { return };
    // Holding the database means no import is part way through writing.
    if let Err(e) = s.db.with_conn(|c| sweep(c, &data.staging(), &data.files())) {
        tracing::warn!("import cleanup: {e}");
    }
}

fn sweep(c: &Connection, staging: &Path, files: &Path) -> Result<(), Box<dyn std::error::Error>> {
    let left: Vec<PathBuf> = std::fs::read_dir(staging)?.flatten().map(|f| f.path()).collect();
    let is = |p: &Path, start: &str| p.file_name().and_then(|n| n.to_str()).is_some_and(|n| n.starts_with(start));
    for dir in left.iter().filter(|p| is(p, "import-")) {
        // Another person's run may still be reading.
        if RUNNING.lock().unwrap_or_else(|p| p.into_inner()).values().any(|run| is(dir, &format!("import-{run}"))) {
            continue;
        }
        for sha in std::fs::read_to_string(dir.join("journal")).unwrap_or_default().lines().filter(|l| l.len() == 64 && l.bytes().all(|b| b.is_ascii_hexdigit())) {
            if c.prepare_cached("SELECT 1 FROM files WHERE sha256 = ?1")?.exists([sha])? {
                continue;
            }
            let p = blob(files, sha);
            if p.exists() {
                std::fs::remove_file(&p)?;
                // The two folders above it, when this was all they held.
                let _ = p.parent().map(std::fs::remove_dir).and_then(Result::ok).and_then(|()| p.parent()?.parent()).map(std::fs::remove_dir);
            }
        }
        std::fs::remove_dir_all(dir)?;
    }
    for f in &left {
        // The crate writes these inside a transaction, and none is open now: the server was killed.
        // Or an export nobody imported.
        if is(f, "upload-") || (is(f, "part-") && age(f) >= DAY) {
            std::fs::remove_file(f)?;
        }
    }
    Ok(())
}

const DAY: std::time::Duration = std::time::Duration::from_secs(24 * 3600);

fn age(p: &Path) -> std::time::Duration {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).unwrap_or_default()
}

/// `erv import --data DIR --household SLUG --user NAME --phone FILE [--relay FILE] [--dry-run=yes]
/// [--accept-incomplete phone,relay] [--json]`.
pub fn command() -> AppCommand {
    Arc::new(|s, args| {
        Box::pin(async move {
            let need = |k: &str| args.flag(k).map(str::to_string).ok_or(format!("import needs --{k}"));
            let (slug, user, phone) = (need("household")?, need("user")?, need("phone")?);
            let accept = args.flag("accept-incomplete").unwrap_or("").split(',').filter(|a| !a.is_empty()).map(str::to_string).collect();
            let dry = match args.flag("dry-run") {
                None | Some("no" | "false") => false,
                Some("yes" | "true") => true,
                Some(_) => return Err("--dry-run is yes or no".into()),
            };
            let opts = Options { dry, accept_incomplete: accept };
            cleanup(&s);
            let caller = s.db.with_conn(|c| {
                let id: Option<String> = c.query_row("SELECT id FROM users WHERE username = ?1", [&user], |r| r.get(0)).optional()?;
                id.map_or(Ok(None), |id| homebrew_server::backup::person_caller(c, &id))
            });
            let caller = caller.map_err(|e| e.to_string())?.ok_or("no such user")?;
            let relay = args.flag("relay").map(PathBuf::from);
            let rep = run(&s, &caller, &slug, Path::new(&phone), relay.as_deref(), opts).await.map_err(|e| e.to_string())?;
            if args.has("json") {
                println!("{}", serde_json::to_string_pretty(&rep).unwrap_or_default());
            } else {
                println!("{}", summary::text(&rep));
            }
            if rep["status"] == "ok" { Ok(()) } else { Err("nothing was imported".into()) }
        })
    })
}
