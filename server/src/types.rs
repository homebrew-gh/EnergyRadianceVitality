//! The 32 record types (SCHEMA.md §2), who may see them (§1.6) and their rules (§1.3, §1.5).

use rusqlite::types::Value as SqlValue;
use rusqlite::{params, Transaction};
use serde_json::{json, Map, Value};

use homebrew_server::auth::Caller;
use homebrew_server::records::{CardParts, Field, Kind, Record, RecordHooks, RecordType, Write, WriteCtx};
use homebrew_server::{ApiError, ApiResult, State};



use crate::files;

/// Names a person types, and labels the apps make.
const NAME: Kind = Kind::Text(200);
const LABEL: Kind = Kind::Text(500);
/// The app id of another record, or a catalog id (SCHEMA §1.3). Never checked against anything.
const APP_ID: Kind = Kind::Text(200);
/// A word from a fixed list the apps may add to.
const WORD: Kind = Kind::Text(60);
const LONG: Kind = Kind::LongText(20_000);
const COUNT: Kind = Kind::Int { min: 0, max: 1_000_000_000 };
const NUMBER: Kind = Kind::Real { min: -1e12, max: 1e12 };

const MIB: usize = 1024 * 1024;

/// Types whose records can be shared, one by one (SCHEMA §1.6). Every other type is only its owner's.
pub const SHAREABLE: &[&str] = &[
    "exercise", "stretch", "cardio_activity", "workout", "program", "weight_routine", "cardio_routine", "cardio_quick_launch", "stretch_routine",
    "workout_run", "weight_workout", "cardio_session", "stretch_session", "equipment",
];

/// Recorded workouts: shared without their route and heart rate unless the owner includes them.
pub const RECORDED: &[&str] = &["workout_run", "weight_workout", "cardio_session", "stretch_session"];

/// The old Unified Workouts: only the importer and the owner's phone write them, once each.
pub const HISTORY: &[&str] = &["unified_session", "unified_routine"];

/// Types with a day: they take `from=` and `to=` and list newest first (SCHEMA §3.1).
pub const DATED: &[&str] = &[
    "program_mark", "workout_run", "weight_workout", "cardio_session", "stretch_session", "unified_session", "heat_cold_session", "light_session",
    "supplement_log", "body_day", "standard_result",
];

fn f(name: &'static str, kind: Kind) -> Field {
    Field::new(name, kind)
}
fn req(name: &'static str, kind: Kind) -> Field {
    Field::new(name, kind).required()
}
/// Never NULL: takes this value when none is sent.
fn def(name: &'static str, kind: Kind, v: Value) -> Field {
    Field::new(name, kind).required().default(v)
}
/// Text that may be empty but is never NULL. `derive` turns a sent `null` into `""`.
fn text(name: &'static str, kind: Kind) -> Field {
    Field::new(name, kind).default(json!(""))
}
fn flag(name: &'static str, on: bool) -> Field {
    def(name, Kind::Bool, json!(on))
}
fn list(name: &'static str, column: &'static str) -> Field {
    Field::list(name, column).required()
}
fn object(name: &'static str, column: &'static str) -> Field {
    Field::new(name, Kind::JsonObject).column(column)
}
fn date() -> Field {
    req("date", Kind::Date)
}
fn utc(name: &'static str) -> Field {
    f(name, Kind::Timestamp)
}
/// Where a session came from: the routine, the workout it was part of, or the old unified one.
fn came_from() -> Vec<Field> {
    ["run_id", "run_segment_id", "run_item_id", "unified_session_id", "unified_block_id"].map(|n| f(n, APP_ID)).into()
}

fn rt(name: &'static str, plural: &'static str, table: &'static str, fields: Vec<Field>) -> RecordType {
    let r = RecordType::new(name, plural, table, fields).hooks(Hooks { t: name });
    let r = if DATED.contains(&name) { r.order_by("date", true) } else { r };
    if SHAREABLE.contains(&name) { r.private_by_default() } else { r.always_private() }
}

