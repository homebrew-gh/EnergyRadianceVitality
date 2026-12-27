//! Reading the phone's export (EXPORT_FORMAT part A): every stored entry with its place, its id, and
//! its recordings set aside as files. Nothing here touches the database.
//!
//! It counts as it reads, in the manifest's own terms, so the two can be compared (SCHEMA §8.6).

use std::collections::{BTreeMap, HashMap, HashSet};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use serde_json::value::RawValue;
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};

use homebrew_server::util::sha256_hex;

use super::walk::walk;
use super::zip::{Refused, Zip};
use crate::{catalogs, files};

type Obj = Map<String, Value>;
pub(super) type RawObj = Vec<(String, Box<RawValue>)>;

/// A recording or photo of an entry.
#[derive(Clone, Debug)]
pub struct Detail {
    pub role: &'static str,
    /// Of the stored bytes. `None`: a photo the phone had lost.
    pub sha256: Option<String>,
    pub content_sha256: Option<String>,
    pub count: i64,
    pub app_id: Option<String>,
    pub added: Option<i64>,
}

#[derive(Clone, Debug)]
pub struct Item {
    pub rtype: &'static str,
    /// The manifest's name for what this is, and its number there: how a report names it.
    pub counted: &'static str,
    pub n: usize,
    pub app_id: String,
    /// The entry without its recordings and its link to a composed workout.
    pub entry: Obj,
    pub files: Vec<Detail>,
    /// `workoutLink` without its heart rate.
    pub link: Option<Obj>,
    /// Of the entry with each recording replaced by its hash; key order doesn't matter.
    pub hash: String,
    pub created: Option<i64>,
    pub modified: Option<i64>,
    /// A relay copy: when its event was made, and what else is known about it.
    pub seen: Option<i64>,
    pub note: Option<&'static str>,
}

/// The whole workout's heart rate, as one of its parts carried it.
#[derive(Clone, Debug)]
pub struct RunHeartRate {
    pub run: String,
    pub summary: Obj,
    pub file: Detail,
}

/// Something that becomes no record, kept word for word.
#[derive(Clone, Debug)]
pub struct Kept {
    pub place: String,
    pub outcome: &'static str,
    /// `None` when it is only named: a device setting, or a list of the app's own files.
    pub text: Option<String>,
}

#[derive(Default)]
pub struct Phone {
    pub sha256: String,
    pub manifest: Value,
    pub pubkey: Option<String>,
    pub exported_at: String,
    pub complete: bool,
    pub items: Vec<Item>,
    pub run_heart_rates: Vec<RunHeartRate>,
    /// (type, app id) to the second it was deleted.
    pub deleted: HashMap<(&'static str, String), i64>,
    pub preferences: Obj,
    pub kept: Vec<Kept>,
    /// Counted while reading, by the manifest's names.
    pub counts: BTreeMap<String, u64>,
    pub days: BTreeMap<String, (String, String)>,
}

const BAD: Refused = "the phone export isn't laid out as it should be";
const CHANGED: Refused = "an entry isn't what the manifest says";

pub(super) fn object(raw: &RawValue) -> Option<RawObj> {
    struct V;
    impl<'de> serde::de::Visitor<'de> for V {
        type Value = RawObj;
        fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            f.write_str("an object")
        }
        fn visit_map<A: serde::de::MapAccess<'de>>(self, mut m: A) -> Result<RawObj, A::Error> {
            let mut out: RawObj = vec![];
            while let Some((k, v)) = m.next_entry::<String, Box<RawValue>>()? {
                // The app's own parser keeps the last of a repeated key.
                out.retain(|(x, _)| *x != k);
                out.push((k, v));
            }
            Ok(out)
        }
    }
    use serde::Deserializer;
    serde_json::Deserializer::from_str(raw.get()).deserialize_map(V).ok()
}

pub(super) fn list(raw: &RawValue) -> Option<Vec<Box<RawValue>>> {
    if raw.get() == "null" { Some(vec![]) } else { serde_json::from_str(raw.get()).ok() }
}

pub(super) fn take(o: &mut RawObj, key: &str) -> Option<Box<RawValue>> {
    let i = o.iter().position(|(k, _)| k == key)?;
    Some(o.remove(i).1).filter(|v| v.get() != "null")
}

fn plain(o: RawObj) -> Option<Obj> {
    o.into_iter().map(|(k, v)| Some((k, serde_json::from_str(v.get()).ok()?))).collect()
}

