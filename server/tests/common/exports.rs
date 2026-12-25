//! Made-up exports, laid out as docs/EXPORT_FORMAT.md says. The builders work out the numbers a
//! manifest holds from what is put in, without using the importer.

use std::collections::{BTreeMap, BTreeSet};

use nostr::{EventBuilder, JsonUtil, Keys, Kind, Tag, Timestamp};
use serde_json::{json, Map, Value};

use super::zips::{How, ZipMaker};
use super::{gps, hr, sha};

pub const T: i64 = 1_714_564_800;
pub const EXPORTED: &str = "2024-06-01T00:00:00Z";

fn with(mut base: Value, more: Value) -> Value {
    base.as_object_mut().unwrap().extend(more.as_object().unwrap().clone());
    base
}
fn text(b: Vec<u8>) -> Value {
    serde_json::from_slice(&b).unwrap()
}

/// What an entry holds, the same on the phone and the relays but for its detail.
pub fn lift(id: &str, reps: i64) -> Value {
    json!({"id": id, "source": "LIVE", "startedAtEpochSeconds": T, "finishedAtEpochSeconds": T + 1800, "entries": [{"exerciseId": "moon-press", "sets": [{"reps": reps, "weightKg": 61.23496995}]}]})
}
pub fn cardio(id: &str, minutes: i64) -> Value {
    json!({"id": id, "activity": {"builtin": "RUN", "displayLabel": "Running"}, "modality": "OUTDOOR", "durationMinutes": minutes, "distanceMeters": 5012.34567, "source": "DURATION_TIMER",
        "startEpochSeconds": T + 1800, "endEpochSeconds": T + 3600, "loggedAtEpochSeconds": T + 3600})
}
pub fn library(id: &str, name: &str, changed: i64) -> Value {
    json!({"id": id, "name": name, "tags": ["legs"], "segments": [], "createdAtEpochSeconds": T - 500, "lastModifiedEpochSeconds": changed})
}
pub fn sauna(id: &str, seconds: i64, logged: i64) -> Value {
    json!({"id": id, "durationSeconds": seconds, "loggedAtEpochSeconds": logged})
}
pub fn body(weight: f64, changed: i64) -> Value {
    json!({"weightKg": weight, "measurementsCm": {}, "note": "", "updatedAtEpochSeconds": changed})
}