/// Every ERV record type, in SCHEMA §2's order.
pub fn record_types() -> Vec<RecordType> {
    let with = |mut a: Vec<Field>, b: Vec<Field>| {
        a.extend(b);
        a
    };
    vec![
        rt(
            "exercise",
            "exercises",
            "exercises",
            vec![
                req("name", NAME),
                text("muscle_group", LABEL),
                req("push_or_pull", Kind::Enum(&["push", "pull"])),
                req("equipment", Kind::Enum(&["barbell", "dumbbell", "kettlebell", "machine", "other"])),
                f("exercise_pack_id", APP_ID),
                flag("hiit_capable", false),
                flag("time_per_set_capable", false),
                flag("rep_per_set_capable", true),
                flag("overrides_catalog", false),
            ],
        )
        .order_by("name", false),
        rt(
            "stretch",
            "stretches",
            "stretches",
            vec![
                req("name", NAME),
                def("category", LABEL, json!("other")),
                flag("requires_both_sides", false),
                f("default_hold_seconds", COUNT),
                text("procedure", LONG),
                list("target_body_parts", "target_body_parts_json"),
                list("muscle_groups", "muscle_groups_json"),
                flag("overrides_catalog", false),
            ],
        )
        .order_by("name", false),
        rt(
            "cardio_activity",
            "cardio-activities",
            "cardio_activities",
            vec![
                req("name", NAME),
                f("optional_met", NUMBER),
                f("section", WORD),
                flag("offers_hiit_interval_template", false),
                flag("supports_treadmill_modality", false),
                flag("overrides_catalog", false),
            ],
        )
        .order_by("name", false),
        rt(
            "workout",
            "workouts",
            "workouts",
            vec![req("name", NAME), f("description", LONG), f("source_label", LABEL), list("tags", "tags_json"), list("segments", "segments_json").max_json(MIB)],
        )
        .order_by("name", false),
        rt(
            "program",
            "programs",
            "programs",
            vec![req("name", NAME), f("description", LONG), f("source_label", LABEL), list("weekly_schedule", "weekly_schedule_json").max_json(MIB)],
        )
        .order_by("name", false),
        rt(
            "program_mark",
            "program-marks",
            "program_marks",
            vec![date(), req("program_id", APP_ID), req("block_id", APP_ID), req("item", WORD), req("done", Kind::Bool)],
        )
        .filters(&["program_id"]),
        rt(
            "weight_routine",
            "weight-routines",
            "weight_routines",
            vec![req("name", NAME), list("exercise_ids", "exercise_ids_json"), f("notes", LONG)],
        )
        .order_by("name", false),
        rt(
            "cardio_routine",
            "cardio-routines",
            "cardio_routines",
            vec![
                req("name", NAME),
                object("activity", "activity_json").required(),
                req("modality", WORD),
                object("treadmill", "treadmill_json"),
                f("target_duration_minutes", COUNT),
                list("steps", "steps_json"),
                list("repeat_days", "repeat_days_json"),
                text("notes", LONG),
            ],
        )
        .order_by("name", false),
        rt(
            "cardio_quick_launch",
            "cardio-quick-launches",
            "cardio_quick_launches",
            vec![
                req("name", NAME),
                object("activity", "activity_json").required(),
                req("modality", WORD),
                object("treadmill", "treadmill_json"),
                req("timer_mode", WORD),
                f("count_down_minutes", COUNT),
                f("outdoor_pace_speed", NUMBER),
                f("outdoor_pace_speed_unit", WORD),
                f("default_ruck_load_kg", NUMBER),
            ],
        )
        .order_by("name", false),
        rt(
            "stretch_routine",
            "stretch-routines",
            "stretch_routines",
            vec![
                req("name", NAME),
                list("stretch_ids", "stretch_ids_json"),
                def("hold_seconds_per_stretch", COUNT, json!(30)),
                object("hold_seconds_by_stretch", "hold_seconds_by_stretch_json").required().default(json!({})),
                f("gap_seconds", COUNT),
                flag("settle_and_rest", false),
            ],
        )
        .order_by("name", false),
        rt(
            "workout_run",
            "workout-runs",
            "workout_runs",
            vec![
                date(),
                req("workout_id", APP_ID),
                f("workout_name", LABEL),
                req("display_ref", LABEL),
                utc("started_utc"),
                utc("finished_utc"),
                object("workout_snapshot", "workout_snapshot_json").max_json(MIB),
                object("heart_rate", "heart_rate_json"),
                flag("share_detail", false),
            ],
        )
        .filters(&["workout_id"]),
        rt(
            "weight_workout",
            "weight-workouts",
            "weight_workouts",
            with(
                vec![
                    date(),
                    req("source", Kind::Enum(&["LIVE", "MANUAL", "IMPORTED"])),
                    utc("started_utc"),
                    utc("finished_utc"),
                    f("duration_seconds", COUNT),
                    f("routine_id", APP_ID),
                    f("routine_name", LABEL),
                    list("entries", "entries_json").max_json(MIB),
                    f("estimated_kcal", NUMBER),
                    object("heart_rate", "heart_rate_json"),
                    list("heart_rate_exercise_segments", "heart_rate_exercise_segments_json"),
                    flag("share_detail", false),
                ],
                came_from(),
            ),
        )
        .filters(&["run_id", "routine_id"]),
        rt(
            "cardio_session",
            "cardio-sessions",
            "cardio_sessions",
            with(
                vec![
                    date(),
                    object("activity", "activity_json").required(),
                    f("activity_label", LABEL).derived(),
                    req("modality", WORD),
                    object("treadmill", "treadmill_json"),
                    req("source", Kind::Enum(&["MANUAL", "DURATION_TIMER", "IMPORTED"])),
                    utc("started_utc"),
                    utc("ended_utc"),
                    req("logged_utc", Kind::Timestamp),
                    req("duration_minutes", COUNT),
                    f("distance_meters", NUMBER),
                    f("estimated_kcal", NUMBER),
                    f("elevation_gain_meters", NUMBER),
                    f("elevation_loss_meters", NUMBER),
                    f("ruck_load_kg", NUMBER),
                    f("routine_id", APP_ID),
                    f("routine_name", LABEL),
                    list("segments", "segments_json").max_json(MIB / 4),
                    list("splits", "splits_json").max_json(MIB / 4),
                    object("erg", "erg_json"),
                    object("heart_rate", "heart_rate_json"),
                    f("route_image_url", Kind::Text(2000)),
                    flag("share_detail", false),
                ],
                came_from(),
            ),
        )
        .filters(&["run_id", "routine_id"]),
        rt(
            "stretch_session",
            "stretch-sessions",
            "stretch_sessions",
            with(
                vec![
                    date(),
                    req("logged_utc", Kind::Timestamp),
                    req("total_minutes", COUNT),
                    f("routine_id", APP_ID),
                    f("routine_name", LABEL),
                    list("stretch_ids", "stretch_ids_json"),
                ],
                came_from(),
            ),
        )
        .filters(&["run_id", "routine_id"]),
        // History only: the importer or the owner's phone writes them, and a person may delete them.
        rt(
            "unified_session",
            "unified-sessions",
            "unified_sessions",
            vec![
                date(),
                req("routine_id", APP_ID),
                text("routine_name", LABEL),
                text("display_ref", LABEL),
                req("started_utc", Kind::Timestamp),
                utc("finished_utc"),
                object("session", "session_json").required().max_json(MIB),
                object("heart_rate", "heart_rate_json"),
            ],
        )
        .only_operations(&[Write::Create, Write::Edit]),
        rt("unified_routine", "unified-routines", "unified_routines", vec![req("name", LABEL), object("routine", "routine_json").required().max_json(MIB)])
            .order_by("name", false)
            .only_operations(&[Write::Create, Write::Edit]),
        rt(
            "heat_cold_session",
            "heat-cold-sessions",
            "heat_cold_sessions",
            vec![
                date(),
                req("mode", Kind::Enum(&["SAUNA", "COLD_PLUNGE"])),
                req("duration_seconds", COUNT),
                f("temp_value", NUMBER),
                f("temp_unit", WORD),
                req("logged_utc", Kind::Timestamp),
                f("contrast_id", APP_ID),
            ],
        )
        .filters(&["mode"]),
        rt(
            "light_device",
            "light-devices",
            "light_devices",
            vec![
                req("name", NAME),
                text("brand", LABEL),
                req("device_type", WORD),
                text("wavelengths", LABEL),
                text("power_output", LABEL),
                f("recommended_duration_minutes", COUNT),
                text("notes", LONG),
            ],
        )
        .order_by("name", false),
        rt(
            "light_routine",
            "light-routines",
            "light_routines",
            vec![
                req("name", NAME),
                req("time_of_day", WORD),
                req("duration_minutes", COUNT),
                f("device_id", APP_ID),
                list("repeat_days", "repeat_days_json"),
                text("notes", LONG),
            ],
        )
        .order_by("name", false),
        rt(
            "light_session",
            "light-sessions",
            "light_sessions",
            vec![
                date(),
                req("minutes", COUNT),
                f("device_id", APP_ID),
                f("device_name", LABEL),
                f("routine_id", APP_ID),
                f("routine_name", LABEL),
                req("logged_utc", Kind::Timestamp),
            ],
        ),
        rt(
            "supplement",
            "supplements",
            "supplements",
            vec![
                req("name", NAME),
                text("brand", LABEL),
                object("dosage_plan", "dosage_plan_json").required().default(json!({})),
                text("notes", LONG),
                f("product_id", APP_ID),
                object("info", "info_json"),
            ],
        )
        .order_by("name", false),
        rt(
            "supplement_routine",
            "supplement-routines",
            "supplement_routines",
            vec![req("name", NAME), req("time_of_day", WORD), list("steps", "steps_json"), text("notes", LONG)],
        )
        .order_by("name", false),
        rt(
            "supplement_log",
            "supplement-logs",
            "supplement_logs",
            vec![
                date(),
                req("kind", Kind::Enum(&["routine", "single"])),
                f("routine_id", APP_ID),
                f("routine_name", LABEL),
                utc("taken_utc"),
                f("intakes", Kind::JsonList).column("intakes_json").required(),
            ],
        ),
        rt(
            "fast",
            "fasts",
            "fasts",
            vec![
                req("kind", Kind::Enum(&["EXTENDED", "INTERMITTENT"])),
                req("status", Kind::Enum(&["ACTIVE", "COMPLETED", "CANCELLED"])),
                req("started_utc", Kind::Timestamp),
                req("target_end_utc", Kind::Timestamp),
                utc("ended_utc"),
                def("target_days", COUNT, json!(0)),
                def("target_hours", COUNT, json!(0)),
                def("fasting_hours", COUNT, json!(0)),
                def("eating_hours", COUNT, json!(0)),
                text("protocol_label", LABEL),
                f("mood", WORD),
                text("weight", LABEL),
                text("notes", LONG),
            ],
        )
        .filters(&["status", "kind"])
        .order_by("started_utc", true),
        rt(
            "body_day",
            "body-days",
            "body_days",
            vec![
                date(),
                f("weight_kg", NUMBER),
                object("measurements_cm", "measurements_cm_json").required().default(json!({})),
                text("note", LONG),
            ],
        ),
        rt(
            "reminder",
            "reminders",
            "reminders",
            vec![
                req("routine_id", APP_ID),
                text("routine_name", LABEL),
                req("enabled", Kind::Bool),
                req("hour", Kind::Int { min: 0, max: 23 }),
                req("minute", Kind::Int { min: 0, max: 59 }),
                req("frequency", WORD),
                list("repeat_days", "repeat_days_json"),
            ],
        )
        .order_by("routine_name", false),
        rt(
            "goal",
            "goals",
            "goals",
            vec![req("title", NAME), req("metric_type", WORD), req("target", COUNT), def("cardio_filter", WORD, json!("any")), flag("selected", true)],
        )
        .order_by("title", false),
        rt(
            "equipment",
            "equipment",
            "equipment",
            vec![
                req("name", NAME),
                req("catalog_kind", WORD),
                list("modalities", "modalities_json"),
                object("details", "details_json").required().default(json!({})),
                flag("show_in_cypherlog", false),
            ],
        )
        .order_by("name", false),
        rt("training_profile", "training-profiles", "training_profiles", vec![object("profile", "profile_json").required()]),
        rt(
            "standard",
            "standards",
            "standards",
            vec![req("name", NAME), text("description", LONG), object("source", "source_json"), list("events", "events_json")],
        )
        .order_by("name", false),
        rt(
            "standard_result",
            "standard-results",
            "standard_results",
            vec![date(), req("standard_id", APP_ID), req("event_id", APP_ID), req("value", NUMBER), f("note", LONG)],
        )
        .filters(&["standard_id"]),
        rt(
            "coach_review",
            "coach-reviews",
            "coach_reviews",
            vec![
                req("kind", Kind::Enum(&["review", "weekly"])),
                f("week_start", Kind::Date),
                text("period_label", LABEL),
                f("period_start", Kind::Date),
                f("period_end", Kind::Date),
                req("generated_utc", Kind::Timestamp),
                f("weight_unit", WORD),
                f("model", LABEL),
                f("prompt_version", LABEL),
                object("review", "review_json").required().max_json(MIB / 4),
                list("lift_targets", "lift_targets_json"),
            ],
        )
        .filters(&["kind"])
        .order_by("generated_utc", true),
    ]
}

