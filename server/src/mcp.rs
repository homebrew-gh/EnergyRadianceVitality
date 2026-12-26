//! ERV's MCP tools (SCHEMA §5), each a thin call to its route with the agent's own token. None
//! returns GPS points, a route preview or a photo, and heart rate only when the person allowed it.

use std::sync::Arc;

use axum::http::Method;
use serde_json::{json, Map, Value};

use homebrew_server::mcp::{arg, enc, McpTool};

/// Each type's route plural and the list filters SCHEMA §3.1 gives it (`owner` goes with all).
pub const LIST_FILTERS: &[(&str, &str, &[&str])] = &[
    ("exercise", "exercises", &[]),
    ("stretch", "stretches", &[]),
    ("cardio_activity", "cardio-activities", &[]),
    ("workout", "workouts", &[]),
    ("program", "programs", &[]),
    ("program_mark", "program-marks", &["from", "to", "program_id"]),
    ("weight_routine", "weight-routines", &[]),
    ("cardio_routine", "cardio-routines", &[]),
    ("cardio_quick_launch", "cardio-quick-launches", &[]),
    ("stretch_routine", "stretch-routines", &[]),
    ("workout_run", "workout-runs", &["from", "to", "workout_id"]),
    ("weight_workout", "weight-workouts", &["from", "to", "exercise_id", "run_id", "routine_id"]),
    ("cardio_session", "cardio-sessions", &["from", "to", "run_id", "routine_id"]),
    ("stretch_session", "stretch-sessions", &["from", "to", "run_id", "routine_id"]),
    ("unified_session", "unified-sessions", &["from", "to"]),
    ("unified_routine", "unified-routines", &[]),
    ("heat_cold_session", "heat-cold-sessions", &["from", "to", "mode"]),
    ("light_device", "light-devices", &[]),
    ("light_routine", "light-routines", &[]),
    ("light_session", "light-sessions", &["from", "to"]),
    ("supplement", "supplements", &[]),
    ("supplement_routine", "supplement-routines", &[]),
    ("supplement_log", "supplement-logs", &["from", "to"]),
    ("fast", "fasts", &["status", "kind"]),
    ("body_day", "body-days", &["from", "to"]),
    ("reminder", "reminders", &[]),
    ("goal", "goals", &[]),
    ("equipment", "equipment", &[]),
    ("training_profile", "training-profiles", &[]),
    ("standard", "standards", &[]),
    ("standard_result", "standard-results", &["from", "to", "standard_id"]),
    ("coach_review", "coach-reviews", &["kind"]),
];

/// The types that can hold a heart rate recording.
const HEART: &[&str] = &["cardio_session", "weight_workout", "workout_run", "unified_session"];

fn s(d: &str) -> Value {
    json!({"type": "string", "description": d})
}

fn paging(a: &Map<String, Value>, q: &mut Vec<String>) -> Result<(), String> {
    match a.get("limit") {
        None | Some(Value::Null) => {}
        Some(v) => q.push(format!("limit={}", v.as_i64().ok_or("limit must be a whole number")?)),
    }
    q.extend(a.get("cursor").and_then(Value::as_str).map(|c| format!("cursor={}", enc(c))));
    Ok(())
}

fn path(a: &Map<String, Value>, plural: &str, q: &[String]) -> Result<String, String> {
    let p = format!("/api/v1/households/{}/{plural}", enc(arg(a, "household")?));
    Ok(if q.is_empty() { p } else { format!("{p}?{}", q.join("&")) })
}

pub fn tools() -> Vec<McpTool> {
    let types: Vec<&str> = LIST_FILTERS.iter().map(|(t, _, _)| *t).collect();
    vec![
        McpTool {
            name: "list_records",
            description: "List training and health records of one type, newest first where they have a day. Filters depend on the type: owner (me, a user id, or all) for every type, from and to (YYYY-MM-DD) for types with a day, and exercise_id, run_id, routine_id, workout_id, program_id, standard_id, mode, status or kind where they apply. Weights are kilograms, distances metres.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "type": {"type": "string", "enum": types},
                "filters": {"type": "object", "description": "filters for the type, e.g. {\"from\": \"2026-01-01\"}"},
                "limit": {"type": "integer"},
                "cursor": s("next_cursor from the previous page"),
            }, "required": ["household", "type"]}),
            route: Arc::new(|a| {
                let t = arg(a, "type")?;
                let (_, plural, allowed) = LIST_FILTERS.iter().find(|(n, _, _)| *n == t).ok_or("unknown type")?;
                let mut q = vec![];
                if let Some(f) = a.get("filters").filter(|f| !f.is_null()) {
                    for (k, v) in f.as_object().ok_or("filters must be an object")? {
                        if k != "owner" && !allowed.contains(&k.as_str()) {
                            return Err(format!("unknown filter {k}"));
                        }
                        q.push(format!("{}={}", enc(k), enc(v.as_str().ok_or_else(|| format!("filter {k} must be text"))?)));
                    }
                }
                paging(a, &mut q)?;
                Ok((Method::GET, path(a, plural, &q)?, None))
            }),
        },
        McpTool {
            name: "exercise_history",
            description: "Every lifting workout that holds one exercise, newest first, with its sets. exercise_id is the id used in a workout's entries.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "exercise_id": s("the exercise's id"),
                "from": s("first day, YYYY-MM-DD"),
                "to": s("last day, YYYY-MM-DD"),
                "limit": {"type": "integer"},
                "cursor": s("next_cursor from the previous page"),
            }, "required": ["household", "exercise_id"]}),
            route: Arc::new(|a| {
                let mut q = vec![format!("exercise_id={}", enc(arg(a, "exercise_id")?))];
                for k in ["from", "to"] {
                    q.extend(a.get(k).and_then(Value::as_str).map(|v| format!("{k}={}", enc(v))));
                }
                paging(a, &mut q)?;
                Ok((Method::GET, path(a, "weight-workouts", &q)?, None))
            }),
        },
        McpTool {
            name: "coach_guide",
            description: "Read this before writing a coach review: what to look at, the exact shape a review has, and how to save it.",
            input_schema: json!({"type": "object", "properties": {}}),
            route: Arc::new(|_| Ok((Method::GET, "/api/v1/coach-guide".into(), None))),
        },
        McpTool {
            name: "heart_rate",
            description: "One session's heart rate recording, as {bpm, epochSeconds} readings spread evenly over it. Only when the person allowed this agent to see heart rate.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "type": {"type": "string", "enum": HEART},
                "id": s("the session's id"),
                "points": {"type": "integer", "description": "at most this many readings, 2 to 5000; 1000 if left out"},
            }, "required": ["household", "type", "id"]}),
            route: Arc::new(|a| {
                let t = arg(a, "type")?;
                let (_, plural, _) = LIST_FILTERS.iter().find(|(n, _, _)| *n == t && HEART.contains(n)).ok_or("unknown type")?;
                let mut q = vec!["role=heart_rate".to_string()];
                match a.get("points") {
                    None | Some(Value::Null) => {}
                    Some(v) => q.push(format!("points={}", v.as_i64().ok_or("points must be a whole number")?)),
                }
                Ok((Method::GET, path(a, &format!("{plural}/{}/series", enc(arg(a, "id")?)), &q)?, None))
            }),
        },
    ]
}
