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
        McpTool {
            name: "workout_guide",
            description: "Read this before creating or editing a workout: the workflow, equipment/goal rules, exact draft schema, warm-up set shape, and examples.",
            input_schema: json!({"type": "object", "properties": {}}),
            route: Arc::new(|_| Ok((Method::GET, "/api/v1/workout-guide".into(), None))),
        },
        McpTool {
            name: "training_context",
            description: "Read the athlete's training profile, goals, equipment (gym access, enabled packs, home gear), saved workouts with ids/versions, programs, units, and recent working-set lifts (no GPS, photos, or heart rate).",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
            }, "required": ["household"]}),
            route: Arc::new(|a| Ok((Method::GET, path(a, "training-context", &[])?, None))),
        },
        McpTool {
            name: "list_catalog",
            description: "List built-in and custom exercise, stretch, or cardio activity IDs. Filter exercises by q, muscle_group, equipment, or pack. Disabled specialty packs are hidden unless include_disabled_packs is true or pack is set.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "type": {"type": "string", "enum": ["exercise", "stretch", "cardio_activity"]},
                "q": s("search text"),
                "muscle_group": s("filter by muscle group or stretch category"),
                "equipment": s("exercise equipment filter: barbell, dumbbell, kettlebell, machine, other"),
                "pack": s("exercise pack filter, or \"core\" for built-in non-pack exercises"),
                "include_disabled_packs": {"type": "boolean"},
                "limit": {"type": "integer", "description": "at most 500 entries"},
            }, "required": ["household", "type"]}),
            route: Arc::new(|a| {
                let mut q = vec![format!("type={}", enc(arg(a, "type")?))];
                for k in ["q", "muscle_group", "equipment", "pack"] {
                    if let Some(v) = a.get(k).and_then(Value::as_str).filter(|s| !s.is_empty()) {
                        q.push(format!("{k}={}", enc(v)));
                    }
                }
                if let Some(v) = a.get("include_disabled_packs").and_then(Value::as_bool) {
                    q.push(format!("include_disabled_packs={v}"));
                }
                if let Some(v) = a.get("limit").and_then(Value::as_i64) {
                    q.push(format!("limit={v}"));
                }
                Ok((Method::GET, path(a, "catalog", &q)?, None))
            }),
        },
        McpTool {
            name: "check_workout",
            description: "Validate a planned workout object against the catalog, phone compatibility rules, home-gym equipment, and training profile before saving a draft. Returns errors, warnings, and estimated duration.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "workout": {"type": "object", "description": "workout object with name and segments"},
            }, "required": ["household", "workout"]}),
            route: Arc::new(|a| {
                let workout = a.get("workout").cloned().ok_or("workout is required")?;
                if !workout.is_object() {
                    return Err("workout must be an object".into());
                }
                Ok((Method::POST, path(a, "drafts/check-workout", &[])?, Some(json!({"workout": workout}))))
            }),
        },
        McpTool {
            name: "list_drafts",
            description: "List this agent's pending drafts waiting for approval.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
            }, "required": ["household"]}),
            route: Arc::new(|a| Ok((Method::GET, path(a, "drafts", &[])?, None))),
        },
        McpTool {
            name: "revise_draft",
            description: "Replace the content (and optionally note) of one of this agent's pending drafts.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "draft_id": s("id from create_draft or list_drafts"),
                "content": {"type": "object"},
                "note": s("updated rationale shown to the person"),
            }, "required": ["household", "draft_id", "content"]}),
            route: Arc::new(|a| {
                let content = a.get("content").cloned().ok_or("content is required")?;
                if !content.is_object() {
                    return Err("content must be an object".into());
                }
                let mut body = Map::new();
                body.insert("content".into(), content);
                if let Some(n) = a.get("note") {
                    body.insert("note".into(), n.clone());
                }
                Ok((Method::PUT, path(a, &format!("drafts/{}", enc(arg(a, "draft_id")?)), &[])?, Some(Value::Object(body))))
            }),
        },
        McpTool {
            name: "discard_draft",
            description: "Discard one of this agent's pending drafts before it is approved.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "draft_id": s("id from create_draft or list_drafts"),
            }, "required": ["household", "draft_id"]}),
            route: Arc::new(|a| Ok((Method::DELETE, path(a, &format!("drafts/{}", enc(arg(a, "draft_id")?)), &[])?, None))),
        },
        McpTool {
            name: "program_guide",
            description: "Read this before building or editing a full weekly program: how to pair new workout drafts (external_id client:<id>) with a 7-day weekly_schedule program draft, schema, and examples.",
            input_schema: json!({"type": "object", "properties": {}}),
            route: Arc::new(|_| Ok((Method::GET, "/api/v1/program-guide".into(), None))),
        },
        McpTool {
            name: "check_program",
            description: "Validate a weekly program object (name and 7-day weekly_schedule) against saved workouts, this agent's pending workout drafts, and training profile before saving a draft.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "program": {"type": "object", "description": "program object with name and weekly_schedule"},
            }, "required": ["household", "program"]}),
            route: Arc::new(|a| {
                let program = a.get("program").cloned().ok_or("program is required")?;
                if !program.is_object() {
                    return Err("program must be an object".into());
                }
                Ok((Method::POST, path(a, "drafts/check-program", &[])?, Some(json!({"program": program}))))
            }),
        },
        McpTool {
            name: "list_requests",
            description: "List coaching requests and draft feedback queued by the athlete in the web app (defaults to status=open).",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "status": {"type": "string", "enum": ["open", "fulfilled", "dismissed", "all"]},
            }, "required": ["household"]}),
            route: Arc::new(|a| {
                let mut q = Vec::new();
                if let Some(status) = a.get("status").and_then(Value::as_str).filter(|s| !s.is_empty()) {
                    q.push(format!("status={}", enc(status)));
                }
                Ok((Method::GET, path(a, "coach-requests", &q)?, None))
            }),
        },
        McpTool {
            name: "complete_request",
            description: "Mark one of the athlete's queued coaching requests as fulfilled after creating or revising a draft for it.",
            input_schema: json!({"type": "object", "properties": {
                "household": s("household slug"),
                "request_id": s("id from list_requests or training_context.open_requests"),
                "fulfilled_draft_id": s("optional id of the draft that fulfills this request"),
            }, "required": ["household", "request_id"]}),
            route: Arc::new(|a| {
                let mut body = Map::new();
                body.insert("status".into(), json!("fulfilled"));
                if let Some(did) = a.get("fulfilled_draft_id").and_then(Value::as_str).filter(|s| !s.is_empty()) {
                    body.insert("fulfilled_draft_id".into(), json!(did));
                }
                Ok((
                    Method::PATCH,
                    path(a, &format!("coach-requests/{}", enc(arg(a, "request_id")?)), &[])?,
                    Some(Value::Object(body)),
                ))
            }),
        },
    ]
}