pub fn invalid(field: &str) -> ApiError {
    ApiError::Validation(field.into())
}

/// A record's app id (SCHEMA §1.3): what its `external_id` says, or its own id without one.
pub fn app_id(rec: &Record) -> &str {
    rec.external_id.as_deref().map_or(rec.id.as_str(), |e| e.strip_prefix("client:").unwrap_or(e))
}

/// The `owner=` list filter, as in the other apps.
pub enum Owner {
    All,
    Person(String),
}

impl Owner {
    pub fn parse(v: &str, caller: &Caller) -> ApiResult<Owner> {
        match v {
            "all" => Ok(Owner::All),
            "me" => Ok(Owner::Person(caller.user_id.clone())),
            u if u.len() == 36 && u.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') => Ok(Owner::Person(u.to_ascii_lowercase())),
            _ => Err(invalid("owner")),
        }
    }
    pub fn sql(&self) -> (String, Vec<SqlValue>) {
        match self {
            Owner::All => ("1".into(), vec![]),
            Owner::Person(u) => ("r.owner_user_id = ?".into(), vec![SqlValue::Text(u.clone())]),
        }
    }
}

fn is_day(s: &str) -> bool {
    s.len() == 10 && homebrew_server::clock::parse_utc(&format!("{s}T00:00:00Z")).is_some()
}