/// JSON with its keys in order, so the same entry written another way has the same hash.
pub fn sorted(v: &Value) -> Value {
    match v {
        Value::Object(o) => {
            let mut keys: Vec<_> = o.iter().collect();
            keys.sort_by(|a, b| a.0.cmp(b.0));
            Value::Object(keys.into_iter().map(|(k, v)| (k.clone(), sorted(v))).collect())
        }
        Value::Array(a) => Value::Array(a.iter().map(sorted).collect()),
        v => v.clone(),
    }
}

/// An old id as the server can hold it (SCHEMA §1.3).
pub fn usable_id(id: &str) -> String {
    if id.len() > 180 || id.chars().any(|c| c.is_whitespace() || c.is_control()) { sha256_hex(id.as_bytes()) } else { id.into() }
}

/// Preferences that apply to the person on any device (SCHEMA §2.8), as `erv_prefs` names them.
const PERSONAL: &[&str] = &[
    "body_weight_value", "body_weight_unit", "cardio_distance_unit", "weight_training_load_unit", "temperature_unit", "gym_membership",
    "enabled_weight_exercise_pack_ids_v1", "ble_saved_devices_json_v1", "ble_heart_rate_device_address_v1", "ble_csc_device_address_v1",
    "ble_concept2_device_address_v1", "ble_ftms_device_address_v1", "cycling_wheel_circumference_mm_v1", "heart_rate_max_bpm_v1",
    "heart_rate_age_years_v1", "heart_rate_resting_bpm_v1", "heart_rate_zone_method_v1", "local_profile_display_name_v1",
    "local_profile_picture_url_v1", "local_profile_bio_v1", "launch_pad_tile_order_json_v1", "launch_pad_hidden_tiles_json_v1",
    "plate_calculator_bar_by_exercise_v1",
];

/// Turns stored entries into items. The relay reader uses it too: the relays hold the same entries.
pub(super) struct Reader<'a> {
    zip: &'a Zip,
    /// Where recordings are put until the import writes them.
    dir: &'a Path,
    pub(super) out: Phone,
    seen: HashMap<(&'static str, String), usize>,
    photos: HashMap<String, String>,
    selected_goals: Option<HashSet<String>>,
    /// Given to every item read from here on: see `Item`.
    pub(super) seen_at: Option<i64>,
    pub(super) note: Option<&'static str>,
}

pub fn detail_path(dir: &Path, sha: &str) -> PathBuf {
    dir.join(format!("detail-{sha}"))
}

pub(super) fn sha_of(mut r: impl Read) -> std::io::Result<(String, u64)> {
    let (mut h, mut n, mut buf) = (Sha256::new(), 0, vec![0; 64 * 1024]);
    loop {
        let k = r.read(&mut buf)?;
        if k == 0 {
            return Ok((h.finalize().iter().map(|b| format!("{b:02x}")).collect(), n));
        }
        h.update(&buf[..k]);
        n += k as u64;
    }
}

/// Read and check a phone export, putting its recordings and photos in `dir`.
pub fn read(path: &Path, dir: &Path) -> Result<Phone, Refused> {
    let zip = Zip::open(path)?;
    let mut text = vec![];
    zip.read("manifest.json")?.read_to_end(&mut text).map_err(|_| CHANGED)?;
    let m: Value = serde_json::from_slice(&text).map_err(|_| BAD)?;
    if m["format"] != 1 || m["kind"] != "erv-android-export" {
        return Err("this isn't a phone export");
    }
    let said = m["entries"].as_array().ok_or(BAD)?;
    if said.len() + 1 != zip.names().count() {
        return Err(CHANGED);
    }
    for e in said {
        let name = e["path"].as_str().ok_or(BAD)?;
        let (sha, n) = sha_of(zip.read(name).map_err(|_| CHANGED)?).map_err(|_| CHANGED)?;
        if e["sha256"] != sha.as_str() || e["bytes"].as_u64() != Some(n) {
            return Err(CHANGED);
        }
    }
    let file = std::fs::File::open(path).map_err(|_| "unreadable")?;
    let pubkey = match &m["pubkey"] {
        Value::Null => None,
        v => Some(v.as_str().filter(|p| p.len() == 64).ok_or(BAD)?.to_string()),
    };
    let out = Phone {
        sha256: sha_of(file).map_err(|_| "unreadable")?.0,
        pubkey,
        exported_at: m["exported_at"].as_str().and_then(homebrew_server::clock::parse_utc).map(homebrew_server::clock::fmt_utc).ok_or(BAD)?,
        complete: m["complete"] == true,
        ..Default::default()
    };
    let photos = m["photos"]["items"].as_array().into_iter().flatten();
    let photos = photos.filter_map(|p| Some((p["photo_id"].as_str()?.to_string(), p["sha256"].as_str()?.to_string()))).collect();
    let mut r = Reader { out, photos, ..Reader::new(&zip, dir) };
    r.everything(&m)?;
    r.out.manifest = m;
    Ok(r.out)
}

