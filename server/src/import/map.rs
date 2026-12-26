//! What each phone entry becomes (SCHEMA §8.4). One table says it in both directions: `row` makes
//! the record, and `rebuild` makes the phone's entry again from the record, which is how a test
//! proves that nothing was lost (INVARIANTS H5).
//!
//! What a record has no field for is kept under its own name when that name is free, and otherwise
//! under `imported`.

use serde_json::{json, Map, Value};

use homebrew_server::records::RecordType;

type Obj = Map<String, Value>;

/// Where values go when their own name is taken, or they don't fit the field.
pub const IMPORTED: &str = "imported";

/// How a value is carried over.
#[derive(Clone, Copy, PartialEq)]
enum How {
    Same,
    /// Unix seconds to a UTC time.
    Utc,
    /// The object `{"a": …}` whose keys are spread over the entry (equipment's details).
    Rest,
    /// The whole entry.
    Whole,
}
use How::*;

/// `(the phone's key, the record's field, how)`.
type Pair = (&'static str, &'static str, How);

const fn same(from: &'static str, to: &'static str) -> Pair {
    (from, to, Same)
}
const fn utc(from: &'static str, to: &'static str) -> Pair {
    (from, to, Utc)
}

const ID: Pair = same("id", "");
const DATE: Pair = same("date", "date");
const NAME: Pair = same("name", "name");
const NOTES: Pair = same("notes", "notes");
const ACTIVITY: Pair = same("activity", "activity");
const MODALITY: Pair = same("modality", "modality");
const TREADMILL: Pair = same("treadmill", "treadmill");
const ROUTINE_ID: Pair = same("routineId", "routine_id");
const ROUTINE_NAME: Pair = same("routineName", "routine_name");
const LOGGED: Pair = utc("loggedAtEpochSeconds", "logged_utc");