/// The app id a record must have when it is named by what it is about (SCHEMA §1.3).
fn natural_key(rec: &Record) -> Option<String> {
    match rec.rtype {
        "body_day" => rec.str("date").map(|d| format!("client:day-{d}")),
        "training_profile" => Some("client:me".into()),
        "coach_review" if rec.str("kind") == Some("weekly") => rec.str("week_start").map(|d| format!("client:week-{d}")),
        _ => None,
    }
}

/// Whether `v` carries full heart rate samples, which belong in a file (SCHEMA §2.4). The phone's
/// models write an empty list where there are none.
fn has_samples(v: Option<&Value>) -> bool {
    v.and_then(|h| h.get("samples")).is_some_and(|s| !s.is_null() && s.as_array().is_none_or(|a| !a.is_empty()))
}

/// Which exercises a workout holds (SCHEMA §2.3).
fn exercises(rec: &Record) -> impl Iterator<Item = &str> {
    rec.fields.get("entries").and_then(Value::as_array).into_iter().flatten().filter_map(|e| e.get("exerciseId")?.as_str())
}

/// Rewrite a workout's rows in the exercise index.
pub fn index_exercises(tx: &Transaction<'_>, rec: &Record) -> rusqlite::Result<()> {
    tx.execute("DELETE FROM weight_workout_exercises WHERE workout_id = ?1", [&rec.id])?;
    let mut st = tx.prepare_cached("INSERT OR IGNORE INTO weight_workout_exercises (workout_id, exercise_id, date) VALUES (?1, ?2, ?3)")?;
    for e in exercises(rec) {
        st.execute(params![rec.id, e, rec.str("date").unwrap_or("")])?;
    }
    Ok(())
}