impl<'a> Reader<'a> {
    pub(super) fn new(zip: &'a Zip, dir: &'a Path) -> Self {
        Reader { zip, dir, out: Phone::default(), seen: HashMap::new(), photos: HashMap::new(), selected_goals: None, seen_at: None, note: None }
    }
    pub(super) fn count(&mut self, name: &str, n: u64) {
        *self.out.counts.entry(name.into()).or_default() += n;
    }
    fn day(&mut self, name: &str, day: &str) {
        let span = self.out.days.entry(name.into()).or_insert_with(|| (day.into(), day.into()));
        if day < span.0.as_str() {
            span.0 = day.into();
        }
        if day > span.1.as_str() {
            span.1 = day.into();
        }
    }
    pub(super) fn keep(&mut self, place: String, outcome: &'static str, text: Option<&str>) {
        self.out.kept.push(Kept { place, outcome, text: text.map(str::to_string) });
    }

    fn everything(&mut self, m: &Value) -> Result<(), Refused> {
        let copies: HashSet<String> = m["unreadable_copies"].as_array().into_iter().flatten().filter_map(|c| Some(c["path"].as_str()?.to_string())).collect();
        let mut names: Vec<String> = self.zip.names().map(str::to_string).collect();
        // The person's own entries first: a downloaded catalog may hold copies of them.
        names.sort_by_key(|n| n.starts_with("stores/erv_relay_catalogs/"));
        for name in &names {
            let parts: Vec<&str> = name.split('/').collect();
            match parts[..] {
                ["stores", store, "values.json"] => self.store(store, &copies)?,
                // Named by its store's values.json, and read from there.
                ["stores", ..] | ["manifest.json"] => {}
                ["raw", _] => self.keep_part(name, "unreadable_kept")?,
                ["app", "media_library_manifest.json"] => self.keep(name.clone(), "dropped", None),
                // What was deleted on the phone since its data moved to the database. The phone itself
                // tells the server when it connects.
                ["app", "deleted_records.json"] => self.keep(name.clone(), "dropped", None),
                // Versions the phone put aside when it and a server differed: none of them is the current one.
                ["app", "kept_versions.json"] => self.keep(name.clone(), "dropped", None),
                // The stores as they were before that move. All of it is in `stores/` too, as it is now.
                ["before_update", ..] => {}
                ["app", file] => {
                    if file == "cardio_live_session.json" {
                        self.count("cardio_session_in_progress", 1);
                    }
                    self.keep(name.clone(), "in_progress", None)
                }
                ["files", sha] => self.photo_file(name, sha)?,
                _ => return Err(BAD),
            }
        }
        Ok(())
    }

    /// Keep a part's text. What isn't text is kept in hexadecimal, and says so.
    fn keep_part(&mut self, name: &str, outcome: &'static str) -> Result<(), Refused> {
        let mut b = vec![];
        self.zip.read(name)?.read_to_end(&mut b).map_err(|_| CHANGED)?;
        let text = String::from_utf8(b).unwrap_or_else(|e| format!("hex:{}", e.as_bytes().iter().map(|b| format!("{b:02x}")).collect::<String>()));
        self.keep(name.into(), outcome, Some(&text));
        Ok(())
    }

    fn photo_file(&mut self, name: &str, sha: &str) -> Result<(), Refused> {
        let mut to = std::fs::File::create(detail_path(self.dir, sha)).map_err(|_| "no room")?;
        std::io::copy(&mut self.zip.read(name)?, &mut to).map_err(|_| "no room")?;
        Ok(())
    }

    fn store(&mut self, store: &str, copies: &HashSet<String>) -> Result<(), Refused> {
        let mut text = vec![];
        self.zip.read(&format!("stores/{store}/values.json"))?.read_to_end(&mut text).map_err(|_| CHANGED)?;
        let values: Obj = serde_json::from_slice(&text).map_err(|_| BAD)?;
        if store == "erv_prefs" {
            // Needed before the goals are read, wherever it comes.
            let ids = values.get("selected_goal_ids").and_then(|v| v["value"].as_str());
            self.selected_goals = ids.map(|s| s.split(',').map(|i| i.trim().to_string()).filter(|i| !i.is_empty()).collect());
        }
        for (key, v) in &values {
            let place = format!("{store}/{key}");
            match v["file"].as_str() {
                Some(path) if copies.contains(path) => self.keep_part(path, "unreadable_kept")?,
                Some(path) => self.stored(store, key, path)?,
                None => self.setting(store, key, &v["value"], &place),
            }
        }
        Ok(())
    }