fn pairs(rtype: &str) -> &'static [Pair] {
    match rtype {
        "exercise" => const { &[
            ID, NAME, same("muscleGroup", "muscle_group"), same("pushOrPull", "push_or_pull"), same("equipment", "equipment"),
            same("exercisePackId", "exercise_pack_id"), same("hiitCapable", "hiit_capable"), same("timePerSetCapable", "time_per_set_capable"),
            same("repPerSetCapable", "rep_per_set_capable"),
        ] },
        "stretch" => const { &[
            ID, NAME, same("category", "category"), same("requiresBothSides", "requires_both_sides"), same("defaultHoldSeconds", "default_hold_seconds"),
            same("procedure", "procedure"), same("targetBodyParts", "target_body_parts"), same("muscleGroups", "muscle_groups"),
        ] },
        // The person's own have `name` and `optionalMet`; the catalog's have the others.
        "cardio_activity" => const { &[
            ID, NAME, same("displayName", "name"), same("optionalMet", "optional_met"), same("section", "section"),
            same("offersHiitIntervalTemplate", "offers_hiit_interval_template"), same("supportsTreadmillModality", "supports_treadmill_modality"),
        ] },
        "workout" => const { &[ID, NAME, same("description", "description"), same("sourceLabel", "source_label"), same("tags", "tags"), same("segments", "segments")] },
        "program" => const { &[ID, NAME, same("description", "description"), same("sourceLabel", "source_label"), same("weeklySchedule", "weekly_schedule")] },
        "program_mark" => const { &[ID, DATE, same("programId", "program_id"), same("blockId", "block_id"), same("item", "item"), same("done", "done")] },
        "weight_routine" => const { &[ID, NAME, same("exerciseIds", "exercise_ids"), NOTES] },
        "cardio_routine" => const { &[
            ID, NAME, ACTIVITY, MODALITY, TREADMILL, same("targetDurationMinutes", "target_duration_minutes"), same("steps", "steps"),
            same("repeatDays", "repeat_days"), NOTES,
        ] },
        "cardio_quick_launch" => const { &[
            ID, NAME, ACTIVITY, MODALITY, TREADMILL, same("timerMode", "timer_mode"), same("countDownMinutes", "count_down_minutes"),
            same("outdoorPaceSpeed", "outdoor_pace_speed"), same("outdoorPaceSpeedUnit", "outdoor_pace_speed_unit"), same("defaultRuckLoadKg", "default_ruck_load_kg"),
        ] },
        "stretch_routine" => const { &[
            ID, NAME, same("stretchIds", "stretch_ids"), same("holdSecondsPerStretch", "hold_seconds_per_stretch"),
            same("holdSecondsByStretchId", "hold_seconds_by_stretch"), same("gapSeconds", "gap_seconds"), same("settleAndRest", "settle_and_rest"),
        ] },
        "weight_workout" => const { &[
            ID, DATE, same("source", "source"), utc("startedAtEpochSeconds", "started_utc"), utc("finishedAtEpochSeconds", "finished_utc"),
            same("durationSeconds", "duration_seconds"), ROUTINE_ID, ROUTINE_NAME, same("entries", "entries"), same("estimatedKcal", "estimated_kcal"),
            same("heartRate", "heart_rate"), same("heartRateExerciseSegments", "heart_rate_exercise_segments"),
        ] },
        "cardio_session" => const { &[
            ID, DATE, ACTIVITY, MODALITY, TREADMILL, same("source", "source"), utc("startEpochSeconds", "started_utc"), utc("endEpochSeconds", "ended_utc"),
            LOGGED, same("durationMinutes", "duration_minutes"), same("distanceMeters", "distance_meters"), same("estimatedKcal", "estimated_kcal"),
            same("elevationGainMeters", "elevation_gain_meters"), same("elevationLossMeters", "elevation_loss_meters"), same("ruckLoadKg", "ruck_load_kg"),
            ROUTINE_ID, ROUTINE_NAME, same("segments", "segments"), same("splits", "splits"), same("erg", "erg"), same("heartRate", "heart_rate"),
            same("routeImageUrl", "route_image_url"),
        ] },
        "stretch_session" => const { &[ID, DATE, LOGGED, same("totalMinutes", "total_minutes"), ROUTINE_ID, ROUTINE_NAME, same("stretchIds", "stretch_ids")] },
        "workout_run" => const { &[
            ID, DATE, same("workoutId", "workout_id"), same("workoutName", "workout_name"), same("displayRef", "display_ref"), utc("startedAtEpochSeconds", "started_utc"),
            utc("finishedAtEpochSeconds", "finished_utc"), same("heartRate", "heart_rate"),
        ] },
        "unified_session" => const { &[
            ID, DATE, ROUTINE_ID, ROUTINE_NAME, same("displayRef", "display_ref"), utc("startedAtEpochSeconds", "started_utc"),
            utc("finishedAtEpochSeconds", "finished_utc"), same("heartRate", "heart_rate"), ("", "session", Whole),
        ] },
        "unified_routine" => const { &[ID, NAME, ("", "routine", Whole)] },
        "heat_cold_session" => const { &[
            ID, DATE, same("mode", "mode"), same("durationSeconds", "duration_seconds"), same("tempValue", "temp_value"), same("tempUnit", "temp_unit"), LOGGED,
            same("contrastId", "contrast_id"),
        ] },
        "light_device" => const { &[
            ID, NAME, same("brand", "brand"), same("deviceType", "device_type"), same("wavelengths", "wavelengths"), same("powerOutput", "power_output"),
            same("recommendedDurationMinutes", "recommended_duration_minutes"), NOTES,
        ] },
        "light_routine" => const { &[
            ID, NAME, same("timeOfDay", "time_of_day"), same("durationMinutes", "duration_minutes"), same("deviceId", "device_id"), same("repeatDays", "repeat_days"), NOTES,
        ] },
        "light_session" => const { &[ID, DATE, same("minutes", "minutes"), same("deviceId", "device_id"), same("deviceName", "device_name"), ROUTINE_ID, ROUTINE_NAME, LOGGED] },
        "supplement" => const { &[ID, NAME, same("brand", "brand"), same("dosagePlan", "dosage_plan"), NOTES, same("productId", "product_id"), same("info", "info")] },
        "supplement_routine" => const { &[ID, NAME, same("timeOfDay", "time_of_day"), same("steps", "steps"), NOTES] },
        // A single intake is made into `{kind: "single", stepIntakes: [it]}` first.
        "supplement_log" => const { &[
            ID, DATE, same("kind", "kind"), ROUTINE_ID, ROUTINE_NAME, utc("takenAtEpochSeconds", "taken_utc"), same("stepIntakes", "intakes"),
        ] },
        "fast" => const { &[
            ID, same("kind", "kind"), same("status", "status"), utc("startedAtEpochSeconds", "started_utc"), utc("targetEndEpochSeconds", "target_end_utc"),
            utc("endedAtEpochSeconds", "ended_utc"), same("targetDays", "target_days"), same("targetHours", "target_hours"), same("fastingHours", "fasting_hours"),
            same("eatingHours", "eating_hours"), same("protocolLabel", "protocol_label"), same("mood", "mood"), same("weight", "weight"), NOTES,
        ] },
        "body_day" => const { &[ID, DATE, same("weightKg", "weight_kg"), same("measurementsCm", "measurements_cm"), same("note", "note")] },
        "reminder" => const { &[
            ID, ROUTINE_ID, ROUTINE_NAME, same("enabled", "enabled"), same("hour", "hour"), same("minute", "minute"), same("frequency", "frequency"),
            same("repeatDays", "repeat_days"),
        ] },
        "goal" => const { &[ID, same("title", "title"), same("metricType", "metric_type"), same("target", "target"), same("cardioFilter", "cardio_filter"), same("selected", "selected")] },
        "equipment" => const { &[ID, NAME, same("catalogKind", "catalog_kind"), same("modalities", "modalities"), ("", "details", Rest)] },
        "training_profile" => const { &[ID, ("", "profile", Whole)] },
        "standard" => const { &[ID, NAME, same("description", "description"), same("source", "source"), same("events", "events")] },
        "standard_result" => const { &[ID, DATE, same("standardId", "standard_id"), same("eventId", "event_id"), same("value", "value"), same("note", "note")] },
        "coach_review" => const { &[
            ID, same("kind", "kind"), same("weekStart", "week_start"), same("periodLabel", "period_label"), same("periodStart", "period_start"), same("periodEnd", "period_end"),
            utc("generatedAtEpochSeconds", "generated_utc"), same("weightUnit", "weight_unit"), same("model", "model"), same("promptVersion", "prompt_version"),
            same("review", "review"), same("liftTargets", "lift_targets"),
        ] },
        _ => &[],
    }
}