/// What an activity is called, for lists and search.
fn activity_label(m: &Map<String, Value>) -> Value {
    let a = m.get("activity");
    ["displayLabel", "customName", "builtin"]
        .iter()
        .find_map(|k| a?.get(k)?.as_str().filter(|s| !s.trim().is_empty()))
        .map_or(Value::Null, |s| json!(s.chars().map(|c| if c.is_control() { ' ' } else { c }).take(500).collect::<String>()))
}

struct Hooks {
    t: &'static str,
}

impl RecordHooks for Hooks {
    fn validate(&self, m: &Map<String, Value>) -> ApiResult<()> {
        if has_samples(m.get("heart_rate")) {
            return Err(invalid("heart_rate.samples"));
        }
        if has_samples(m.get("session").and_then(|s| s.get("heartRate"))) {
            return Err(invalid("session.heartRate.samples"));
        }
        let weekly = m.get("kind").and_then(Value::as_str) == Some("weekly");
        if self.t == "coach_review" && weekly != m.get("week_start").is_some_and(Value::is_string) {
            return Err(invalid("week_start"));
        }
        Ok(())
    }

    fn derive(&self, _tx: &Transaction<'_>, ctx: &WriteCtx<'_>, m: &mut Map<String, Value>) -> ApiResult<()> {
        // Text that may be empty but is never NULL.
        let rt = ctx.state.app.record(self.t).expect("registered type");
        for f in rt.fields.iter().filter(|f| !f.required) {
            if let (Some(d), Some(Value::Null)) = (&f.default, m.get(f.name)) {
                m.insert(f.name.into(), d.clone());
            }
        }
        if self.t == "cardio_session" {
            let label = activity_label(m);
            if label.is_null() {
                return Err(invalid("activity"));
            }
            m.insert("activity_label".into(), label);
        }
        Ok(())
    }