    /// A short value: a setting, or an id beside the lists.
    fn setting(&mut self, store: &str, key: &str, v: &Value, place: &str) {
        if store == "erv_prefs" && PERSONAL.contains(&key) {
            self.out.preferences.insert(key.into(), v.clone());
            self.keep(place.into(), "written", None);
        } else if store == "erv_prefs" && key == "selected_goal_ids" {
            self.keep(place.into(), "written", None);
        } else {
            self.keep(place.into(), "dropped", None);
        }
    }

    /// A stored JSON text.
    fn stored(&mut self, store: &str, key: &str, path: &str) -> Result<(), Refused> {
        let place = format!("{store}/{key}");
        let lists: &[&str] = match place.as_str() {
            "erv_weight_training/weight_training_state" => &["exercises", "routines", "logs"],
            "erv_cardio/cardio_state" => &["routines", "quickLaunches", "customActivityTypes", "logs"],
            "erv_workouts/workout_library_state" => &["workouts"],
            "erv_programs/programs_library_state" => &["programs"],
            "erv_unified_routines/unified_routine_state" => &["routines", "sessions"],
            "erv_stretching/stretching_state" => &["routines", "logs"],
            "erv_heat_cold/heat_cold_state" => &["saunaLogs", "coldLogs"],
            "erv_light_therapy/light_state" => &["devices", "routines", "logs"],
            "erv_supplements/supplement_state" => &["supplements", "routines", "logs"],
            "erv_body_tracker/body_tracker_state" => &["logs"],
            "erv_routine_reminders/routine_reminder_state" => &["reminders"],
            "erv_prefs/coach_weekly_archive_json_v1" => &["updates"],
            "erv_prefs/standard_results_json_v1" => &["results"],
            "erv_prefs/custom_standards_json_v1" => &["standards"],
            "erv_relay_catalogs/relay_catalogs_json" => &[],
            // These are one entry, or a list with nothing around it.
            "erv_fasting/active_session_json_v1" | "erv_fasting/history_json_v1" | "erv_fasting/intermittent_plan_json_v1" | "erv_fasting/deleted_sessions_json_v1"
            | "erv_prefs/goals_json_v1" | "erv_prefs/owned_equipment_json_v1" | "erv_prefs/training_profile_json_v1" | "erv_prefs/coach_review_json_v1"
            | "erv_prefs/live_weight_workout_draft_json_v1" => {
                let mut b = String::new();
                self.zip.read(path)?.read_to_string(&mut b).map_err(|_| CHANGED)?;
                return match RawValue::from_string(b.trim().to_string()) {
                    Ok(raw) => self.single(&place, &raw),
                    Err(_) => self.keep_part(path, "unreadable_kept"),
                };
            }
            _ if store == "erv_prefs" && PERSONAL.contains(&key) => {
                let mut b = String::new();
                self.zip.read(path)?.read_to_string(&mut b).map_err(|_| CHANGED)?;
                self.out.preferences.insert(key.into(), json!(b));
                self.keep(place, "written", None);
                return Ok(());
            }
            _ => {
                self.keep(place, "dropped", None);
                return Ok(());
            }
        };
        let zip = self.zip;
        walk(zip.read(path)?, lists, &mut |k, i, raw| self.piece(&place, k, i, raw))
    }

    fn single(&mut self, place: &str, raw: &RawValue) -> Result<(), Refused> {
        let each = |me: &mut Self, rtype: &'static str, counted: &'static str| -> Result<(), Refused> {
            for e in &list(raw).ok_or(BAD)? {
                me.entry(rtype, counted, e, None, |_| {})?;
            }
            Ok(())
        };
        match place {
            "erv_fasting/active_session_json_v1" => self.entry("fast", "fast_in_progress", raw, None, |_| {}),
            "erv_fasting/history_json_v1" => each(self, "fast", "fasts"),
            "erv_fasting/intermittent_plan_json_v1" => {
                self.out.preferences.insert("fasting_plan".into(), serde_json::from_str(raw.get()).map_err(|_| BAD)?);
                self.keep(place.into(), "written", None);
                Ok(())
            }
            "erv_fasting/deleted_sessions_json_v1" => {
                let n = self.markers("fast", raw)?;
                self.count("fast_delete_markers", n);
                Ok(())
            }
            "erv_prefs/goals_json_v1" => each(self, "goal", "goals"),
            "erv_prefs/owned_equipment_json_v1" => each(self, "equipment", "equipment"),
            "erv_prefs/training_profile_json_v1" => self.entry("training_profile", "training_profile", raw, None, |_| {}),
            "erv_prefs/coach_review_json_v1" => self.entry("coach_review", "coach_review_latest", raw, None, |_| {}),
            _ => {
                self.count("weight_workout_in_progress", 1);
                self.keep(place.into(), "in_progress", None);
                Ok(())
            }
        }
    }