/// What the app takes a missing key to mean, for the fields a record must have.
fn when_missing(rtype: &str, key: &str) -> Option<Value> {
    Some(match (rtype, key) {
        ("cardio_routine" | "cardio_quick_launch" | "cardio_session", "modality") => json!("OUTDOOR"),
        ("cardio_quick_launch", "timerMode") => json!("COUNT_UP"),
        ("cardio_session", "source") => json!("MANUAL"),
        ("stretch_session", "totalMinutes") => json!(0),
        ("light_device", "deviceType") => json!("RED_NIR"),
        ("light_routine" | "supplement_routine", "timeOfDay") => json!("MORNING"),
        ("light_routine", "durationMinutes") => json!(15),
        ("fast", "status") => json!("ACTIVE"),
        ("fast", "kind") => json!("EXTENDED"),
        ("reminder", "enabled") => json!(false),
        ("reminder", "hour") => json!(8),
        ("reminder", "minute") => json!(0),
        ("reminder", "frequency") => json!("DAILY"),
        ("equipment", "catalogKind") => json!("MANUAL"),
        ("coach_review", "kind") => json!("review"),
        ("coach_review", "review") => json!({}),
        ("supplement_log", "stepIntakes") => json!([]),
        ("program_mark", "done") => json!(false),
        _ => return None,
    })
}

pub fn time_of(epoch: i64) -> Option<String> {
    time::OffsetDateTime::from_unix_timestamp(epoch).ok().filter(|t| (1..=9999).contains(&t.year())).map(homebrew_server::clock::fmt_utc)
}

pub fn epoch_of(utc: &str) -> Option<i64> {
    homebrew_server::clock::parse_utc(utc).map(|t| t.unix_timestamp())
}

/// Keys the crate reads as something else, or drops, when a body has them.
const NOT_FREE: &[&str] = &[
    "visibility", "external_id", "expected_version", "links", "files", "remove_files", "photos_on_phone", "gpsTrack", "gps_track", "heartRate", IMPORTED,
];

/// Whether an unknown key can be kept under its own name.
fn free(rt: &RecordType, key: &str) -> bool {
    // Every name the crate gives a meaning to is in snake case or one lowercase word.
    let ours = key.chars().any(|c| c.is_ascii_uppercase());
    ours && rt.field(key).is_none() && !NOT_FREE.contains(&key)
}

/// The record's body for one entry. `entry` has its detail and links already taken out.
pub fn row(rt: &RecordType, entry: &Obj) -> Obj {
    let pairs = pairs(rt.name);
    let whole = pairs.iter().find(|p| matches!(p.2, Whole | Rest));
    let (mut body, mut imported) = (Obj::new(), Obj::new());
    for (k, v) in entry {
        let Some((_, to, how)) = pairs.iter().find(|p| p.0 == k && !p.0.is_empty()) else {
            // The whole entry, or its remaining keys, already have a field.
            if whole.is_none() {
                if free(rt, k) { &mut body } else { &mut imported }.insert(k.clone(), v.clone());
            }
            continue;
        };
        if to.is_empty() || v.is_null() {
            continue;
        }
        let value = match how {
            Utc => v.as_i64().and_then(time_of).map(Value::String),
            _ => Some(v.clone()),
        };
        match value {
            Some(v) if !body.contains_key(*to) => {
                body.insert((*to).into(), v);
            }
            _ => {
                imported.insert(k.clone(), v.clone());
            }
        }
    }
    for (from, to, _) in pairs.iter().filter(|p| !p.0.is_empty() && !p.1.is_empty()) {
        if !body.contains_key(*to) {
            if let Some(v) = when_missing(rt.name, from) {
                body.insert((*to).into(), v);
            }
        }
    }
    match whole {
        Some((_, to, Whole)) => {
            body.insert((*to).into(), Value::Object(entry.clone()));
        }
        Some((_, to, _)) => {
            let rest: Obj = entry.iter().filter(|(k, _)| !pairs.iter().any(|p| p.0 == *k)).map(|(k, v)| (k.clone(), v.clone())).collect();
            body.insert((*to).into(), Value::Object(rest));
        }
        None => {}
    }
    if !imported.is_empty() {
        body.insert(IMPORTED.into(), Value::Object(imported));
    }
    body
}

