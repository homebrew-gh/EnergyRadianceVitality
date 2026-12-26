//! Cards (SCHEMA §4). A card carries a name, a day and a few totals. Never a weight, a measurement, a
//! heart rate, a place, a note, a supplement's name or a photo.

use rusqlite::types::Value as SqlValue;
use rusqlite::{params_from_iter, Transaction};
use serde_json::Value;

use homebrew_server::auth::Caller;
use homebrew_server::records::{self, CardParts, Record};
use homebrew_server::State;

use crate::types::{app_id, SHAREABLE};

fn duration(minutes: i64) -> String {
    if minutes < 60 { format!("{minutes} min") } else { format!("{} h {} min", minutes / 60, minutes % 60) }
}

fn between(rec: &Record, from: &str, to: &str) -> Option<i64> {
    let at = |k: &str| rec.str(k).and_then(homebrew_server::clock::parse_utc);
    let m = (at(to)? - at(from)?).whole_minutes();
    (m >= 0).then_some(m)
}

fn number(n: usize, one: &str) -> String {
    format!("{n} {one}{}", if n == 1 { "" } else { "s" })
}

/// `OLYMPIC_BAR` → `olympic bar`.
fn words(v: &str) -> String {
    v.to_lowercase().replace('_', " ")
}

/// What a card of a type that is never shared says instead of a name.
fn kind(t: &str) -> &'static str {
    match t {
        "program_mark" => "Plan check",
        "unified_session" => "Unified workout",
        "unified_routine" => "Unified routine",
        "heat_cold_session" => "Sauna or cold plunge",
        "light_device" => "Light device",
        "light_routine" => "Light routine",
        "light_session" => "Light session",
        "supplement" => "Supplement",
        "supplement_routine" => "Supplement routine",
        "supplement_log" => "Supplement log",
        "fast" => "Fast",
        "body_day" => "Body log",
        "reminder" => "Reminder",
        "goal" => "Goal",
        "training_profile" => "Training profile",
        "standard" => "Standard",
        "standard_result" => "Standard result",
        "coach_review" => "Coach review",
        _ => "",
    }
}

/// How many of a run's parts the caller can see.
fn parts(tx: &Transaction<'_>, caller: &Caller, rec: &Record) -> rusqlite::Result<usize> {
    let mut n = 0i64;
    for t in ["weight_workouts", "cardio_sessions", "stretch_sessions"] {
        let (vis, vp) = records::visible_clause(caller);
        let mut p: Vec<SqlValue> = [app_id(rec), &rec.household_id, &rec.owner_user_id].map(|s| SqlValue::Text(s.into())).into();
        p.extend(vp);
        n += tx
            .prepare_cached(&format!("SELECT count(*) FROM {t} r WHERE r.run_id = ? AND r.household_id = ? AND r.owner_user_id = ? AND r.deleted_utc IS NULL AND {vis}"))?
            .query_row(params_from_iter(p), |r| r.get::<_, i64>(0))?;
    }
    Ok(n as usize)
}

pub fn card(tx: &Transaction<'_>, _st: &State, caller: &Caller, rec: &Record) -> rusqlite::Result<CardParts> {
    let t = rec.rtype;
    let day = |k: &str| rec.str(k).map(|d| d.chars().take(10).collect::<String>());
    let mut c = CardParts { icon: Some(t.to_string()), date: day("date"), ..Default::default() };
    if !SHAREABLE.contains(&t) {
        c.title = kind(t).into();
        c.date = c.date.or_else(|| day("started_utc")).or_else(|| day("generated_utc"));
        return Ok(c);
    }
    let name = |k: &str, or: &str| rec.str(k).filter(|s| !s.trim().is_empty()).unwrap_or(or).to_string();
    let int = |k: &str| rec.fields.get(k).and_then(Value::as_i64);
    let mut fig = |label: &str, v: Option<String>| c.figures.extend(v.map(|v| (label.to_string(), v)));
    match t {
        "weight_workout" => {
            let entries = rec.fields.get("entries").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
            let sets: usize = entries.iter().filter_map(|e| e.get("sets")?.as_array()).map(Vec::len).sum();
            fig("Sets", Some(sets.to_string()));
            fig("Duration", int("duration_seconds").map(|s| s / 60).or_else(|| between(rec, "started_utc", "finished_utc")).map(duration));
            c.title = name("routine_name", "Lifting");
            c.summary = Some(number(entries.len(), "exercise"));
        }
        "cardio_session" => {
            fig("Duration", int("duration_minutes").map(duration));
            let metres = rec.fields.get("distance_meters").and_then(Value::as_f64).filter(|m| *m > 0.0);
            fig("Distance", metres.map(|m| format!("{:.2} km ({:.2} mi)", m / 1000.0, m / 1609.344)));
            c.title = name("activity_label", "Cardio");
        }
        "stretch_session" => {
            fig("Duration", int("total_minutes").map(duration));
            c.title = name("routine_name", "Stretching");
        }
        "workout_run" => {
            fig("Duration", between(rec, "started_utc", "finished_utc").map(duration));
            c.title = name("workout_name", "Workout");
            c.summary = Some(number(parts(tx, caller, rec)?, "part"));
        }
        "equipment" => {
            c.title = name("name", "");
            c.summary = rec.str("catalog_kind").filter(|k| *k != "MANUAL").map(words);
        }
        _ => c.title = name("name", ""),
    }
    Ok(c)
}
