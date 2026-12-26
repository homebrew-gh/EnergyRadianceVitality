//! Reading the relay export (EXPORT_FORMAT part B). Its entries are the phone's own, without
//! recordings, so the phone's reader makes the items; this file checks the events and says which
//! entry came from which.

use std::collections::{BTreeMap, HashMap};
use std::io::Read;
use std::path::Path;

use nostr::{Event, JsonUtil};
use serde::Deserialize;
use serde_json::value::RawValue;
use serde_json::{json, Map, Value};

use super::phone::{list, object, sha_of, take, usable_id, Phone, Reader};
use super::zip::{Refused, Zip};

const BAD: Refused = "the relay export isn't laid out as it should be";
const CHANGED: Refused = "a record isn't what its signed event says";

/// An unpublished workout from the browser.
#[derive(Clone, Debug)]
pub struct Draft {
    pub app_id: String,
    pub content: Map<String, Value>,
    pub saved: Option<i64>,
}

#[derive(Default)]
pub struct Relay {
    /// Items, delete markers, preferences and what became no item, as from a phone.
    pub from: Phone,
    /// Entries emptied or deleted by a signed event, and when. These speak only for relay copies.
    pub gone: HashMap<(&'static str, String), i64>,
    pub drafts: Vec<Draft>,
    /// The media library's files, by hash.
    pub files: Vec<(String, u64)>,
    /// By the export's type names: entries and records, compared with its manifest.
    pub types: BTreeMap<String, u64>,
}

#[derive(Deserialize)]
struct Doc<'a> {
    #[serde(borrow)]
    types: BTreeMap<String, Vec<Rec<'a>>>,
    #[serde(borrow)]
    lists: BTreeMap<String, &'a RawValue>,
    deletions: Vec<Deletion>,
}
#[derive(Deserialize)]
struct Rec<'a> {
    d_tag: String,
    kind: u16,
    event_id: String,
    created_at: i64,
    status: String,
    #[serde(borrow)]
    data: Option<&'a RawValue>,
    plaintext: Option<String>,
    deleted_by: Vec<String>,
}
#[derive(Deserialize)]
struct Deletion {
    event_id: String,
    created_at: i64,
}
#[derive(Deserialize)]
struct Days<'a> {
    items_key: String,
    #[serde(borrow)]
    days: Vec<Day<'a>>,
}
#[derive(Deserialize)]
struct Day<'a> {
    date: String,
    #[serde(borrow)]
    items: Vec<&'a RawValue>,
}
#[derive(Deserialize)]
struct Library<'a> {
    #[serde(borrow)]
    workouts: Vec<Workout<'a>>,
    #[serde(borrow)]
    deleted_workouts: &'a RawValue,
}
#[derive(Deserialize)]
struct Workout<'a> {
    id: String,
    status: String,
    complete: bool,
    #[serde(borrow)]
    workout: &'a RawValue,
    sources: Vec<Source>,
}
#[derive(Deserialize)]
struct Source {
    created_at: i64,
}

fn text(zip: &Zip, name: &str) -> Result<String, Refused> {
    let mut s = String::new();
    zip.read(name)?.read_to_string(&mut s).map_err(|_| BAD)?;
    Ok(s)
}

fn raw(text: String) -> Result<Box<RawValue>, Refused> {
    RawValue::from_string(text).map_err(|_| BAD)
}

/// Where a relay type's entries live on the phone: its store, and what to call each list there.
fn store_of(ty: &str) -> Option<&'static str> {
    Some(match ty {
        "weight/exercises" | "weight/routines" => "erv_weight_training",
        "cardio/routines" => "erv_cardio",
        "stretching/routines" => "erv_stretching",
        "light/list" => "erv_light_therapy",
        "supplements/list" => "erv_supplements",
        "programs/master" | "programs/progress" => "erv_programs",
        "standards/results" | "standards/custom" => "erv_prefs",
        "body_tracker/settings" => "erv_body_tracker",
        _ => return None,
    })
}