    /// Delete markers, `{id: second}`. Returns how many.
    pub(super) fn markers(&mut self, rtype: &'static str, raw: &RawValue) -> Result<u64, Refused> {
        let m: Obj = if raw.get() == "null" { Obj::new() } else { serde_json::from_str(raw.get()).map_err(|_| BAD)? };
        for (id, at) in &m {
            let at = at.as_f64().ok_or(BAD)? as i64;
            let have = self.out.deleted.entry((rtype, usable_id(id))).or_insert(at);
            *have = at.max(*have);
        }
        Ok(m.len() as u64)
    }

    /// One top-level value of a state, or one entry of its lists.
    pub(super) fn piece(&mut self, place: &str, key: &str, at: Option<usize>, raw: &RawValue) -> Result<(), Refused> {
        let store = place.split('/').next().unwrap_or("");
        let nothing = matches!(raw.get(), "null" | "[]" | "{}");
        if at.is_some() {
            let plain: Option<(&'static str, &'static str)> = match (store, key) {
                ("erv_weight_training", "exercises") => Some(("exercise", "weight_exercises")),
                ("erv_weight_training", "routines") => Some(("weight_routine", "weight_routines")),
                ("erv_cardio", "routines") => Some(("cardio_routine", "cardio_routines")),
                ("erv_cardio", "quickLaunches") => Some(("cardio_quick_launch", "cardio_quick_launches")),
                ("erv_cardio", "customActivityTypes") => Some(("cardio_activity", "cardio_custom_activities")),
                ("erv_workouts", "workouts") => Some(("workout", "workout_library")),
                ("erv_programs", "programs") => Some(("program", "programs")),
                ("erv_unified_routines", "routines") => Some(("unified_routine", "unified_routines")),
                ("erv_unified_routines", "sessions") => Some(("unified_session", "unified_sessions")),
                ("erv_stretching", "routines") => Some(("stretch_routine", "stretch_routines")),
                ("erv_light_therapy", "devices") => Some(("light_device", "light_devices")),
                ("erv_light_therapy", "routines") => Some(("light_routine", "light_routines")),
                ("erv_supplements", "supplements") => Some(("supplement", "supplements")),
                ("erv_supplements", "routines") => Some(("supplement_routine", "supplement_routines")),
                ("erv_routine_reminders", "reminders") => Some(("reminder", "reminders")),
                ("erv_body_tracker", "logs") => Some(("body_day", "body_tracker_days")),
                ("erv_prefs", "updates") => Some(("coach_review", "coach_weekly_reviews")),
                ("erv_prefs", "results") => Some(("standard_result", "standard_results")),
                ("erv_prefs", "standards") => Some(("standard", "custom_standards")),
                _ => None,
            };
            return match plain {
                Some((rtype, counted)) => self.entry(rtype, counted, raw, None, |_| {}),
                None => self.day_log(place, key, raw),
            };
        }
        match (store, key) {
            ("erv_workouts", "deletedWorkouts") => {
                let n = self.markers("workout", raw)?;
                self.count("workout_delete_markers", n);
            }
            ("erv_prefs", "deletedResults") => drop(self.markers("standard_result", raw)?),
            ("erv_prefs", "deletedStandards") => drop(self.markers("standard", raw)?),
            ("erv_programs", "completionState" | "checklistCompletion") => self.marks(key, raw)?,
            ("erv_programs", "activeProgramId" | "strategy") | ("erv_body_tracker", "lengthUnit" | "trackedMeasurements") if !nothing => {
                let name = match key {
                    "activeProgramId" => "active_program_id",
                    "strategy" => "program_strategy",
                    "lengthUnit" => "body_length_unit",
                    _ => "tracked_measurements",
                };
                self.out.preferences.insert(name.into(), serde_json::from_str(raw.get()).map_err(|_| BAD)?);
                self.keep(format!("{place}/{key}"), "written", None);
            }
            ("erv_workouts", "activeRun") | ("erv_unified_routines", "activeSession") if !nothing => {
                self.count(if key == "activeRun" { "workout_run_in_progress" } else { "unified_run_in_progress" }, 1);
                self.keep(format!("{place}/{key}"), "in_progress", None);
            }
            ("erv_relay_catalogs", "weight" | "stretch" | "cardio") if !nothing => self.catalog(key, raw)?,
            // When a list was last changed, or its version: each entry says that for itself.
            (_, k) if nothing || k.ends_with("EpochSeconds") || k.ends_with("Version") => {}
            _ => self.keep(format!("{place}/{key}"), "unreadable_kept", Some(raw.get())),
        }
        Ok(())
    }