#[derive(Clone, Default)]
pub struct PhoneExportBuilder {
    pub pubkey: Option<String>,
    pub complete: Option<Vec<String>>,
    /// Day logs, by store and list: day to entries.
    logs: BTreeMap<(&'static str, &'static str, &'static str), BTreeMap<String, Vec<Value>>>,
    lists: BTreeMap<(&'static str, &'static str), Vec<Value>>,
    pub values: BTreeMap<&'static str, Map<String, Value>>,
    /// Stored texts written as they are: (store, key).
    pub raw: BTreeMap<(&'static str, &'static str), String>,
    /// Copies the app couldn't read.
    pub unreadable: Vec<(&'static str, &'static str, String)>,
    deleted_workouts: Map<String, Value>,
    photos: Vec<(String, Vec<u8>, bool)>,
    /// Worked out here: count, and days.
    pub counts: BTreeMap<&'static str, (u64, BTreeSet<String>)>,
    pub gps: (u64, u64),
    pub hr: (u64, u64),
    pub copies: (u64, u64),
}

impl PhoneExportBuilder {
    pub fn new() -> Self {
        Self { pubkey: Some("ab".repeat(32)), ..Default::default() }
    }
    fn one(&mut self, name: &'static str, day: Option<&str>) {
        let c = self.counts.entry(name).or_default();
        c.0 += 1;
        c.1.extend(day.map(str::to_string));
    }
    fn log(&mut self, at: (&'static str, &'static str, &'static str), name: &'static str, day: &str, e: Value) -> &mut Self {
        self.logs.entry(at).or_default().entry(day.into()).or_default().push(e);
        self.one(name, Some(day));
        self
    }
    fn list(&mut self, at: (&'static str, &'static str), name: &'static str, day: Option<&str>, e: Value) -> &mut Self {
        self.lists.entry(at).or_default().push(e);
        self.one(name, day);
        self
    }
    fn beat(&mut self, n: usize, seed: u64) -> Value {
        self.hr.0 += 1;
        self.hr.1 += n as u64;
        with(json!({"avgBpm": 120, "maxBpm": 150}), text(hr(n, seed)))
    }
    /// A weight workout, with `samples` heart rate samples when not 0.
    pub fn lift(&mut self, day: &str, mut e: Value, samples: usize) -> &mut Self {
        if samples > 0 {
            let seed = self.hr.0;
            e["heartRate"] = self.beat(samples, seed);
        }
        self.log(("erv_weight_training", "logs", "workouts"), "weight_workouts", day, e)
    }
    pub fn cardio(&mut self, day: &str, mut e: Value, points: usize, samples: usize) -> &mut Self {
        if points > 0 {
            e["gpsTrack"] = text(gps(points, self.gps.0));
            self.gps.0 += 1;
            self.gps.1 += points as u64;
        }
        if samples > 0 {
            let seed = 1000 + self.hr.0;
            e["heartRate"] = self.beat(samples, seed);
        }
        self.log(("erv_cardio", "logs", "sessions"), "cardio_sessions", day, e)
    }
    /// The link a part of a composed workout has, with its own copy of the whole workout's heart rate.
    pub fn link(&mut self, run: &str, item: &str, samples: usize) -> Value {
        let mut l = json!({"sessionId": run, "workoutId": "orbit", "segmentId": "seg-1", "itemId": item, "displayRef": "W-1"});
        if samples > 0 {
            self.copies.0 += 1;
            self.copies.1 += samples as u64;
            l["sessionHeartRate"] = with(json!({"avgBpm": 111}), text(hr(samples, 77)));
        }
        l
    }
    pub fn sauna(&mut self, day: &str, e: Value) -> &mut Self {
        self.log(("erv_heat_cold", "saunaLogs", "sessions"), "sauna_sessions", day, e)
    }
    pub fn body(&mut self, day: &str, mut e: Value, photos: &[(&str, Vec<u8>)]) -> &mut Self {
        e["date"] = json!(day);
        if !photos.is_empty() {
            e["photos"] = photos.iter().map(|(id, _)| json!({"id": id, "addedAtEpochSeconds": T})).collect();
            self.photos.extend(photos.iter().map(|(id, b)| (id.to_string(), b.clone(), true)));
        }
        self.one("body_weights", None);
        self.counts.entry("body_photos").or_default().0 += photos.len() as u64;
        self.list(("erv_body_tracker", "logs"), "body_tracker_days", Some(day), e)
    }
    pub fn loose_photo(&mut self, id: &str, bytes: Vec<u8>) -> &mut Self {
        self.photos.push((id.into(), bytes, false));
        self
    }
    pub fn library(&mut self, e: Value) -> &mut Self {
        self.list(("erv_workouts", "workouts"), "workout_library", None, e)
    }
    pub fn deleted_workout(&mut self, id: &str, at: i64) -> &mut Self {
        self.deleted_workouts.insert(id.into(), json!(at));
        self.one("workout_delete_markers", None);
        self
    }
    pub fn exercise(&mut self, e: Value) -> &mut Self {
        self.list(("erv_weight_training", "exercises"), "weight_exercises", None, e)
    }
    pub fn setting(&mut self, store: &'static str, key: &str, v: Value) -> &mut Self {
        let kind = if v.is_string() { "string" } else if v.is_boolean() { "boolean" } else { "int" };
        self.values.entry(store).or_default().insert(key.into(), json!({"type": kind, "value": v}));
        self
    }

    fn state(store: &str) -> &'static str {
        match store {
            "erv_weight_training" => "weight_training_state",
            "erv_cardio" => "cardio_state",
            "erv_heat_cold" => "heat_cold_state",
            "erv_body_tracker" => "body_tracker_state",
            "erv_workouts" => "workout_library_state",
            _ => panic!("store {store}"),
        }
    }