/// Read and check a relay export.
pub fn read(path: &Path, dir: &Path) -> Result<Relay, Refused> {
    let zip = Zip::open(path)?;
    let m: Value = serde_json::from_str(&text(&zip, "manifest.json")?).map_err(|_| BAD)?;
    if m["format"] != 1 || m["kind"] != "erv-relay-export" {
        return Err("this isn't a relay export");
    }
    let pubkey = m["pubkey"].as_str().filter(|p| p.len() == 64).ok_or(BAD)?.to_string();

    // Every event is the person's own, and says what it says.
    let mut events: HashMap<String, (u16, String, i64)> = HashMap::new();
    let lines = text(&zip, "raw.jsonl")?;
    for line in lines.lines() {
        let e = Event::from_json(line).ok().filter(|e| e.verify().is_ok()).ok_or(CHANGED)?;
        if e.pubkey.to_hex() != pubkey {
            return Err(CHANGED);
        }
        let d = e.tags.iter().find(|t| t.as_slice().first().is_some_and(|k| k == "d")).and_then(|t| t.as_slice().get(1).cloned()).unwrap_or_default();
        events.insert(e.id.to_hex(), (e.kind.as_u16(), d, e.created_at.as_secs() as i64));
    }
    let doc = text(&zip, "records.json")?;
    let doc: Doc = serde_json::from_str(&doc).map_err(|_| BAD)?;
    let deletions: HashMap<&str, i64> = doc.deletions.iter().map(|d| (d.event_id.as_str(), d.created_at)).collect();
    let signed = |id: &str, kind: u16, d: Option<&str>, at: i64| events.get(id).is_some_and(|e| e.0 == kind && d.is_none_or(|d| e.1 == d) && e.2 == at);
    if !doc.deletions.iter().all(|d| signed(&d.event_id, 5, None, d.created_at)) {
        return Err(CHANGED);
    }

    let mut r = Reader::new(&zip, dir);
    let mut out = Relay::default();
    let mut said: BTreeMap<String, Value> = BTreeMap::new();
    // The person's own entries first: a catalog may hold copies of them.
    let (catalogs, own): (Vec<_>, Vec<_>) = doc.types.iter().partition(|(ty, _)| ty.starts_with("catalog/"));
    for (ty, recs) in own.into_iter().chain(catalogs) {
        let mut c = Counted::default();
        for (i, rec) in recs.iter().enumerate() {
            if rec.kind != 30078 || !signed(&rec.event_id, 30078, Some(&rec.d_tag), rec.created_at) {
                return Err(CHANGED);
            }
            let deleted = match rec.deleted_by.iter().map(|id| deletions.get(id.as_str()).copied().ok_or(CHANGED)).collect::<Result<Vec<_>, _>>()?.into_iter().max() {
                Some(at) => Some(at),
                None if rec.status == "tombstoned" => Some(rec.created_at),
                None => None,
            };
            c.add(rec)?;
            r.seen_at = Some(rec.created_at);
            r.note = None;
            let before = r.out.items.len();
            match (rec.status.as_str(), rec.data) {
                ("live", Some(data)) => record(&mut r, ty, rec, data, &format!("{ty} {}", i + 1))?,
                ("tombstoned", _) => {
                    r.keep(format!("{ty} {}", i + 1), "deleted", None);
                    if let Some(key) = address_of(ty, &rec.d_tag) {
                        out.gone.insert(key, rec.created_at);
                    }
                }
                _ => r.keep(format!("{ty} {}", i + 1), "unreadable_kept", Some(rec.plaintext.as_deref().unwrap_or(""))),
            }
            if let Some(at) = deleted {
                for item in &r.out.items[before..] {
                    out.gone.insert((item.rtype, item.app_id.clone()), at);
                }
            }
        }
        said.insert(ty.clone(), c.json());
    }

    for (ty, store, rtype) in [("weight/day", "erv_weight_training", "weight_workout"), ("cardio/day", "erv_cardio", "cardio_session")] {
        let Some(l) = doc.lists.get(ty) else { continue };
        let l: Days = serde_json::from_str(l.get()).map_err(|_| BAD)?;
        // When each entry's newest copy was signed, and whether a deletion covers all of them.
        let mut newest: HashMap<String, (i64, Option<i64>)> = HashMap::new();
        for rec in doc.types.get(ty).into_iter().flatten().filter(|r| r.status == "live") {
            let covered = rec.deleted_by.iter().filter_map(|id| deletions.get(id.as_str()).copied()).max();
            let ids = rec.data.and_then(object).and_then(|mut o| list(&take(&mut o, &l.items_key)?)).unwrap_or_default();
            for id in ids.iter().filter_map(|e| id_of(e)) {
                let e = newest.entry(id).or_insert((rec.created_at, covered));
                *e = (e.0.max(rec.created_at), if e.1.is_none() || covered.is_none() { None } else { e.1.max(covered) });
            }
        }
        let mut n = 0;
        for day in &l.days {
            for item in &day.items {
                n += 1;
                let id = id_of(item);
                let known = id.as_ref().and_then(|id| newest.get(id));
                r.seen_at = known.map(|k| k.0);
                if let (Some(id), Some((_, Some(at)))) = (&id, known) {
                    out.gone.insert((rtype, usable_id(id)), *at);
                }
                let one = raw(format!(r#"{{"date":{},"{}":[{}]}}"#, json!(day.date), l.items_key, item.get()))?;
                r.day_log(store, "logs", &one)?;
            }
        }
        if let Some(c) = said.get_mut(ty) {
            c["items"] = json!(n);
        }
    }
    if let Some(l) = doc.lists.get("workouts/library") {
        let l: Library = serde_json::from_str(l.get()).map_err(|_| BAD)?;
        r.markers("workout", l.deleted_workouts)?;
        let mut n = 0;
        for w in &l.workouts {
            let shown = matches!(w.status.as_str(), "listed" | "unlisted_newer");
            n += shown as u64;
            r.seen_at = w.sources.iter().map(|s| s.created_at).max();
            r.note = match w.status.as_str() {
                "leftover" => Some("leftover"),
                _ if !w.complete => Some("incomplete"),
                _ => None,
            };
            if w.status == "deleted" {
                out.gone.insert(("workout", usable_id(&w.id)), r.seen_at.unwrap_or(0));
            }
            r.entry("workout", "workout_library", w.workout, None, |_| {})?;
        }
        if let Some(c) = said.get_mut("workouts/library") {
            c["items"] = json!(n);
        }
    }

    // The manifest was made from the same records; a difference means one of them was changed.
    let manifest = m["counts"]["by_type"].as_object().ok_or(BAD)?;
    if manifest.len() != said.len() {
        return Err("the counts aren't what the manifest says");
    }
    for (ty, c) in &said {
        for (k, v) in c.as_object().into_iter().flatten() {
            if &manifest.get(ty).ok_or("the counts aren't what the manifest says")?[k] != v {
                return Err("the counts aren't what the manifest says");
            }
        }
        out.types.insert(ty.clone(), c["records"].as_u64().unwrap_or(0));
    }

    if zip.size("browser.json").is_some() {
        let b: Value = serde_json::from_str(&text(&zip, "browser.json")?).map_err(|_| BAD)?;
        for (key, v) in b["storage"].as_object().ok_or(BAD)? {
            let v = v.as_str().ok_or(BAD)?;
            let found = drafts(key, v);
            // Drafts are the only thing here that exists nowhere else.
            match found {
                Some(d) if !d.is_empty() || v == "{}" => out.drafts.extend(d),
                _ if key.starts_with("erv-workout-draft") => r.keep("browser workout drafts".into(), "unreadable_kept", Some(v)),
                _ => r.keep(format!("browser {}", key.split(':').next().unwrap_or("")), "dropped", None),
            }
        }
    }
    let files: Vec<String> = zip.names().filter(|n| n.starts_with("files/")).map(str::to_string).collect();
    if m["files"]["unique"].as_u64() != Some(files.len() as u64) {
        return Err("the counts aren't what the manifest says");
    }
    for name in files {
        let (sha, n) = sha_of(zip.read(&name)?).map_err(|_| BAD)?;
        if name[6..] != sha {
            return Err("a file isn't what its name says");
        }
        out.files.push((sha, n));
    }
    let file = std::fs::File::open(path).map_err(|_| "unreadable")?;
    r.out.sha256 = sha_of(file).map_err(|_| "unreadable")?.0;
    r.out.exported_at = m["exported_at"].as_str().and_then(homebrew_server::clock::parse_utc).map(homebrew_server::clock::fmt_utc).ok_or(BAD)?;
    r.out.complete = m["complete"] == true;
    r.out.pubkey = Some(pubkey);
    r.out.manifest = m;
    out.from = r.out;
    Ok(out)
}

fn id_of(e: &RawValue) -> Option<String> {
    #[derive(Deserialize)]
    struct WithId {
        id: Option<String>,
    }
    serde_json::from_str::<WithId>(e.get()).ok()?.id
}

/// The one entry an address holds, for those that hold one.
fn address_of(ty: &str, d_tag: &str) -> Option<(&'static str, String)> {
    let last = d_tag.rsplit('/').next()?;
    Some(match ty {
        "weight/day" if d_tag.contains("/session/") => ("weight_workout", usable_id(last)),
        "cardio/day" if d_tag.contains("/session/") => ("cardio_session", usable_id(last)),
        "body_tracker/day" => ("body_day", format!("day-{last}")),
        "coach/review/week" => ("coach_review", format!("week-{last}")),
        "training-profile" => ("training_profile", "me".into()),
        _ => return None,
    })
}

/// The entries of one live record.
fn record(r: &mut Reader<'_>, ty: &str, rec: &Rec<'_>, data: &RawValue, place: &str) -> Result<(), Refused> {
    let shape = |r: &mut Reader<'_>| {
        r.keep(place.into(), "unreadable_kept", Some(data.get()));
        Ok(())
    };
    // Read from `lists`, put back together.
    if matches!(ty, "weight/day" | "cardio/day" | "workouts/library") {
        return Ok(());
    }
    let Some(mut o) = object(data) else { return shape(r) };
    let day = rec.d_tag.rsplit('/').next().unwrap_or("").to_string();
    match ty {
        "stretching/day" | "sauna/day" | "cold/day" | "light/day" | "supplements/day" => {
            if !o.iter().any(|(k, _)| k == "date") {
                o.push(("date".into(), raw(json!(day).to_string())?));
            }
            let parts: Vec<String> = o.iter().map(|(k, v)| format!("{}:{}", json!(k), v.get())).collect();
            let log = raw(format!("{{{}}}", parts.join(",")))?;
            let (store, key) = match ty {
                "stretching/day" => ("erv_stretching", "logs"),
                "sauna/day" => ("erv_heat_cold", "saunaLogs"),
                "cold/day" => ("erv_heat_cold", "coldLogs"),
                "light/day" => ("erv_light_therapy", "logs"),
                _ => ("erv_supplements", "logs"),
            };
            r.day_log(store, key, &log)
        }
        "fasting/day" => {
            for e in take(&mut o, "sessions").map_or(Some(vec![]), |l| list(&l)).ok_or(BAD)? {
                r.entry("fast", "fasts", &e, None, |_| {})?;
            }
            Ok(())
        }
        "fasting/state" => {
            if let Some(a) = take(&mut o, "activeSession") {
                r.entry("fast", "fast_in_progress", &a, None, |_| {})?;
            }
            if let Some(m) = take(&mut o, "deletedSessionIds") {
                r.markers("fast", &m)?;
            }
            if let Some(p) = take(&mut o, "intermittentPlan") {
                r.out.preferences.insert("fasting_plan".into(), serde_json::from_str(p.get()).map_err(|_| BAD)?);
            }
            Ok(())
        }
        "body_tracker/day" => {
            let empty = |k: &str| o.iter().find(|(x, _)| x == k).is_none_or(|(_, v)| matches!(v.get(), "null" | "{}" | "\"\""));
            if empty("weightKg") && empty("measurementsCm") && empty("note") {
                // How the app clears a day.
                r.keep(place.into(), "deleted", None);
                return Ok(());
            }
            if !o.iter().any(|(k, _)| k == "date") {
                o.push(("date".into(), raw(json!(day).to_string())?));
            }
            let parts: Vec<String> = o.iter().map(|(k, v)| format!("{}:{}", json!(k), v.get())).collect();
            r.entry("body_day", "body_tracker_days", &raw(format!("{{{}}}", parts.join(",")))?, None, |_| {})
        }
        "catalog/weight" => r.catalog("weight", data),
        "catalog/stretch" => r.catalog("stretch", data),
        "catalog/cardio" => r.catalog("cardio", data),
        "equipment" => {
            for e in &take(&mut o, "equipment").map_or(Some(vec![]), |l| list(&l)).ok_or(BAD)? {
                r.entry("equipment", "equipment", e, None, |_| {})?;
            }
            if let Some(g) = take(&mut o, "gymMembership") {
                r.out.preferences.insert("gym_membership".into(), json!(g.get() == "true"));
            }
            Ok(())
        }
        "training-profile" => r.entry("training_profile", "training_profile", data, None, |_| {}),
        "coach/review" => r.entry("coach_review", "coach_review_latest", data, None, |_| {}),
        "coach/review/week" => r.entry("coach_review", "coach_weekly_reviews", data, None, |_| {}),
        // Relays themselves, connection tests, and a list whose files are beside it.
        "settings" | "media/library" => {
            r.keep(place.into(), "dropped", None);
            Ok(())
        }
        _ if ty.starts_with("test/") || ty == "test" => {
            r.keep(place.into(), "dropped", None);
            Ok(())
        }
        _ => match store_of(ty) {
            Some(store) => {
                for (k, v) in &o {
                    if k == "date" {
                        continue;
                    }
                    let is_list = !matches!(k.as_str(), "trackedMeasurements") && v.get().starts_with('[');
                    if is_list {
                        for (i, e) in list(v).ok_or(BAD)?.iter().enumerate() {
                            r.piece(store, k, Some(i), e)?;
                        }
                    } else {
                        r.piece(store, k, None, v)?;
                    }
                }
                Ok(())
            }
            None => {
                r.keep(place.into(), "refused_unknown_type", Some(data.get()));
                Ok(())
            }
        },
    }
}

/// One type's numbers, worked out from its records.
#[derive(Default)]
struct Counted {
    records: u64,
    live: u64,
    tombstoned: u64,
    failed: u64,
    deleted: u64,
    entries: BTreeMap<String, u64>,
}

impl Counted {
    fn add(&mut self, rec: &Rec<'_>) -> Result<(), Refused> {
        self.records += 1;
        self.deleted += !rec.deleted_by.is_empty() as u64;
        match rec.status.as_str() {
            "live" => {
                self.live += 1;
                for (k, v) in object(rec.data.ok_or(BAD)?).unwrap_or_default() {
                    if v.get().starts_with('[') {
                        *self.entries.entry(k).or_default() += list(&v).ok_or(BAD)?.len() as u64;
                    }
                }
            }
            "tombstoned" => self.tombstoned += 1,
            "failed" => self.failed += 1,
            _ => return Err(BAD),
        }
        Ok(())
    }
    fn json(&self) -> Value {
        json!({"records": self.records, "live": self.live, "tombstoned": self.tombstoned, "failed": self.failed, "deleted_by_kind5": self.deleted, "entries": self.entries})
    }
}

/// Unpublished workouts under a browser key. `None`: not drafts, or not readable.
fn drafts(key: &str, text: &str) -> Option<Vec<Draft>> {
    let v: Value = serde_json::from_str(text).ok()?;
    let one = |id: &str, d: &Value| {
        let mut content = Map::new();
        content.insert("name".into(), d.get("name")?.clone());
        content.insert("segments".into(), d.get("segments").filter(|s| s.is_array())?.clone());
        Some(Draft { app_id: usable_id(id), content, saved: d["savedAtMs"].as_i64().filter(|n| *n > 0).map(|n| n / 1000) })
    };
    if key.starts_with("erv-workout-drafts:") {
        return v.as_object()?.iter().map(|(id, d)| one(id, d)).collect();
    }
    if key.starts_with("erv-workout-draft:") {
        let id = v["draftId"].as_str().or(v["editingId"].as_str())?;
        return one(id, &v).map(|d| vec![d]);
    }
    None
}