    /// Program ticks. The key is `program|block|item|day`; the oldest format holds just true or false.
    fn marks(&mut self, key: &str, raw: &RawValue) -> Result<(), Refused> {
        let marks: Obj = if raw.get() == "null" { Obj::new() } else { serde_json::from_str(raw.get()).map_err(|_| BAD)? };
        let counted = if key == "completionState" { "program_completions" } else { "program_completions_old_format" };
        for (i, (id, v)) in marks.iter().enumerate() {
            let parts: Vec<&str> = id.rsplitn(4, '|').collect();
            let [day, item, block, program] = parts[..] else {
                self.count(counted, 1);
                self.keep(format!("{counted} {}", i + 1), "unreadable_kept", Some(&json!({id: v}).to_string()));
                continue;
            };
            // The newer format wins where both have a tick.
            if counted.ends_with("old_format") && self.seen.contains_key(&("program_mark", usable_id(id))) {
                self.count(counted, 1);
                self.keep(format!("{counted} {}", i + 1), "same_in_both", None);
                continue;
            }
            let mut e = v.as_object().cloned().unwrap_or_else(|| json!({"done": v}).as_object().cloned().unwrap_or_default());
            for (k, v) in [("id", id.as_str()), ("date", day), ("programId", program), ("blockId", block), ("item", item)] {
                e.insert(k.into(), json!(v));
            }
            let raw = RawValue::from_string(Value::Object(e).to_string()).map_err(|_| BAD)?;
            self.entry("program_mark", counted, &raw, None, |_| {})?;
        }
        Ok(())
    }

    /// A catalog the app read from relays: only entries that differ from the built-in ones are the person's.
    pub(super) fn catalog(&mut self, key: &str, raw: &RawValue) -> Result<(), Refused> {
        let (rtype, name, counted) = match key {
            "weight" => ("exercise", "exercises", "relay_catalog_exercises"),
            "stretch" => ("stretch", "stretches", "relay_catalog_stretches"),
            _ => ("cardio_activity", "activities", "relay_catalog_activities"),
        };
        let mut o = object(raw).ok_or(BAD)?;
        for (i, e) in take(&mut o, name).map_or(Some(vec![]), |l| list(&l)).ok_or(BAD)?.iter().enumerate() {
            let id = serde_json::from_str::<Value>(e.get()).ok().and_then(|v| v["id"].as_str().map(usable_id)).unwrap_or_default();
            // The person's own copy, already read, says more than the catalog's.
            if self.seen.contains_key(&(rtype, id)) {
                self.count(counted, 1);
                self.keep(format!("{counted} {}", i + 1), "same_in_both", None);
                continue;
            }
            self.entry(rtype, counted, e, None, |_| {})?;
        }
        Ok(())
    }

    pub(super) fn day_log(&mut self, place: &str, key: &str, raw: &RawValue) -> Result<(), Refused> {
        let mut day = object(raw).ok_or(BAD)?;
        let date: String = take(&mut day, "date").and_then(|d| serde_json::from_str(d.get()).ok()).ok_or(BAD)?;
        let lists: &[(&str, &'static str, &'static str)] = match (place.split('/').next().unwrap_or(""), key) {
            ("erv_weight_training", _) => &[("workouts", "weight_workout", "weight_workouts")],
            ("erv_cardio", _) => &[("sessions", "cardio_session", "cardio_sessions")],
            ("erv_stretching", _) => &[("sessions", "stretch_session", "stretch_sessions")],
            ("erv_heat_cold", "saunaLogs") => &[("sessions", "heat_cold_session", "sauna_sessions")],
            ("erv_heat_cold", _) => &[("sessions", "heat_cold_session", "cold_plunge_sessions")],
            ("erv_light_therapy", _) => &[("sessions", "light_session", "light_sessions")],
            _ => &[("routineRuns", "supplement_log", "supplement_routine_runs"), ("adHocIntakes", "supplement_log", "supplement_single_intakes")],
        };
        for (name, rtype, counted) in lists {
            let entries = take(&mut day, name).map_or(Some(vec![]), |l| list(&l)).ok_or(BAD)?;
            // The exporter's days are those of the logs, with or without entries in them.
            self.day(counted, &date);
            for e in &entries {
                self.entry(rtype, counted, e, Some(&date), |o| match *counted {
                    "sauna_sessions" => drop(o.insert("mode".into(), json!("SAUNA"))),
                    "cold_plunge_sessions" => drop(o.insert("mode".into(), json!("COLD_PLUNGE"))),
                    "supplement_routine_runs" => drop(o.insert("kind".into(), json!("routine"))),
                    "supplement_single_intakes" => {
                        let mut whole = Obj::new();
                        for k in ["id", "date"] {
                            if let Some(v) = if k == "date" { o.shift_remove(k) } else { o.get(k).cloned() } {
                                whole.insert(k.into(), v);
                            }
                        }
                        whole.insert("kind".into(), json!("single"));
                        whole.insert("takenAtEpochSeconds".into(), o.get("takenAtEpochSeconds").cloned().unwrap_or(Value::Null));
                        let intake = std::mem::replace(o, whole);
                        o.insert("stepIntakes".into(), json!([intake]));
                    }
                    _ => {}
                })?;
            }
        }
        if let Some(m) = take(&mut day, "deletedSessionIds") {
            self.markers("heat_cold_session", &m)?;
        }
        for (k, v) in day.iter().filter(|(_, v)| !matches!(v.get(), "null" | "[]" | "{}")) {
            self.keep(format!("{place}/{key}/{date}/{k}"), "unreadable_kept", Some(v.get()));
        }
        Ok(())
    }