    /// The parts, manifest last. `edit` sees the manifest before it is written.
    pub fn parts(&self, edit: impl FnOnce(&mut Value)) -> Vec<(String, Vec<u8>)> {
        let mut states: BTreeMap<&str, Map<String, Value>> = BTreeMap::new();
        for ((store, list, inner), days) in &self.logs {
            let l = days.iter().map(|(d, es)| json!({"date": d, *inner: es})).collect();
            states.entry(store).or_default().insert(list.to_string(), l);
        }
        for ((store, list), es) in &self.lists {
            states.entry(store).or_default().insert(list.to_string(), json!(es));
        }
        if !self.deleted_workouts.is_empty() {
            states.entry("erv_workouts").or_default().insert("deletedWorkouts".into(), json!(self.deleted_workouts));
        }
        let mut values = self.values.clone();
        let mut out: Vec<(String, Vec<u8>)> = vec![];
        let mut file = |out: &mut Vec<(String, Vec<u8>)>, store: &'static str, key: &str, text: String| {
            let path = format!("stores/{store}/{key}.json");
            values.entry(store).or_default().insert(key.into(), json!({"type": "string", "file": path}));
            out.push((path.clone(), text.into_bytes()));
            path
        };
        for (store, s) in &states {
            let store = ["erv_weight_training", "erv_cardio", "erv_heat_cold", "erv_body_tracker", "erv_workouts"].into_iter().find(|x| x == store).unwrap();
            file(&mut out, store, Self::state(store), json!(s).to_string());
        }
        for ((store, key), t) in &self.raw {
            file(&mut out, store, key, t.clone());
        }
        let copies: Vec<Value> = self.unreadable.iter().map(|(store, key, t)| json!({"store": store, "key": key, "path": file(&mut out, store, key, t.clone())})).collect();
        for (store, v) in &values {
            out.push((format!("stores/{store}/values.json"), json!(v).to_string().into_bytes()));
        }
        let mut items = vec![];
        for (id, b, linked) in &self.photos {
            let h = sha(b);
            let path = format!("files/{h}");
            if !out.iter().any(|(p, _)| *p == path) {
                out.push((path.clone(), b.clone()));
            }
            items.push(json!({"photo_id": id, "file_name": format!("{id}.jpg"), "path": path, "sha256": h, "bytes": b.len(), "in_a_log": linked}));
        }
        let counts: Map<String, Value> = self
            .counts
            .iter()
            .map(|(k, (n, days))| (k.to_string(), if days.is_empty() { json!({"count": n}) } else { json!({"count": n, "first_day": days.first(), "last_day": days.last()}) }))
            .collect();
        let problems = self.complete.clone().unwrap_or_default();
        let mut m = json!({
            "format": 1, "kind": "erv-android-export", "exported_at": EXPORTED, "pubkey": self.pubkey, "complete": problems.is_empty(), "problems": problems, "warnings": [],
            "counts": counts, "gps": {"tracks": self.gps.0, "points": self.gps.1, "live_points": 0},
            "heart_rate": {"records_with_samples": self.hr.0, "samples": self.hr.1, "whole_workout_copies": self.copies.0, "whole_workout_samples": self.copies.1},
            "photos": {"linked_from_logs": self.photos.iter().filter(|p| p.2).count(), "exported": self.photos.len(), "missing": [], "items": items},
            "unreadable_copies": copies,
            "entries": out.iter().map(|(p, b)| json!({"path": p, "bytes": b.len(), "sha256": sha(b)})).collect::<Vec<_>>(),
        });
        edit(&mut m);
        out.push(("manifest.json".into(), m.to_string().into_bytes()));
        out
    }
    pub fn zip(&self) -> Vec<u8> {
        self.zip_with(|_| {})
    }
    pub fn zip_with(&self, edit: impl FnOnce(&mut Value)) -> Vec<u8> {
        pack(How::Deflate, &self.parts(edit))
    }
}