    fn after_write(&self, tx: &Transaction<'_>, _ctx: &WriteCtx<'_>, rec: &Record) -> ApiResult<()> {
        if rec.external_id.as_deref().is_some_and(|e| !e.starts_with("client:")) {
            return Err(invalid("external_id"));
        }
        match (natural_key(rec), rec.external_id.as_deref()) {
            (Some(key), None) => {
                let rt = record_table(self.t);
                tx.execute(&format!("UPDATE {rt} SET external_id = ?2 WHERE id = ?1"), params![rec.id, key]).map_err(|_| ApiError::Conflict)?;
            }
            // The app id never changes, so neither may what it is made from.
            (Some(key), Some(e)) if key != e => return Err(invalid(if self.t == "body_day" { "date" } else { "external_id" })),
            _ => {}
        }
        if RECORDED.contains(&self.t) || self.t == "unified_session" {
            let inline = ["gpsTrack", "gps_track", "heartRate"];
            if let Some(k) = inline.iter().find(|k| rec.extensions.get(**k).is_some_and(|v| !v.is_null())) {
                return Err(invalid(k));
            }
        }
        if self.t == "weight_workout" {
            index_exercises(tx, rec)?;
        }
        // Made again, or brought back, on purpose.
        tx.execute(
            "DELETE FROM deleted_app_ids WHERE household_id = ?1 AND user_id = ?2 AND record_type = ?3 AND app_id = ?4",
            params![rec.household_id, rec.owner_user_id, self.t, app_id(rec)],
        )?;
        Ok(())
    }

    fn after_hard_delete(&self, tx: &Transaction<'_>, st: &State, rec: &Record) -> ApiResult<()> {
        tx.execute("DELETE FROM record_files WHERE record_id = ?1", [&rec.id])?;
        tx.execute(
            "INSERT OR REPLACE INTO deleted_app_ids (household_id, user_id, record_type, app_id, deleted_utc, source) VALUES (?1, ?2, ?3, ?4, ?5, 'server')",
            params![rec.household_id, rec.owner_user_id, self.t, app_id(rec), st.now()],
        )?;
        Ok(())
    }