/// The phone's entry again, from the record's fields and what it kept beside them. `id` is the
/// record's app id. Keys that were null or missing are left out.
pub fn rebuild(rt: &RecordType, id: &str, fields: &Obj, kept: &Obj) -> Obj {
    let pairs = pairs(rt.name);
    if let Some((_, from, _)) = pairs.iter().find(|p| p.2 == Whole) {
        return fields.get(*from).and_then(Value::as_object).cloned().unwrap_or_default();
    }
    let mut out = Obj::new();
    let mut taken = vec![];
    for (key, field, how) in pairs {
        if field.is_empty() {
            out.insert((*key).into(), json!(id));
            continue;
        }
        let Some(v) = fields.get(*field).filter(|v| !v.is_null()) else { continue };
        match how {
            Rest => out.extend(v.as_object().cloned().unwrap_or_default()),
            // Two keys may lead to one field; the first is the usual one.
            _ if taken.contains(field) => {}
            Utc => {
                taken.push(field);
                out.insert((*key).into(), json!(v.as_str().and_then(epoch_of)));
            }
            _ => {
                taken.push(field);
                out.insert((*key).into(), v.clone());
            }
        }
    }
    for (k, v) in kept {
        match (k.as_str(), v) {
            (IMPORTED, Value::Object(o)) => out.extend(o.clone()),
            _ => {
                out.insert(k.clone(), v.clone());
            }
        }
    }
    out
}

/// A value with what says nothing taken out: null, empty text, empty lists and objects.
fn bare(v: &Value) -> Option<Value> {
    match v {
        Value::Null => None,
        Value::String(s) if s.is_empty() => None,
        Value::Array(a) if a.is_empty() => None,
        Value::Array(a) => Some(Value::Array(a.iter().map(|v| bare(v).unwrap_or(Value::Null)).collect())),
        Value::Object(o) => {
            // The app works `load` out when it publishes a heart rate summary.
            let o: Obj = o.iter().filter(|(k, _)| *k != "load").filter_map(|(k, v)| Some((k.clone(), bare(v)?))).collect();
            (!o.is_empty()).then_some(Value::Object(o))
        }
        Value::Number(n) => Some(n.as_f64().map_or_else(|| v.clone(), |f| json!(f))),
        v => Some(v.clone()),
    }
}

/// Fields a relay copy never has in full. They always come from the phone.
pub const REDUCED: &[&str] = &["gpsTrack", "heartRate", "heartRateExerciseSegments", "photos", "workoutLink", "sessionSummaries"];

/// The fields where a relay copy really says something else. What it only lacks isn't a difference,
/// and neither is a default that one copy leaves out (SCHEMA §8.3).
pub fn differing(rtype: &str, phone: &Obj, relay: &Obj) -> Vec<String> {
    let said = |o: &Obj, k: &str| o.get(k).and_then(bare).or_else(|| bare(&when_missing(rtype, k)?));
    let all: Vec<String> = relay.keys().filter(|k| !REDUCED.contains(&k.as_str()) && said(phone, k) != said(relay, k)).cloned().collect();
    // Saved again, with nothing changed but the time.
    if all.iter().all(|k| ["lastModifiedEpochSeconds", "updatedAtEpochSeconds"].contains(&k.as_str())) { vec![] } else { all }
}

/// The phone's entry with a newer relay copy's values, keeping all that only the phone has.
pub fn merged(phone: &Obj, relay: &Obj) -> Obj {
    let mut out = phone.clone();
    out.extend(relay.iter().filter(|(k, _)| !REDUCED.contains(&k.as_str())).map(|(k, v)| (k.clone(), v.clone())));
    out
}

/// Whether an entry is one of the apps' built-in ones, unchanged.
pub fn built_in(rtype: &str, id: &str, entry: &Obj) -> bool {
    let Some(Value::Object(ours)) = crate::catalogs::entry(rtype, id) else { return false };
    let falsy = |v: &Value| v == &json!(false);
    let same = |a: &Obj, b: &Obj| a.iter().all(|(k, v)| bare(v) == b.get(k).and_then(bare) || (falsy(v) && !b.contains_key(k)));
    same(entry, ours) && same(ours, entry)
}