pub fn pack(how: How, parts: &[(String, Vec<u8>)]) -> Vec<u8> {
    let mut z = ZipMaker::new(how);
    for (n, b) in parts {
        z.add(n, b);
    }
    z.finish()
}

struct Rec {
    ty: String,
    d_tag: String,
    at: i64,
    data: Option<Value>,
    deleted_at: Option<i64>,
}

pub struct RelayExportBuilder {
    pub keys: Keys,
    pub complete: bool,
    recs: Vec<Rec>,
    days: BTreeMap<&'static str, BTreeMap<String, Vec<Value>>>,
    library: Vec<Value>,
    deleted_workouts: Map<String, Value>,
    pub storage: Map<String, Value>,
    pub files: Vec<Vec<u8>>,
}

impl RelayExportBuilder {
    pub fn new() -> Self {
        Self {
            keys: Keys::parse(&"01".repeat(32)).unwrap(),
            complete: true,
            recs: vec![],
            days: BTreeMap::new(),
            library: vec![],
            deleted_workouts: Map::new(),
            storage: Map::new(),
            files: vec![],
        }
    }
    pub fn pubkey(&self) -> String {
        self.keys.public_key().to_hex()
    }
    /// Any record, live.
    pub fn record(&mut self, ty: &str, d_tag: &str, at: i64, data: Value) -> &mut Self {
        self.recs.push(Rec { ty: ty.into(), d_tag: d_tag.into(), at, data: Some(data), deleted_at: None });
        self
    }
    /// The last record was deleted by a signed deletion.
    pub fn deleted(&mut self, at: i64) -> &mut Self {
        self.recs.last_mut().unwrap().deleted_at = Some(at);
        self
    }
    /// An emptied record: how the apps say that what was there is gone.
    pub fn emptied(&mut self, ty: &str, d_tag: &str, at: i64) -> &mut Self {
        self.recs.push(Rec { ty: ty.into(), d_tag: d_tag.into(), at, data: None, deleted_at: None });
        self
    }
    fn split(&mut self, ty: &'static str, silo: &str, key: &str, day: &str, at: i64, e: Value) -> &mut Self {
        self.days.entry(ty).or_default().entry(day.into()).or_default().push(e.clone());
        let d = format!("erv/{silo}/{day}/session/{}", e["id"].as_str().unwrap());
        self.record(ty, &d, at, json!({"date": day, key: [e]}))
    }
    pub fn lift(&mut self, day: &str, at: i64, e: Value) -> &mut Self {
        self.split("weight/day", "weight", "workouts", day, at, e)
    }
    pub fn cardio(&mut self, day: &str, at: i64, e: Value) -> &mut Self {
        self.split("cardio/day", "cardio", "sessions", day, at, e)
    }
    pub fn sauna(&mut self, day: &str, at: i64, e: Value) -> &mut Self {
        self.record("sauna/day", &format!("erv/sauna/{day}"), at, json!({"date": day, "sessions": [e]}))
    }
    /// A library workout: `status` as EXPORT_FORMAT part B names them.
    pub fn library(&mut self, at: i64, status: &str, complete: bool, e: Value) -> &mut Self {
        self.library.push(json!({"id": e["id"], "status": status, "complete": complete, "workout": e, "sources": [{"created_at": at}]}));
        let d = format!("erv/workouts/library/{}", e["id"].as_str().unwrap());
        self.record("workouts/library", &d, at, json!({"workout": e}))
    }
    pub fn deleted_workout(&mut self, id: &str, at: i64) -> &mut Self {
        self.deleted_workouts.insert(id.into(), json!(at));
        self
    }