    fn list_filter_for(&self, _s: &State, caller: &Caller, key: &str, value: &str) -> Option<ApiResult<(String, Vec<SqlValue>)>> {
        let v = || vec![SqlValue::Text(value.into())];
        let day = |cond: &str| if is_day(value) { Ok((cond.to_string(), v())) } else { Err(invalid(key)) };
        match key {
            "owner" => Some(Owner::parse(value, caller).map(|o| o.sql())),
            "from" if DATED.contains(&self.t) => Some(day("r.date >= ?")),
            "to" if DATED.contains(&self.t) => Some(day("r.date <= ?")),
            "exercise_id" if self.t == "weight_workout" => {
                Some(Ok(("r.id IN (SELECT workout_id FROM weight_workout_exercises WHERE exercise_id = ?)".into(), v())))
            }
            _ => None,
        }
    }

    fn extra_keys(&self) -> &'static [&'static str] {
        &["files", "remove_files", "photos_on_phone"]
    }

    fn write_extras(&self, tx: &Transaction<'_>, ctx: &WriteCtx<'_>, rec: &Record, extras: &Map<String, Value>, _create: bool) -> ApiResult<()> {
        if let Some(ids) = extras.get("remove_files").filter(|v| !v.is_null()) {
            files::remove(tx, ctx, rec, ids)?;
        }
        match extras.get("files").filter(|v| !v.is_null()) {
            Some(list) => files::add(tx, ctx, rec, list),
            None => Ok(()),
        }
    }

    fn read_extras_for(&self, tx: &Transaction<'_>, caller: &Caller, rec: &Record, out: &mut Map<String, Value>) -> rusqlite::Result<()> {
        if self.t == "body_day" {
            if files::is_phone(caller) {
                out.insert("files".into(), files::list_json(tx, rec, true)?);
            } else {
                out.insert("photos_on_phone".into(), json!(files::count(tx, rec)?));
            }
            return Ok(());
        }
        let detail = files::may_see_detail(caller, rec);
        if !files::roles(self.t).is_empty() {
            let shown = if detail { files::list_json(tx, rec, !files::is_mcp(caller))? } else { json!([]) };
            out.insert("files".into(), shown);
        }
        if RECORDED.contains(&self.t) && (!detail || files::is_mcp(caller)) && out.contains_key("route_image_url") {
            out.insert("route_image_url".into(), Value::Null);
        }
        if RECORDED.contains(&self.t) && !detail {
            // Fields the server doesn't know may name the place, so they stay with the owner too.
            for k in rec.extensions.keys().filter(|k| !rec.fields.contains_key(*k)) {
                if !PLAIN.contains(&k.as_str()) {
                    out.remove(k);
                }
            }
            out.insert("extensions".into(), json!({}));
        }
        if (RECORDED.contains(&self.t) || self.t == "unified_session") && files::is_mcp(caller) && !crate::agents::sees_heart_rate(tx, caller)? {
            crate::agents::hide_heart_rate(out);
        }
        Ok(())
    }

    fn card(&self, tx: &Transaction<'_>, st: &State, caller: &Caller, _rt: &RecordType, rec: &Record) -> CardParts {
        crate::cards::card(tx, st, caller, rec).unwrap_or_else(|_| CardParts { icon: Some(self.t.to_string()), ..Default::default() })
    }

    /// Words a person would look for: names and notes. Never an id or an address, and in a shared
    /// record nothing that isn't shown to whoever finds it.
    fn search_text(&self, rt: &RecordType, rec: &Record) -> String {
        const WORDS: &[&str] = &[
            "name", "title", "description", "notes", "note", "routine_name", "workout_name", "activity_label", "device_name", "display_ref", "brand",
            "category", "muscle_group", "procedure", "period_label", "source_label", "protocol_label",
        ];
        rt.fields.iter().filter(|f| WORDS.contains(&f.name)).filter_map(|f| rec.str(f.name)).collect::<Vec<_>>().join(" ")
    }
}

/// What every record's answer has, whoever asks: an unknown field can't take these names.
const PLAIN: &[&str] = &["files"];

fn record_table(t: &str) -> &'static str {
    match t {
        "body_day" => "body_days",
        "training_profile" => "training_profiles",
        _ => "coach_reviews",
    }
}