    /// Put a recording in a file of its own, as the phone will: gzip of the text as it was stored.
    fn recording(&mut self, role: &'static str, text: &str) -> Result<Detail, Refused> {
        let facts = files::facts(role, text.as_bytes()).ok_or("a recording holds something that isn't a point")?;
        if text.len() > files::MAX_DETAIL {
            return Err("a recording is too large");
        }
        let mut gz = flate2::write::GzEncoder::new(vec![], flate2::Compression::default());
        let gz = gz.write_all(text.as_bytes()).and_then(|()| gz.finish()).map_err(|_| "no room")?;
        let sha = sha256_hex(&gz);
        std::fs::write(detail_path(self.dir, &sha), gz).map_err(|_| "no room")?;
        Ok(Detail { role, sha256: Some(sha), content_sha256: Some(sha256_hex(text.as_bytes())), count: facts.count, app_id: None, added: None })
    }

    /// Take the samples out of a heart rate object. Returns the rest, and the recording if there is one.
    fn heart_rate(&mut self, raw: &RawValue) -> Result<(Obj, Option<Detail>), Refused> {
        let mut o = object(raw).ok_or(BAD)?;
        let samples = take(&mut o, "samples").filter(|s| s.get() != "[]");
        let file = samples.map(|s| self.recording("heart_rate", &format!(r#"{{"samples":{}}}"#, s.get()))).transpose()?;
        Ok((plain(o).ok_or(BAD)?, file.filter(|f| f.count > 0)))
    }

    pub(super) fn entry(
        &mut self,
        rtype: &'static str,
        counted: &'static str,
        raw: &RawValue,
        date: Option<&str>,
        shape: impl FnOnce(&mut Obj),
    ) -> Result<(), Refused> {
        self.count(counted, 1);
        let n = self.out.counts[counted] as usize - 1;
        let Some(mut o) = object(raw) else {
            self.keep(format!("{counted} {}", n + 1), "unreadable_kept", Some(raw.get()));
            return Ok(());
        };
        let mut files = vec![];
        let mut heart = None;
        if let Some(hr) = take(&mut o, "heartRate") {
            let (rest, file) = self.heart_rate(&hr)?;
            if let Some(f) = &file {
                self.count("hr_records", 1);
                self.count("hr_samples", f.count as u64);
            }
            files.extend(file);
            heart = Some(rest);
        }
        if rtype == "cardio_session" {
            if let Some(track) = take(&mut o, "gpsTrack") {
                let f = self.recording("gps", track.get())?;
                if f.count > 0 {
                    self.count("gps_tracks", 1);
                    self.count("gps_points", f.count as u64);
                }
                files.push(f);
            }
        }
        let mut link = None;
        if let Some(l) = take(&mut o, "workoutLink") {
            let mut l = object(&l).ok_or(BAD)?;
            let run = l.iter().find(|(k, _)| k == "sessionId").and_then(|(_, v)| serde_json::from_str::<String>(v.get()).ok()).ok_or(BAD)?;
            if let Some(hr) = take(&mut l, "sessionHeartRate") {
                let (summary, file) = self.heart_rate(&hr)?;
                if let Some(f) = file {
                    self.count("hr_whole_workout_copies", 1);
                    self.count("hr_whole_workout_samples", f.count as u64);
                    self.out.run_heart_rates.push(RunHeartRate { run: usable_id(&run), summary, file: f });
                }
            }
            link = Some(plain(l).ok_or(BAD)?);
        }
        let mut entry = plain(o).ok_or(BAD)?;
        // Worked out again by the clients.
        if rtype == "exercise" {
            entry.shift_remove("sessionSummaries");
        }
        if let Some(h) = heart {
            entry.insert("heartRate".into(), Value::Object(h));
        }
        if rtype == "body_day" {
            files.extend(self.photos_of(&mut entry));
        }
        let int = |k: &str| entry.get(k).and_then(Value::as_i64).filter(|n| *n > 0);
        let modified = int("lastModifiedEpochSeconds").or_else(|| int("updatedAtEpochSeconds"));
        let first = ["createdAtEpochSeconds", "startedAtEpochSeconds", "startEpochSeconds", "loggedAtEpochSeconds", "takenAtEpochSeconds", "generatedAtEpochSeconds"];
        let created = first.iter().find_map(|k| int(k)).or(modified);

        let own = entry.get("id").and_then(Value::as_str).filter(|s| !s.trim().is_empty()).map(str::to_string);
        let day_of = |e: &Obj, k: &str| e.get(k).and_then(Value::as_str).map(str::to_string);
        let id = match rtype {
            "training_profile" => "me".into(),
            "body_day" => format!("day-{}", day_of(&entry, "date").ok_or(BAD)?),
            "coach_review" if counted == "coach_weekly_reviews" || entry.get("kind") == Some(&json!("weekly")) => {
                entry.insert("kind".into(), json!("weekly"));
                format!("week-{}", day_of(&entry, "weekStart").ok_or(BAD)?)
            }
            "coach_review" => format!("review-{}", created.unwrap_or(0)),
            "reminder" => entry.get("routineId").and_then(Value::as_str).ok_or(BAD)?.to_string(),
            _ => match own.or_else(|| catalogs::legacy_id(rtype, &Value::Object(entry.clone()))) {
                Some(id) => id,
                // What today's merge compares a single intake by, when it has no id.
                None => sha256_hex(format!("{}\0{}", date.unwrap_or(""), sorted(&Value::Object(entry.clone()))).as_bytes()),
            },
        };
        if let Some(d) = date {
            entry.insert("date".into(), json!(d));
        }
        if rtype == "unified_session" {
            let at = entry.get("startedAtEpochSeconds").and_then(Value::as_i64);
            let day = at.and_then(super::map::time_of).map(|t| t[..10].to_string());
            entry.entry("date").or_insert(json!(day));
        }
        if rtype == "goal" {
            let on = self.selected_goals.as_ref().is_none_or(|s| s.contains(&id));
            entry.insert("selected".into(), json!(on));
        }
        shape(&mut entry);
        if matches!(counted, "fasts" | "unified_sessions") {
            if let Some(d) = entry.get("startedAtEpochSeconds").and_then(Value::as_i64).and_then(super::map::time_of) {
                self.day(counted, &d[..10]);
            }
        }
        if matches!(counted, "body_tracker_days" | "standard_results") {
            if let Some(d) = day_of(&entry, "date") {
                self.day(counted, &d);
            }
        }

        let mut id = usable_id(&id);
        let times = self.seen.entry((rtype, id.clone())).or_default();
        *times += 1;
        if *times > 1 {
            id = format!("{id}~{times}");
        }
        let mut whole = entry.clone();
        whole.insert("files".into(), files.iter().map(|f| json!([f.role, f.content_sha256, f.app_id])).collect());
        whole.insert("link".into(), json!(link));
        let hash = sha256_hex(sorted(&Value::Object(whole)).to_string().as_bytes());
        self.out.items.push(Item { rtype, counted, n: n + 1, app_id: id, entry, files, link, hash, created, modified, seen: self.seen_at, note: self.note });
        Ok(())
    }

    /// The photos a body day lists. One the export couldn't read is a file that is missing.
    fn photos_of(&mut self, entry: &mut Obj) -> Vec<Detail> {
        if entry.get("weightKg").is_some_and(|w| !w.is_null()) {
            self.count("body_weights", 1);
        }
        let Some(Value::Array(list)) = entry.shift_remove("photos") else { return vec![] };
        self.count("body_photos", list.len() as u64);
        list.iter()
            .filter_map(|p| {
                let id = p["id"].as_str()?;
                let sha = self.photos.get(id).cloned();
                Some(Detail { role: "photo", sha256: sha.clone(), content_sha256: sha, count: 0, app_id: Some(id.into()), added: p["addedAtEpochSeconds"].as_i64() })
            })
            .collect()
    }
}