    pub fn parts(&self) -> Vec<(String, Vec<u8>)> {
        let me = self.pubkey();
        let sign = |kind: u16, tags: Vec<Vec<String>>, at: i64| {
            let tags = tags.into_iter().map(|t| Tag::parse(t).unwrap());
            EventBuilder::new(Kind::from(kind), "made up").tags(tags).custom_created_at(Timestamp::from(at as u64)).sign_with_keys(&self.keys).unwrap()
        };
        let (mut raw, mut types, mut by, mut deletions) = (String::new(), BTreeMap::<&str, Vec<Value>>::new(), BTreeMap::<&str, Value>::new(), vec![]);
        for r in &self.recs {
            let e = sign(30078, vec![vec!["d".into(), r.d_tag.clone()]], r.at);
            raw += &(e.as_json() + "\n");
            let mut by_ids = vec![];
            if let Some(at) = r.deleted_at {
                let a = format!("30078:{me}:{}", r.d_tag);
                let k5 = sign(5, vec![vec!["a".into(), a.clone()]], at);
                raw += &(k5.as_json() + "\n");
                by_ids.push(k5.id.to_hex());
                deletions.push(json!({"event_id": k5.id.to_hex(), "created_at": at, "targets": {"a": [a], "e": []}}));
            }
            let status = if r.data.is_some() { "live" } else { "tombstoned" };
            types.entry(&r.ty).or_default().push(json!({"d_tag": r.d_tag, "kind": 30078, "event_id": e.id.to_hex(), "created_at": r.at, "status": status, "data": r.data, "plaintext": null, "deleted_by": by_ids}));
            let c = by.entry(&r.ty).or_insert_with(|| json!({"records": 0, "live": 0, "tombstoned": 0, "failed": 0, "deleted_by_kind5": 0, "entries": {}}));
            for k in ["records", status].into_iter().chain(r.deleted_at.map(|_| "deleted_by_kind5")) {
                c[k] = json!(c[k].as_u64().unwrap() + 1);
            }
            for (k, v) in r.data.iter().flat_map(|d| d.as_object().unwrap()) {
                if let Some(l) = v.as_array() {
                    c["entries"][k] = json!(c["entries"][k].as_u64().unwrap_or(0) + l.len() as u64);
                }
            }
        }
        let mut lists = Map::new();
        for (ty, days) in &self.days {
            let key = if *ty == "weight/day" { "workouts" } else { "sessions" };
            lists.insert(ty.to_string(), json!({"items_key": key, "days": days.iter().map(|(d, i)| json!({"date": d, "items": i, "sources": [], "failed": []})).collect::<Vec<_>>()}));
            by.get_mut(ty).unwrap()["items"] = json!(days.values().map(Vec::len).sum::<usize>());
        }
        if !self.library.is_empty() || !self.deleted_workouts.is_empty() {
            lists.insert("workouts/library".into(), json!({"workouts": self.library, "deleted_workouts": self.deleted_workouts}));
            if let Some(c) = by.get_mut("workouts/library") {
                c["items"] = json!(self.library.iter().filter(|w| w["status"] == "listed" || w["status"] == "unlisted_newer").count());
            }
        }
        let m = json!({"format": 1, "kind": "erv-relay-export", "exported_at": EXPORTED, "pubkey": me, "complete": self.complete, "problems": [], "counts": {"by_type": by}, "files": {"unique": self.files.len()}});
        let mut out = vec![
            ("raw.jsonl".to_string(), raw.into_bytes()),
            ("records.json".into(), json!({"format": 1, "exported_at": EXPORTED, "pubkey": me, "types": types, "lists": lists, "deletions": deletions, "failures": []}).to_string().into_bytes()),
            ("browser.json".into(), json!({"format": 1, "storage": self.storage}).to_string().into_bytes()),
        ];
        out.extend(self.files.iter().map(|b| (format!("files/{}", sha(b)), b.clone())));
        out.push(("manifest.json".into(), m.to_string().into_bytes()));
        out
    }
    pub fn zip(&self) -> Vec<u8> {
        pack(How::Store, &self.parts())
    }
}
