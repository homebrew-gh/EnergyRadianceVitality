//! Agent workout authoring routes: the workout guide, merged catalog lookup,
//! safe athlete training context, and read-only workout validation before drafting.
//!
//! Every route reads only what `caller` may see (`records::can_see` and
//! `private_ok = caller.is_person() || caller.vis_private`), never exposes GPS points,
//! photos, or heart rate measurements, and never logs user content ([B1], [H6], [H7], [H8]).

use std::collections::{BTreeMap, BTreeSet, HashMap};

use axum::body::Bytes;
use axum::extract::{Path, Query, State as AxState};
use axum::http::Method;
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::{params, OptionalExtension, Transaction};
use serde_json::{json, Map, Value};
use time::Duration;

use homebrew_server::accounts::household_tx;
use homebrew_server::auth::Caller;
use homebrew_server::clock::parse_utc;
use homebrew_server::records::{self, Record};
use homebrew_server::routes::{json_object, Access, Ctx, RouteTable, Scope};
use homebrew_server::{ApiResult, State};

use crate::ai::prompts;
use crate::catalogs;
use crate::types::{app_id, invalid};

const CATALOG_TYPES: &[&str] = &["exercise", "stretch", "cardio_activity"];
const SEGMENT_KINDS: &[&str] = &["straight_sets", "superset", "circuit", "composite", "cardio", "mobility", "interval"];
const ITEM_TYPES: &[&str] = &["weight", "cardio", "mobility", "note", "rest"];
const WEIGHT_MODES: &[&str] = &["straight", "interval", "time_based", "max_reps"];
const CARDIO_MODES: &[&str] = &["steady", "interval_template", "sprint_intervals"];
const WARMUP_REST_MAX_SECONDS: i64 = 60;
const DEFAULT_WEIGHT_SET_SECONDS: i64 = 45;
const DEFAULT_MAX_REPS_SECONDS: i64 = 60;
const DEFAULT_NOTE_SECONDS: i64 = 10;

/// Sensitive / session-log keys forbidden inside planned workout definitions (checked normalized lowercase without underscores).
const FORBIDDEN_KEYS: &[&str] = &[
    "finishedatepochseconds",
    "completedatepochseconds",
    "heartratesamples",
    "hrsamples",
    "gpstrack",
    "lat",
    "lon",
    "latitude",
    "longitude",
    "photo",
    "photos",
    "routeimageurl",
];

pub fn register(t: &mut RouteTable) {
    t.add(Method::GET, "/workout-guide", Access::Token(Scope::Read), workout_guide_route);
    t.add(Method::GET, "/program-guide", Access::Token(Scope::Read), program_guide_route);
    t.add(Method::GET, "/households/{slug}/catalog", Access::Token(Scope::Read), catalog_route);
    t.add(Method::GET, "/households/{slug}/training-context", Access::Token(Scope::Read), training_context_route);
    t.add(Method::POST, "/households/{slug}/drafts/check-workout", Access::Token(Scope::Read), check_workout_route);
    t.add(Method::POST, "/households/{slug}/drafts/check-program", Access::Token(Scope::Read), check_program_route);
}

async fn workout_guide_route() -> ApiResult<Response> {
    Ok(Json(json!({
        "guide": prompts::workout_guide(),
        "guide_version": prompts::WORKOUT_GUIDE_VERSION,
    }))
    .into_response())
}

async fn program_guide_route() -> ApiResult<Response> {
    Ok(Json(json!({
        "guide": prompts::program_guide(),
        "guide_version": prompts::PROGRAM_GUIDE_VERSION,
    }))
    .into_response())
}

#[derive(Default)]
struct SafePrefs {
    weight_unit: Option<String>,
    distance_unit: Option<String>,
    gym_membership: Option<bool>,
    enabled_packs: Vec<String>,
    active_program_id: Option<String>,
    program_strategy: Value,
}

fn private_allowed(caller: &Caller) -> bool {
    caller.is_person() || caller.vis_private
}

fn parse_bool_pref(v: Option<&Value>) -> Option<bool> {
    match v {
        Some(Value::Bool(b)) => Some(*b),
        Some(Value::String(s)) => match s.trim().to_ascii_lowercase().as_str() {
            "true" | "1" | "yes" => Some(true),
            "false" | "0" | "no" => Some(false),
            _ => None,
        },
        _ => None,
    }
}

fn parse_enabled_packs(v: Option<&Value>) -> Vec<String> {
    let mut set = BTreeSet::new();
    match v {
        Some(Value::String(s)) => {
            for part in s.split(',') {
                let p = part.trim();
                if !p.is_empty() {
                    set.insert(p.to_string());
                }
            }
        }
        Some(Value::Array(arr)) => {
            for item in arr {
                if let Some(p) = item.as_str().map(str::trim).filter(|s| !s.is_empty()) {
                    set.insert(p.to_string());
                }
            }
        }
        _ => {}
    }
    set.into_iter().collect()
}

fn read_safe_prefs(tx: &Transaction<'_>, caller: &Caller, household_id: &str) -> rusqlite::Result<SafePrefs> {
    if !private_allowed(caller) {
        return Ok(SafePrefs::default());
    }
    let raw: Option<String> = tx
        .query_row(
            "SELECT prefs_json FROM user_preferences WHERE user_id = ?1 AND household_id = ?2",
            params![caller.user_id, household_id],
            |r| r.get(0),
        )
        .optional()?;
    let map: Map<String, Value> = raw
        .and_then(|s| serde_json::from_str::<Value>(&s).ok())
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();
    let weight_unit = match map.get("weight_training_load_unit").and_then(Value::as_str).map(|s| s.trim().to_ascii_uppercase()).as_deref() {
        Some("KG") => Some("KG".to_string()),
        Some("LB") | Some("LBS") => Some("LB".to_string()),
        _ => Some("LB".to_string()),
    };
    let distance_unit = map.get("cardio_distance_unit").and_then(Value::as_str).map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let active_program_id = map.get("active_program_id").and_then(Value::as_str).map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let program_strategy = map.get("program_strategy").cloned().unwrap_or(Value::Null);
    Ok(SafePrefs {
        weight_unit,
        distance_unit,
        gym_membership: parse_bool_pref(map.get("gym_membership")),
        enabled_packs: parse_enabled_packs(map.get("enabled_weight_exercise_pack_ids_v1")),
        active_program_id,
        program_strategy,
    })
}

fn load_visible_own_records(tx: &Transaction<'_>, st: &State, caller: &Caller, household_id: &str, rtype: &str, order_sql: &str) -> ApiResult<Vec<Record>> {
    let Some(rt) = st.app.record(rtype) else { return Ok(vec![]) };
    let sql = format!("SELECT id FROM {} WHERE household_id = ?1 AND owner_user_id = ?2 AND deleted_utc IS NULL ORDER BY {order_sql}", rt.table);
    let mut stmt = tx.prepare(&sql)?;
    let ids: Vec<String> = stmt.query_map(params![household_id, caller.user_id], |r| r.get(0))?.collect::<Result<_, _>>()?;
    let mut out = Vec::new();
    for id in ids {
        if let Some(rec) = records::load(tx, rt, &id)? {
            if records::can_see(tx, caller, &rec)? {
                out.push(rec);
            }
        }
    }
    Ok(out)
}

fn load_visible_catalog_rows(tx: &Transaction<'_>, st: &State, caller: &Caller, household_id: &str, rtype: &str) -> ApiResult<Vec<Record>> {
    let Some(rt) = st.app.record(rtype) else { return Ok(vec![]) };
    let sql = format!("SELECT id FROM {} WHERE household_id = ?1 AND deleted_utc IS NULL ORDER BY name ASC, id ASC", rt.table);
    let mut stmt = tx.prepare(&sql)?;
    let ids: Vec<String> = stmt.query_map([household_id], |r| r.get(0))?.collect::<Result<_, _>>()?;
    let mut out = Vec::new();
    for id in ids {
        if let Some(rec) = records::load(tx, rt, &id)? {
            if records::can_see(tx, caller, &rec)? {
                out.push(rec);
            }
        }
    }
    Ok(out)
}

fn catalog_entry_from_record(rtype: &str, rec: &Record, base: Option<&Value>) -> Map<String, Value> {
    let mut obj = base.and_then(Value::as_object).cloned().unwrap_or_default();
    let aid = app_id(rec).to_string();
    obj.insert("id".into(), json!(aid));
    if base.is_none() {
        obj.insert("custom".into(), json!(true));
    } else {
        obj.insert("overridden".into(), json!(true));
    }
    let get = |k: &str| rec.fields.get(k).cloned();
    match rtype {
        "exercise" => {
            if let Some(v) = get("name") { obj.insert("name".into(), v); }
            if let Some(v) = get("muscle_group") { obj.insert("muscleGroup".into(), v); }
            if let Some(v) = get("push_or_pull") { obj.insert("pushOrPull".into(), v); }
            if let Some(v) = get("equipment") { obj.insert("equipment".into(), v); }
            if let Some(v) = get("exercise_pack_id") { obj.insert("exercisePackId".into(), v); }
            else if base.is_none() { obj.entry("exercisePackId").or_insert(Value::Null); }
            if let Some(v) = get("hiit_capable") { obj.insert("hiitCapable".into(), v); }
            if let Some(v) = get("time_per_set_capable") { obj.insert("timePerSetCapable".into(), v); }
            if let Some(v) = get("rep_per_set_capable") { obj.insert("repPerSetCapable".into(), v); }
        }
        "stretch" => {
            if let Some(v) = get("name") { obj.insert("name".into(), v); }
            if let Some(v) = get("category") { obj.insert("category".into(), v); }
            if let Some(v) = get("requires_both_sides") { obj.insert("requiresBothSides".into(), v); }
            if let Some(v) = get("default_hold_seconds") { obj.insert("defaultHoldSeconds".into(), v); }
            if let Some(v) = get("target_body_parts") { obj.insert("targetBodyParts".into(), v); }
            if let Some(v) = get("muscle_groups") { obj.insert("muscleGroups".into(), v); }
        }
        "cardio_activity" => {
            if let Some(v) = get("name") {
                obj.insert("name".into(), v.clone());
                obj.insert("displayName".into(), v);
            }
            if let Some(v) = get("section") {
                if !v.is_null() { obj.insert("section".into(), v); }
            }
            obj.entry("section").or_insert_with(|| json!("steady"));
            if let Some(v) = get("offers_hiit_interval_template") { obj.insert("offersHiitIntervalTemplate".into(), v); }
            if let Some(v) = get("supports_treadmill_modality") { obj.insert("supportsTreadmillModality".into(), v); }
        }
        _ => {}
    }
    obj
}

fn merged_catalog(tx: &Transaction<'_>, st: &State, caller: &Caller, household_id: &str, rtype: &str) -> ApiResult<Vec<Value>> {
    let mut by_id: BTreeMap<String, Value> = BTreeMap::new();
    if let Some(cat) = catalogs::all().iter().find(|c| c.rtype == rtype) {
        for entry in &cat.entries {
            if let Some(id) = entry.get("id").and_then(Value::as_str) {
                by_id.insert(id.to_string(), entry.clone());
            }
        }
    }
    // Prefer caller's own record if both a shared record and own record share the same app_id.
    let mut rows = load_visible_catalog_rows(tx, st, caller, household_id, rtype)?;
    rows.sort_by_key(|r| if r.owner_user_id == caller.user_id { 1 } else { 0 });
    for rec in &rows {
        let aid = app_id(rec);
        let base = by_id.get(aid);
        let merged = catalog_entry_from_record(rtype, rec, base);
        by_id.insert(aid.to_string(), Value::Object(merged));
    }
    let mut entries: Vec<Value> = by_id.into_values().collect();
    entries.sort_by_key(|v| display_name(v).to_ascii_lowercase());
    Ok(entries)
}

fn display_name(v: &Value) -> String {
    v.get("name")
        .or_else(|| v.get("displayName"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string()
}

fn str_list_contains(v: Option<&Value>, needle: &str) -> bool {
    v.and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
        .any(|s| s.to_ascii_lowercase().contains(needle))
}

async fn catalog_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
    Query(q): Query<HashMap<String, String>>,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let rtype = q
        .get("type")
        .map(String::as_str)
        .filter(|t| CATALOG_TYPES.contains(t))
        .ok_or_else(|| invalid("type"))?
        .to_string();
    let include_disabled_packs = match q.get("include_disabled_packs").map(|s| s.trim().to_ascii_lowercase()).as_deref() {
        None | Some("") | Some("false") => false,
        Some("true") => true,
        Some(_) => return Err(invalid("include_disabled_packs")),
    };
    let limit = match q.get("limit").map(String::as_str).filter(|s| !s.is_empty()) {
        None => None,
        Some(raw) => {
            let n: usize = raw.parse().map_err(|_| invalid("limit"))?;
            if !(1..=500).contains(&n) {
                return Err(invalid("limit"));
            }
            Some(n)
        }
    };
    let search = q.get("q").map(|s| s.trim().to_ascii_lowercase()).filter(|s| !s.is_empty());
    let muscle = q.get("muscle_group").map(|s| s.trim().to_ascii_lowercase()).filter(|s| !s.is_empty());
    let equipment = q.get("equipment").map(|s| s.trim().to_ascii_lowercase()).filter(|s| !s.is_empty());
    let pack = q.get("pack").map(|s| s.trim().to_string()).filter(|s| !s.is_empty());

    let st = s.clone();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let prefs = read_safe_prefs(tx, &caller, &h.id)?;
            let enabled: BTreeSet<&str> = prefs.enabled_packs.iter().map(String::as_str).collect();
            let all = merged_catalog(tx, &st, &caller, &h.id, &rtype)?;
            let mut filtered: Vec<Value> = all
                .into_iter()
                .filter(|e| {
                    if rtype == "exercise" {
                        let pack_id = e.get("exercisePackId").and_then(Value::as_str).filter(|p| !p.is_empty());
                        if let Some(req_pack) = &pack {
                            if req_pack.eq_ignore_ascii_case("core") || req_pack.eq_ignore_ascii_case("none") {
                                if pack_id.is_some() { return false; }
                            } else if pack_id != Some(req_pack.as_str()) {
                                return false;
                            }
                        } else if !include_disabled_packs {
                            if let Some(pid) = pack_id {
                                if !enabled.contains(pid) {
                                    return false;
                                }
                            }
                        }
                        if let Some(eq) = &equipment {
                            let have = e.get("equipment").and_then(Value::as_str).unwrap_or("").to_ascii_lowercase();
                            if have != *eq { return false; }
                        }
                    }
                    if let Some(mg) = &muscle {
                        let matches = match rtype.as_str() {
                            "exercise" => e.get("muscleGroup").and_then(Value::as_str).is_some_and(|m| m.to_ascii_lowercase().contains(mg)),
                            "stretch" => {
                                e.get("category").and_then(Value::as_str).is_some_and(|c| c.to_ascii_lowercase().contains(mg))
                                    || str_list_contains(e.get("muscleGroups"), mg)
                            }
                            _ => true,
                        };
                        if !matches { return false; }
                    }
                    if let Some(needle) = &search {
                        let id = e.get("id").and_then(Value::as_str).unwrap_or("").to_ascii_lowercase();
                        let name = display_name(e).to_ascii_lowercase();
                        let mg = e.get("muscleGroup").or_else(|| e.get("category")).and_then(Value::as_str).unwrap_or("").to_ascii_lowercase();
                        let eq = e.get("equipment").and_then(Value::as_str).unwrap_or("").to_ascii_lowercase();
                        let hit = name.contains(needle)
                            || id.contains(needle)
                            || mg.contains(needle)
                            || eq.contains(needle)
                            || str_list_contains(e.get("muscleGroups"), needle)
                            || str_list_contains(e.get("targetBodyParts"), needle);
                        if !hit { return false; }
                    }
                    true
                })
                .collect();
            let total = filtered.len();
            if let Some(n) = limit {
                filtered.truncate(n);
            }
            Ok(json!({
                "type": rtype,
                "total": total,
                "returned": filtered.len(),
                "enabled_packs": prefs.enabled_packs,
                "entries": filtered,
            }))
        })
        .await?;
    Ok(Json(out).into_response())
}

fn workout_segments_summary(
    segments: &[Value],
    exercise_names: &HashMap<String, String>,
    stretch_names: &HashMap<String, String>,
    cardio_names: &HashMap<String, String>,
) -> Vec<Value> {
    segments
        .iter()
        .filter_map(Value::as_object)
        .map(|seg| {
            let items = seg.get("items").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
            let exercises: Vec<Value> = items
                .iter()
                .filter_map(Value::as_object)
                .filter_map(|item| {
                    let itype = item.get("type").and_then(Value::as_str).unwrap_or("");
                    match itype {
                        "weight" => {
                            let ex_id = item.get("exerciseId").and_then(Value::as_str).unwrap_or("");
                            let name = item.get("title").and_then(Value::as_str).filter(|s| !s.trim().is_empty())
                                .map(str::to_string)
                                .or_else(|| exercise_names.get(ex_id).cloned())
                                .unwrap_or_else(|| ex_id.to_string());
                            Some(json!({"item_id": item.get("id").cloned().unwrap_or(Value::Null), "type": "weight", "exercise_id": ex_id, "name": name}))
                        }
                        "mobility" => {
                            let cid = item.get("catalogId").and_then(Value::as_str).unwrap_or("");
                            let name = stretch_names.get(cid).cloned().unwrap_or_else(|| cid.to_string());
                            Some(json!({"item_id": item.get("id").cloned().unwrap_or(Value::Null), "type": "mobility", "catalog_id": cid, "name": name}))
                        }
                        "cardio" => {
                            let act = item.get("cardio").and_then(|c| c.get("activity")).and_then(Value::as_str).unwrap_or("");
                            let name = cardio_names.get(&act.to_ascii_lowercase()).cloned().unwrap_or_else(|| act.to_string());
                            Some(json!({"item_id": item.get("id").cloned().unwrap_or(Value::Null), "type": "cardio", "activity": act, "name": name}))
                        }
                        _ => None,
                    }
                })
                .collect();
            json!({
                "id": seg.get("id").cloned().unwrap_or(Value::Null),
                "title": seg.get("title").cloned().unwrap_or(Value::Null),
                "kind": seg.get("kind").cloned().unwrap_or(Value::Null),
                "rounds": seg.get("rounds").cloned().unwrap_or(Value::Null),
                "item_count": items.len(),
                "exercises": exercises,
            })
        })
        .collect()
}

fn name_map(entries: &[Value], lowercase_keys: bool) -> HashMap<String, String> {
    let mut map = HashMap::new();
    for e in entries {
        if let Some(id) = e.get("id").and_then(Value::as_str) {
            let key = if lowercase_keys { id.to_ascii_lowercase() } else { id.to_string() };
            let name = display_name(e);
            if !name.is_empty() {
                map.insert(key, name);
            }
        }
    }
    map
}

fn recent_lifts(
    tx: &Transaction<'_>,
    st: &State,
    caller: &Caller,
    household_id: &str,
    now_utc: &str,
    exercise_names: &HashMap<String, String>,
) -> ApiResult<Vec<Value>> {
    let cutoff = parse_utc(now_utc)
        .map(|dt| (dt - Duration::days(90)).date().to_string())
        .unwrap_or_default();
    let Some(rt) = st.app.record("weight_workout") else { return Ok(vec![]) };
    let mut stmt = tx.prepare(&format!(
        "SELECT id FROM {} WHERE household_id = ?1 AND owner_user_id = ?2 AND deleted_utc IS NULL AND date >= ?3 ORDER BY date DESC, id DESC LIMIT 100",
        rt.table
    ))?;
    let ids: Vec<String> = stmt.query_map(params![household_id, caller.user_id, cutoff], |r| r.get(0))?.collect::<Result<_, _>>()?;

    struct LiftStat {
        last_date: String,
        best_weight_kg: f64,
        reps_at_best: i64,
        session_count: usize,
    }
    let mut stats: HashMap<String, LiftStat> = HashMap::new();
    for id in ids {
        let Some(rec) = records::load(tx, rt, &id)? else { continue };
        if !records::can_see(tx, caller, &rec)? {
            continue;
        }
        let date = rec.str("date").unwrap_or("").to_string();
        let entries = rec.fields.get("entries").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
        let mut seen_in_session: BTreeSet<String> = BTreeSet::new();
        for entry in entries {
            let Some(ex_id) = entry.get("exerciseId").and_then(Value::as_str).filter(|s| !s.is_empty()) else { continue };
            let sets = entry.get("sets").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
            for set in sets {
                if set.get("warmup").and_then(Value::as_bool) == Some(true) {
                    continue;
                }
                let reps = set.get("reps").and_then(Value::as_i64).unwrap_or(0);
                let kg = set.get("weightKg").and_then(Value::as_f64).unwrap_or(0.0);
                if reps <= 0 || kg <= 0.0 || !kg.is_finite() {
                    continue;
                }
                let stat = stats.entry(ex_id.to_string()).or_insert_with(|| LiftStat {
                    last_date: date.clone(),
                    best_weight_kg: kg,
                    reps_at_best: reps,
                    session_count: 0,
                });
                if date > stat.last_date {
                    stat.last_date = date.clone();
                }
                if kg > stat.best_weight_kg || ((kg - stat.best_weight_kg).abs() < 1e-9 && reps > stat.reps_at_best) {
                    stat.best_weight_kg = kg;
                    stat.reps_at_best = reps;
                }
                seen_in_session.insert(ex_id.to_string());
            }
        }
        for ex_id in seen_in_session {
            if let Some(stat) = stats.get_mut(&ex_id) {
                stat.session_count += 1;
            }
        }
    }

    let mut rows: Vec<(String, LiftStat)> = stats.into_iter().collect();
    rows.sort_by(|a, b| b.1.last_date.cmp(&a.1.last_date).then_with(|| a.0.cmp(&b.0)));
    rows.truncate(25);
    Ok(rows
        .into_iter()
        .map(|(ex_id, s)| {
            json!({
                "exercise_id": ex_id,
                "exercise_name": exercise_names.get(&ex_id).cloned().unwrap_or_else(|| ex_id.clone()),
                "last_date": s.last_date,
                "best_weight_kg": s.best_weight_kg,
                "reps_at_best": s.reps_at_best,
                "session_count": s.session_count,
            })
        })
        .collect())
}

struct PendingWorkoutDraft {
    draft_id: String,
    target_id: Option<String>,
    workout_app_id: Option<String>,
    name: String,
    segment_count: usize,
    note: Option<String>,
    updated_utc: String,
    drafted_by: Option<String>,
}

fn load_pending_workout_drafts(
    tx: &Transaction<'_>,
    caller: &Caller,
    household_id: &str,
    saved_by_id: &HashMap<String, (String, String, usize)>,
) -> rusqlite::Result<Vec<PendingWorkoutDraft>> {
    let tok = if caller.is_person() { None } else { caller.token_id.clone() };
    let mut stmt = tx.prepare(
        "SELECT id, target_id, content_json, note, updated_utc, drafted_by
         FROM drafts
         WHERE household_id = ?1 AND user_id = ?2 AND record_type = 'workout'
           AND ((?3 IS NULL) OR (drafted_by_token_id IS ?3))
         ORDER BY updated_utc DESC, id DESC",
    )?;
    let rows = stmt.query_map(params![household_id, caller.user_id, tok], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, Option<String>>(1)?,
            r.get::<_, String>(2)?,
            r.get::<_, Option<String>>(3)?,
            r.get::<_, String>(4)?,
            r.get::<_, Option<String>>(5)?,
        ))
    })?;
    let mut out = Vec::new();
    for row in rows {
        let (draft_id, target_id, content_json, note, updated_utc, drafted_by) = row?;
        let content: Value = serde_json::from_str(&content_json).unwrap_or(Value::Null);
        let saved = target_id.as_deref().and_then(|tid| saved_by_id.get(tid));
        let ext_app_id = content
            .get("external_id")
            .and_then(Value::as_str)
            .and_then(|s| s.strip_prefix("client:"))
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let content_id = content
            .get("id")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let workout_app_id = ext_app_id
            .or(content_id)
            .or_else(|| saved.map(|(aid, _, _)| aid.clone()));
        let name = content
            .get("name")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .or_else(|| saved.map(|(_, n, _)| n.clone()))
            .unwrap_or_default();
        let segment_count = content
            .get("segments")
            .and_then(Value::as_array)
            .map(Vec::len)
            .or_else(|| saved.map(|(_, _, len)| *len))
            .unwrap_or(0);
        out.push(PendingWorkoutDraft {
            draft_id,
            target_id,
            workout_app_id,
            name,
            segment_count,
            note,
            updated_utc,
            drafted_by,
        });
    }
    Ok(out)
}

fn latest_coach_review_summary(
    tx: &Transaction<'_>,
    st: &State,
    caller: &Caller,
    household_id: &str,
) -> ApiResult<Value> {
    if !private_allowed(caller) {
        return Ok(Value::Null);
    }
    let Some(rec) = load_visible_own_records(tx, st, caller, household_id, "coach_review", "generated_utc DESC, id DESC")?
        .into_iter()
        .next()
    else {
        return Ok(Value::Null);
    };
    let review = rec.fields.get("review").unwrap_or(&Value::Null);
    Ok(json!({
        "period_label": rec.fields.get("period_label").cloned().unwrap_or(Value::Null),
        "generated_utc": rec.fields.get("generated_utc").cloned().unwrap_or(Value::Null),
        "model": rec.fields.get("model").cloned().unwrap_or(Value::Null),
        "weight_unit": rec.fields.get("weight_unit").cloned().unwrap_or(Value::Null),
        "headline": review.get("headline").cloned().unwrap_or(Value::Null),
        "next_week": review.get("nextWeek").cloned().unwrap_or_else(|| json!([])),
        "lift_targets": rec.fields.get("lift_targets").cloned().unwrap_or_else(|| json!([])),
    }))
}

async fn training_context_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let st = s.clone();
    let now_utc = s.now();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let private_ok = private_allowed(&caller);
            let prefs = read_safe_prefs(tx, &caller, &h.id)?;

            let ex_catalog = merged_catalog(tx, &st, &caller, &h.id, "exercise")?;
            let st_catalog = merged_catalog(tx, &st, &caller, &h.id, "stretch")?;
            let ca_catalog = merged_catalog(tx, &st, &caller, &h.id, "cardio_activity")?;
            let ex_names = name_map(&ex_catalog, false);
            let st_names = name_map(&st_catalog, false);
            let ca_names = name_map(&ca_catalog, true);

            let profile = load_visible_own_records(tx, &st, &caller, &h.id, "training_profile", "updated_utc DESC, id DESC")?
                .into_iter()
                .next()
                .and_then(|r| r.fields.get("profile").cloned())
                .unwrap_or(Value::Null);

            let goals: Vec<Value> = load_visible_own_records(tx, &st, &caller, &h.id, "goal", "title ASC, id ASC")?
                .into_iter()
                .map(|r| {
                    json!({
                        "id": r.id,
                        "app_id": app_id(&r),
                        "title": r.fields.get("title").cloned().unwrap_or(Value::Null),
                        "metric_type": r.fields.get("metric_type").cloned().unwrap_or(Value::Null),
                        "target": r.fields.get("target").cloned().unwrap_or(Value::Null),
                        "cardio_filter": r.fields.get("cardio_filter").cloned().unwrap_or(Value::Null),
                        "selected": r.fields.get("selected").cloned().unwrap_or(Value::Null),
                    })
                })
                .collect();

            let equipment_items: Vec<Value> = load_visible_own_records(tx, &st, &caller, &h.id, "equipment", "name ASC, id ASC")?
                .into_iter()
                .map(|r| {
                    json!({
                        "id": r.id,
                        "app_id": app_id(&r),
                        "name": r.fields.get("name").cloned().unwrap_or(Value::Null),
                        "catalog_kind": r.fields.get("catalog_kind").cloned().unwrap_or(Value::Null),
                        "modalities": r.fields.get("modalities").cloned().unwrap_or_else(|| json!([])),
                        "details": r.fields.get("details").cloned().unwrap_or_else(|| json!({})),
                    })
                })
                .collect();

            let saved_workout_recs = load_visible_own_records(tx, &st, &caller, &h.id, "workout", "name ASC, id ASC")?;
            let saved_by_id: HashMap<String, (String, String, usize)> = saved_workout_recs
                .iter()
                .map(|r| {
                    let seg_len = r.fields.get("segments").and_then(Value::as_array).map_or(0, Vec::len);
                    (r.id.clone(), (app_id(r).to_string(), r.str("name").unwrap_or("").to_string(), seg_len))
                })
                .collect();
            let workouts: Vec<Value> = saved_workout_recs
                .into_iter()
                .map(|r| {
                    let segs = r.fields.get("segments").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
                    json!({
                        "id": r.id,
                        "app_id": app_id(&r),
                        "version": r.version,
                        "name": r.fields.get("name").cloned().unwrap_or(Value::Null),
                        "description": r.fields.get("description").cloned().unwrap_or(Value::Null),
                        "source_label": r.fields.get("source_label").cloned().unwrap_or(Value::Null),
                        "tags": r.fields.get("tags").cloned().unwrap_or_else(|| json!([])),
                        "updated_utc": r.updated_utc,
                        "segment_count": segs.len(),
                        "segments_summary": workout_segments_summary(segs, &ex_names, &st_names, &ca_names),
                    })
                })
                .collect();

            let programs: Vec<Value> = load_visible_own_records(tx, &st, &caller, &h.id, "program", "name ASC, id ASC")?
                .into_iter()
                .map(|r| {
                    let aid = app_id(&r).to_string();
                    let is_active = prefs.active_program_id.as_deref() == Some(aid.as_str())
                        || prefs.active_program_id.as_deref() == Some(r.id.as_str());
                    json!({
                        "id": r.id,
                        "app_id": aid,
                        "version": r.version,
                        "name": r.fields.get("name").cloned().unwrap_or(Value::Null),
                        "description": r.fields.get("description").cloned().unwrap_or(Value::Null),
                        "is_active": is_active,
                        "weekly_schedule": r.fields.get("weekly_schedule").cloned().unwrap_or_else(|| json!([])),
                    })
                })
                .collect();

            let open_requests = crate::coach_requests::load_open_requests(tx, &h.id, &caller.user_id)?;
            let pending_workout_drafts: Vec<Value> = load_pending_workout_drafts(tx, &caller, &h.id, &saved_by_id)?
                .into_iter()
                .map(|d| {
                    json!({
                        "draft_id": d.draft_id,
                        "target_id": d.target_id,
                        "workout_id": d.workout_app_id,
                        "name": d.name,
                        "segment_count": d.segment_count,
                        "note": d.note,
                        "updated_utc": d.updated_utc,
                        "drafted_by": d.drafted_by,
                    })
                })
                .collect();
            let latest_coach_review = latest_coach_review_summary(tx, &st, &caller, &h.id)?;
            let lifts = recent_lifts(tx, &st, &caller, &h.id, &now_utc, &ex_names)?;

            Ok(json!({
                "household": slug,
                "private_records_visible": private_ok,
                "units": {
                    "weight": prefs.weight_unit,
                    "distance": prefs.distance_unit,
                    "storage_weight": "kg",
                },
                "training_profile": profile,
                "goals": goals,
                "equipment": {
                    "gym_membership": prefs.gym_membership,
                    "enabled_packs": prefs.enabled_packs,
                    "items": equipment_items,
                },
                "program_strategy": prefs.program_strategy,
                "workouts": workouts,
                "programs": programs,
                "open_requests": open_requests,
                "pending_workout_drafts": pending_workout_drafts,
                "latest_coach_review": latest_coach_review,
                "recent_lifts": lifts,
            }))
        })
        .await?;
    Ok(Json(out).into_response())
}

fn push_err(errors: &mut Vec<Value>, path: impl Into<String>, message: impl Into<String>) {
    errors.push(json!({"path": path.into(), "message": message.into()}));
}

fn push_warn(warnings: &mut Vec<Value>, path: impl Into<String>, code: &'static str, message: impl Into<String>) {
    warnings.push(json!({"path": path.into(), "code": code, "message": message.into()}));
}

fn scan_forbidden_keys(v: &Value, path: &str, errors: &mut Vec<Value>) {
    match v {
        Value::Object(map) => {
            for (k, val) in map {
                let norm = k.replace('_', "").to_ascii_lowercase();
                let next_path = if path.is_empty() { k.clone() } else { format!("{path}.{k}") };
                if FORBIDDEN_KEYS.contains(&norm.as_str()) {
                    push_err(errors, &next_path, "Forbidden sensitive or session-log field inside a planned workout.");
                } else {
                    scan_forbidden_keys(val, &next_path, errors);
                }
            }
        }
        Value::Array(arr) => {
            for (i, val) in arr.iter().enumerate() {
                scan_forbidden_keys(val, &format!("{path}[{i}]"), errors);
            }
        }
        _ => {}
    }
}

fn num_as_f64(v: &Value) -> Option<f64> {
    v.as_f64().filter(|x| x.is_finite())
}

fn as_pos_int(v: &Value) -> Option<i64> {
    v.as_i64().filter(|n| *n > 0)
        .or_else(|| v.as_f64().filter(|f| f.is_finite() && *f > 0.0 && f.fract() == 0.0).map(|f| f as i64))
}

fn as_nonneg_int(v: &Value) -> Option<i64> {
    v.as_i64().filter(|n| *n >= 0)
        .or_else(|| v.as_f64().filter(|f| f.is_finite() && *f >= 0.0 && f.fract() == 0.0).map(|f| f as i64))
}

fn required_catalog_kind_for(equipment: &str) -> Option<&'static str> {
    match equipment {
        "barbell" => Some("BARBELL"),
        "dumbbell" => Some("DUMBBELLS"),
        "kettlebell" => Some("KETTLEBELLS"),
        "machine" => Some("CABLE_STATION"),
        _ => None,
    }
}

fn avoided_pattern_match(pattern: &str, name_lower: &str) -> bool {
    match pattern {
        "heavy_overhead" => ["overhead press", "military press", "arnold press", "push press", "shoulder press"].iter().any(|p| name_lower.contains(p)),
        "deep_knee_flexion" => ["squat", "lunge", "pistol"].iter().any(|p| name_lower.contains(p)),
        "spinal_axial_loading" => ["back squat", "front squat", "barbell deadlift", "conventional deadlift", "sumo deadlift", "good morning"].iter().any(|p| name_lower.contains(p)) || name_lower == "deadlift",
        "high_impact_plyo" => ["box jump", "jump squat", "burpee", "plyo"].iter().any(|p| name_lower.contains(p)),
        _ => false,
    }
}

fn check_positive_num(obj: &Map<String, Value>, key: &str, path: &str, errors: &mut Vec<Value>) -> Option<i64> {
    match obj.get(key) {
        None | Some(Value::Null) => None,
        Some(v) => match as_pos_int(v) {
            Some(n) => Some(n),
            None => {
                push_err(errors, format!("{path}.{key}"), format!("{key} must be a positive integer."));
                None
            }
        },
    }
}

fn check_nonneg_num(obj: &Map<String, Value>, key: &str, path: &str, errors: &mut Vec<Value>) -> Option<i64> {
    match obj.get(key) {
        None | Some(Value::Null) => None,
        Some(v) => match as_nonneg_int(v) {
            Some(n) => Some(n),
            None => {
                push_err(errors, format!("{path}.{key}"), format!("{key} must be a non-negative integer."));
                None
            }
        },
    }
}

fn check_nonneg_real(obj: &Map<String, Value>, key: &str, path: &str, errors: &mut Vec<Value>) {
    if let Some(v) = obj.get(key).filter(|v| !v.is_null()) {
        if num_as_f64(v).is_none_or(|x| x < 0.0) {
            push_err(errors, format!("{path}.{key}"), format!("{key} must be a non-negative number."));
        }
    }
}

fn estimate_weight_seconds(p: Option<&Map<String, Value>>, include_after_exercise: bool) -> i64 {
    let Some(p) = p else {
        return 3 * DEFAULT_WEIGHT_SET_SECONDS;
    };
    let sets = p.get("sets").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
    let total_sets = if !sets.is_empty() {
        sets.len() as i64
    } else {
        p.get("setCount").and_then(as_pos_int).unwrap_or(3)
    }
    .max(1);
    let working_rest = p.get("restBetweenSetsSeconds").and_then(as_nonneg_int).unwrap_or(0);
    let between_sets = if working_rest > 0 && total_sets > 1 {
        if sets.iter().any(|s| s.get("warmup").and_then(Value::as_bool) == Some(true)) {
            let warmup_rest = working_rest.min(WARMUP_REST_MAX_SECONDS);
            (0..sets.len().saturating_sub(1))
                .map(|i| if sets[i].get("warmup").and_then(Value::as_bool) == Some(true) { warmup_rest } else { working_rest })
                .sum()
        } else {
            working_rest * (total_sets - 1)
        }
    } else {
        0
    };
    let after = if include_after_exercise {
        p.get("restAfterExerciseSeconds").and_then(as_nonneg_int).unwrap_or(0)
    } else {
        0
    };
    let per_set = match p.get("mode").and_then(Value::as_str) {
        Some("time_based") => p.get("durationSeconds").and_then(as_pos_int).unwrap_or(DEFAULT_WEIGHT_SET_SECONDS),
        Some("max_reps") => DEFAULT_MAX_REPS_SECONDS,
        _ => p.get("durationSeconds").and_then(as_pos_int).unwrap_or(DEFAULT_WEIGHT_SET_SECONDS),
    };
    total_sets * per_set + between_sets + after
}

fn estimate_cardio_seconds(c: &Map<String, Value>) -> i64 {
    if let Some(secs) = c.get("durationSeconds").and_then(as_pos_int) {
        return secs;
    }
    if let Some(mins) = c.get("durationMinutes").and_then(as_pos_int) {
        return mins * 60;
    }
    if let Some(legs) = c.get("legs").and_then(Value::as_array) {
        let sum: i64 = legs
            .iter()
            .filter_map(Value::as_object)
            .map(|l| l.get("durationSeconds").or_else(|| l.get("targetSeconds")).and_then(as_pos_int).unwrap_or(0))
            .sum();
        if sum > 0 {
            return sum;
        }
    }
    20 * 60
}

fn estimate_mobility_seconds(item: &Map<String, Value>) -> i64 {
    let hold = item.get("holdSeconds").and_then(as_pos_int).unwrap_or(30);
    let sides = if item.get("perSide").and_then(Value::as_bool) == Some(true) { 2 } else { 1 };
    hold * sides
}

async fn check_workout_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
    b: Bytes,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let root = json_object(&b)?;
    let workout_obj = match root.get("workout") {
        Some(Value::Object(m)) => m.clone(),
        Some(_) => return Err(invalid("workout")),
        None => root,
    };
    let st = s.clone();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let private_ok = private_allowed(&caller);
            let prefs = read_safe_prefs(tx, &caller, &h.id)?;
            let enabled_packs: BTreeSet<&str> = prefs.enabled_packs.iter().map(String::as_str).collect();

            let ex_catalog = merged_catalog(tx, &st, &caller, &h.id, "exercise")?;
            let st_catalog = merged_catalog(tx, &st, &caller, &h.id, "stretch")?;
            let ca_catalog = merged_catalog(tx, &st, &caller, &h.id, "cardio_activity")?;

            let ex_by_id: HashMap<&str, &Value> = ex_catalog.iter().filter_map(|e| Some((e.get("id")?.as_str()?, e))).collect();
            let stretch_ids: BTreeSet<&str> = st_catalog.iter().filter_map(|e| e.get("id")?.as_str()).collect();
            let cardio_ids: BTreeSet<String> = ca_catalog.iter().filter_map(|e| Some(e.get("id")?.as_str()?.to_ascii_lowercase())).collect();

            let owned_equipment = load_visible_own_records(tx, &st, &caller, &h.id, "equipment", "id ASC")?;
            let owned_kinds: BTreeSet<String> = owned_equipment
                .iter()
                .filter_map(|r| r.str("catalog_kind").map(str::to_string))
                .collect();
            let check_home_equipment = private_ok && prefs.gym_membership == Some(false) && !owned_equipment.is_empty();

            let profile = load_visible_own_records(tx, &st, &caller, &h.id, "training_profile", "updated_utc DESC, id DESC")?
                .into_iter()
                .next()
                .and_then(|r| r.fields.get("profile").and_then(Value::as_object).cloned());
            let typical_minutes = profile.as_ref().and_then(|p| p.get("typicalSessionMinutes")).and_then(as_pos_int);
            let avoid_patterns: Vec<String> = profile
                .as_ref()
                .and_then(|p| p.get("avoidMovementPatterns"))
                .and_then(Value::as_array)
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
                .map(str::to_string)
                .collect();

            let mut errors = Vec::new();
            let mut warnings = Vec::new();

            scan_forbidden_keys(&Value::Object(workout_obj.clone()), "", &mut errors);

            match workout_obj.get("name").and_then(Value::as_str).map(str::trim) {
                Some(n) if !n.is_empty() && n.chars().count() <= 200 => {}
                Some(n) if n.chars().count() > 200 => push_err(&mut errors, "name", "Workout name must be at most 200 characters."),
                _ => push_err(&mut errors, "name", "Workout name is required."),
            }

            let mut segment_count = 0usize;
            let mut item_count = 0usize;
            let mut estimated_seconds: i64 = 0;

            match workout_obj.get("segments") {
                Some(Value::Array(segs)) if !segs.is_empty() => {
                    segment_count = segs.len();
                    for (si, seg_val) in segs.iter().enumerate() {
                        let seg_path = format!("segments[{si}]");
                        let Some(seg) = seg_val.as_object() else {
                            push_err(&mut errors, &seg_path, "Segment must be an object.");
                            continue;
                        };
                        if seg.get("id").and_then(Value::as_str).map(str::trim).is_none_or(str::is_empty) {
                            push_warn(&mut warnings, format!("{seg_path}.id"), "missing_id", "Add a stable id to each segment so future edits diff cleanly.");
                        }
                        let kind = seg.get("kind").and_then(Value::as_str).unwrap_or("");
                        if !SEGMENT_KINDS.contains(&kind) {
                            push_err(&mut errors, format!("{seg_path}.kind"), "Unknown segment kind.");
                        }
                        let round_based = kind == "superset" || kind == "circuit";
                        let rounds = match seg.get("rounds") {
                            None | Some(Value::Null) => 1,
                            Some(v) => match as_pos_int(v) {
                                Some(n) => n,
                                None => {
                                    push_err(&mut errors, format!("{seg_path}.rounds"), "rounds must be a positive integer.");
                                    1
                                }
                            },
                        };
                        let Some(items) = seg.get("items").and_then(Value::as_array) else {
                            push_err(&mut errors, format!("{seg_path}.items"), "items must be an array.");
                            continue;
                        };
                        let mut seg_seconds: i64 = 0;
                        for (ii, item_val) in items.iter().enumerate() {
                            item_count += 1;
                            let ip = format!("{seg_path}.items[{ii}]");
                            let Some(item) = item_val.as_object() else {
                                push_err(&mut errors, &ip, "Item must be an object.");
                                continue;
                            };
                            if item.get("id").and_then(Value::as_str).map(str::trim).is_none_or(str::is_empty) {
                                push_warn(&mut warnings, format!("{ip}.id"), "missing_id", "Add a stable id to each item so future edits diff cleanly.");
                            }
                            let itype = item.get("type").and_then(Value::as_str).unwrap_or("");
                            if !ITEM_TYPES.contains(&itype) {
                                push_err(&mut errors, format!("{ip}.type"), "Unknown item type.");
                                continue;
                            }
                            if round_based && itype != "weight" {
                                push_warn(&mut warnings, &ip, "phone_compatibility", "Supersets and circuits on the phone run weight items only.");
                            }
                            match itype {
                                "weight" => {
                                    let ex_id = item.get("exerciseId").and_then(Value::as_str).map(str::trim).unwrap_or("");
                                    let ex_meta = if ex_id.is_empty() {
                                        push_err(&mut errors, format!("{ip}.exerciseId"), "exerciseId is required.");
                                        None
                                    } else {
                                        match ex_by_id.get(ex_id) {
                                            Some(meta) => Some(*meta),
                                            None => {
                                                push_err(&mut errors, format!("{ip}.exerciseId"), "Unknown exerciseId in the visible catalog.");
                                                None
                                            }
                                        }
                                    };
                                    if let Some(meta) = ex_meta {
                                        let ex_name = display_name(meta);
                                        let ex_name_lower = ex_name.to_ascii_lowercase();
                                        let eq = meta.get("equipment").and_then(Value::as_str).unwrap_or("");
                                        if check_home_equipment {
                                            if let Some(needed) = required_catalog_kind_for(eq) {
                                                if !owned_kinds.contains(needed) {
                                                    push_warn(
                                                        &mut warnings,
                                                        format!("{ip}.exerciseId"),
                                                        "equipment_mismatch",
                                                        format!("{ex_name} uses {eq} equipment, which is not in your listed home gear."),
                                                    );
                                                }
                                            }
                                        }
                                        if private_ok {
                                            if let Some(pid) = meta.get("exercisePackId").and_then(Value::as_str).filter(|p| !p.is_empty()) {
                                                if !enabled_packs.contains(pid) {
                                                    push_warn(
                                                        &mut warnings,
                                                        format!("{ip}.exerciseId"),
                                                        "disabled_pack",
                                                        format!("{ex_name} belongs to specialty pack '{pid}', which is not enabled."),
                                                    );
                                                }
                                            }
                                        }
                                        for pat in &avoid_patterns {
                                            if avoided_pattern_match(pat, &ex_name_lower) {
                                                push_warn(
                                                    &mut warnings,
                                                    format!("{ip}.exerciseId"),
                                                    "profile_alignment",
                                                    format!("{ex_name} may conflict with avoided movement pattern '{pat}'."),
                                                );
                                            }
                                        }
                                    }
                                    if let Some(alts) = item.get("alternativeExerciseIds").and_then(Value::as_array) {
                                        for (ai, alt) in alts.iter().enumerate() {
                                            match alt.as_str().map(str::trim) {
                                                Some(id) if !id.is_empty() && ex_by_id.contains_key(id) => {}
                                                _ => push_err(&mut errors, format!("{ip}.alternativeExerciseIds[{ai}]"), "Unknown alternative exerciseId."),
                                            }
                                        }
                                    }
                                    let p = item.get("prescription").and_then(Value::as_object);
                                    if let Some(p) = p {
                                        let pp = format!("{ip}.prescription");
                                        if let Some(mode) = p.get("mode").and_then(Value::as_str) {
                                            if !WEIGHT_MODES.contains(&mode) {
                                                push_err(&mut errors, format!("{pp}.mode"), "Unknown weight prescription mode.");
                                            }
                                        }
                                        let set_count = check_positive_num(p, "setCount", &pp, &mut errors);
                                        check_positive_num(p, "targetReps", &pp, &mut errors);
                                        let rmin = check_positive_num(p, "repRangeMin", &pp, &mut errors);
                                        let rmax = check_positive_num(p, "repRangeMax", &pp, &mut errors);
                                        if let (Some(lo), Some(hi)) = (rmin, rmax) {
                                            if lo > hi {
                                                push_err(&mut errors, format!("{pp}.repRangeMin"), "repRangeMin cannot exceed repRangeMax.");
                                            }
                                        }
                                        check_nonneg_real(p, "targetWeightKg", &pp, &mut errors);
                                        check_nonneg_num(p, "targetRir", &pp, &mut errors);
                                        check_positive_num(p, "durationSeconds", &pp, &mut errors);
                                        let rest_between = check_nonneg_num(p, "restBetweenSetsSeconds", &pp, &mut errors);
                                        let rest_after = check_nonneg_num(p, "restAfterExerciseSeconds", &pp, &mut errors);
                                        let mut has_warmup = false;
                                        if let Some(sets_val) = p.get("sets").filter(|v| !v.is_null()) {
                                            match sets_val.as_array() {
                                                Some(sets) => {
                                                    for (set_i, set_v) in sets.iter().enumerate() {
                                                        let sp = format!("{pp}.sets[{set_i}]");
                                                        let Some(set_obj) = set_v.as_object() else {
                                                            push_err(&mut errors, &sp, "Set entry must be an object.");
                                                            continue;
                                                        };
                                                        if let Some(wv) = set_obj.get("warmup").filter(|v| !v.is_null()) {
                                                            match wv.as_bool() {
                                                                Some(true) => has_warmup = true,
                                                                Some(false) => {}
                                                                None => push_err(&mut errors, format!("{sp}.warmup"), "warmup must be a boolean."),
                                                            }
                                                        }
                                                        check_nonneg_num(set_obj, "reps", &sp, &mut errors);
                                                        check_nonneg_num(set_obj, "targetReps", &sp, &mut errors);
                                                        check_nonneg_real(set_obj, "weightKg", &sp, &mut errors);
                                                        check_nonneg_real(set_obj, "targetWeightKg", &sp, &mut errors);
                                                        check_nonneg_num(set_obj, "durationSeconds", &sp, &mut errors);
                                                        check_nonneg_num(set_obj, "targetDurationSeconds", &sp, &mut errors);
                                                        check_nonneg_num(set_obj, "rir", &sp, &mut errors);
                                                    }
                                                }
                                                None => push_err(&mut errors, format!("{pp}.sets"), "sets must be an array."),
                                            }
                                        }
                                        if round_based {
                                            let effective_sets = p.get("sets").and_then(Value::as_array).map(|a| a.len() as i64).or(set_count).unwrap_or(1);
                                            if effective_sets > 1 && effective_sets != rounds {
                                                push_warn(
                                                    &mut warnings,
                                                    &pp,
                                                    "phone_compatibility",
                                                    "In a superset or circuit the phone runs one set per round, using the first set's targets.",
                                                );
                                            }
                                            if has_warmup {
                                                push_warn(
                                                    &mut warnings,
                                                    &pp,
                                                    "phone_compatibility",
                                                    "Supersets and circuits run one set per round without warm-ups. Move this lift to a straight_sets segment to keep warm-ups.",
                                                );
                                            }
                                            if rest_between.unwrap_or(0) > 0 || rest_after.unwrap_or(0) > 0 {
                                                push_warn(
                                                    &mut warnings,
                                                    &pp,
                                                    "phone_compatibility",
                                                    "Per-lift rest isn't used in a superset or circuit; use the segment's restPolicy instead.",
                                                );
                                            }
                                        }
                                    }
                                    seg_seconds += estimate_weight_seconds(p, !round_based);
                                }
                                "cardio" => {
                                    let Some(cardio) = item.get("cardio").and_then(Value::as_object) else {
                                        push_err(&mut errors, format!("{ip}.cardio"), "cardio object is required.");
                                        continue;
                                    };
                                    let act = cardio.get("activity").and_then(Value::as_str).map(str::trim).unwrap_or("");
                                    if act.is_empty() || !cardio_ids.contains(&act.to_ascii_lowercase()) {
                                        push_err(&mut errors, format!("{ip}.cardio.activity"), "Unknown cardio activity in the visible catalog.");
                                    }
                                    if let Some(mode) = cardio.get("mode").and_then(Value::as_str) {
                                        if !CARDIO_MODES.contains(&mode) {
                                            push_err(&mut errors, format!("{ip}.cardio.mode"), "Unknown cardio mode.");
                                        }
                                    }
                                    check_positive_num(cardio, "durationMinutes", &format!("{ip}.cardio"), &mut errors);
                                    check_positive_num(cardio, "durationSeconds", &format!("{ip}.cardio"), &mut errors);
                                    seg_seconds += estimate_cardio_seconds(cardio);
                                }
                                "mobility" => {
                                    let cid = item.get("catalogId").and_then(Value::as_str).map(str::trim).unwrap_or("");
                                    if cid.is_empty() || !stretch_ids.contains(cid) {
                                        push_err(&mut errors, format!("{ip}.catalogId"), "Unknown stretch catalogId in the visible catalog.");
                                    }
                                    check_positive_num(item, "holdSeconds", &ip, &mut errors);
                                    seg_seconds += estimate_mobility_seconds(item);
                                }
                                "rest" => {
                                    if let Some(sec) = check_positive_num(item, "durationSeconds", &ip, &mut errors) {
                                        seg_seconds += sec;
                                    } else if !item.contains_key("durationSeconds") {
                                        push_err(&mut errors, format!("{ip}.durationSeconds"), "durationSeconds is required.");
                                    }
                                }
                                "note" => {
                                    if item.get("text").and_then(Value::as_str).map(str::trim).is_none_or(str::is_empty) {
                                        push_err(&mut errors, format!("{ip}.text"), "Note text is required.");
                                    }
                                    seg_seconds += DEFAULT_NOTE_SECONDS;
                                }
                                _ => {}
                            }
                        }
                        if round_based {
                            let policy = seg.get("restPolicy").and_then(Value::as_object);
                            let between = policy.and_then(|p| p.get("restBetweenItemsSeconds")).and_then(as_nonneg_int).unwrap_or(0);
                            let after_round = policy.and_then(|p| p.get("restAfterRoundSeconds")).and_then(as_nonneg_int).unwrap_or(0);
                            let between_total = between * (items.len().saturating_sub(1) as i64);
                            estimated_seconds += (seg_seconds + between_total) * rounds + after_round * (rounds - 1).max(0);
                        } else {
                            estimated_seconds += seg_seconds;
                        }
                        estimated_seconds += seg.get("restAfterSeconds").and_then(as_nonneg_int).unwrap_or(0);
                    }
                }
                Some(Value::Array(_)) => push_err(&mut errors, "segments", "At least one segment is required."),
                _ => push_err(&mut errors, "segments", "segments must be a non-empty array."),
            }

            let estimated_minutes = (estimated_seconds + 59) / 60;
            if let Some(target_min) = typical_minutes {
                if estimated_minutes > target_min + 15 {
                    push_warn(
                        &mut warnings,
                        "segments",
                        "profile_alignment",
                        format!("Estimated duration ({estimated_minutes} min) exceeds typicalSessionMinutes ({target_min} min) by more than 15 min."),
                    );
                }
            }

            Ok(json!({
                "valid": errors.is_empty(),
                "errors": errors,
                "warnings": warnings,
                "estimated_seconds": estimated_seconds,
                "estimated_minutes": estimated_minutes,
                "segment_count": segment_count,
                "item_count": item_count,
            }))
        })
        .await?;
    Ok(Json(out).into_response())
}

const PROGRAM_BLOCK_KINDS: &[&str] = &[
    "workout",
    "rest",
    "custom",
    "weight",
    "cardio",
    "stretch_routine",
    "stretch_catalog",
    "heat_cold",
    "flex_training",
    "other",
];

async fn check_program_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
    b: Bytes,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let root = json_object(&b)?;
    let program_obj = match root.get("program") {
        Some(Value::Object(m)) => m.clone(),
        Some(_) => return Err(invalid("program")),
        None => root,
    };
    let st = s.clone();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let saved_workout_recs = load_visible_own_records(tx, &st, &caller, &h.id, "workout", "name ASC, id ASC")?;
            let mut saved_by_id: HashMap<String, (String, String, usize)> = HashMap::new();
            let mut saved_by_app_id: HashMap<String, (String, String, usize)> = HashMap::new();
            for rec in &saved_workout_recs {
                let aid = app_id(rec).to_string();
                let name = rec.str("name").unwrap_or("").to_string();
                let seg_len = rec.fields.get("segments").and_then(Value::as_array).map_or(0, Vec::len);
                saved_by_id.insert(rec.id.clone(), (aid.clone(), name.clone(), seg_len));
                saved_by_app_id.insert(aid, (rec.id.clone(), name, seg_len));
            }

            let pending_drafts = load_pending_workout_drafts(tx, &caller, &h.id, &saved_by_id)?;
            let mut pending_by_app_id: HashMap<String, &PendingWorkoutDraft> = HashMap::new();
            let mut pending_by_draft_id: HashMap<String, &PendingWorkoutDraft> = HashMap::new();
            for d in &pending_drafts {
                pending_by_draft_id.insert(d.draft_id.clone(), d);
                if let Some(ref wid) = d.workout_app_id {
                    pending_by_app_id.entry(wid.clone()).or_insert(d);
                }
            }

            let profile = load_visible_own_records(tx, &st, &caller, &h.id, "training_profile", "updated_utc DESC, id DESC")?
                .into_iter()
                .next()
                .and_then(|r| r.fields.get("profile").and_then(Value::as_object).cloned());
            let typical_days = profile.as_ref().and_then(|p| p.get("typicalTrainingDaysPerWeek")).and_then(as_pos_int);

            let mut errors = Vec::new();
            let mut warnings = Vec::new();
            scan_forbidden_keys(&Value::Object(program_obj.clone()), "", &mut errors);

            match program_obj.get("name").and_then(Value::as_str).map(str::trim) {
                Some(n) if !n.is_empty() && n.chars().count() <= 200 => {}
                Some(n) if n.chars().count() > 200 => push_err(&mut errors, "name", "Program name must be at most 200 characters."),
                _ => push_err(&mut errors, "name", "Program name is required."),
            }

            let mut seen_days: BTreeSet<i64> = BTreeSet::new();
            let mut scheduled_days: BTreeSet<i64> = BTreeSet::new();
            let mut day_workouts: BTreeMap<i64, Vec<String>> = BTreeMap::new();
            let mut referenced_workout_ids: BTreeSet<String> = BTreeSet::new();
            let mut referenced_pending_map: BTreeMap<String, Value> = BTreeMap::new();
            let mut total_workout_blocks: usize = 0;

            let schedule_val = match program_obj.get("weekly_schedule") {
                Some(v) => Some(v),
                None if program_obj.contains_key("weeklySchedule") => {
                    push_err(&mut errors, "weekly_schedule", "Use snake_case 'weekly_schedule' instead of 'weeklySchedule'.");
                    None
                }
                None => {
                    push_err(&mut errors, "weekly_schedule", "weekly_schedule must be an array of day objects.");
                    None
                }
            };

            if let Some(val) = schedule_val {
                match val.as_array() {
                    None => push_err(&mut errors, "weekly_schedule", "weekly_schedule must be an array."),
                    Some(days) => {
                        for (di, day_val) in days.iter().enumerate() {
                            let dp = format!("weekly_schedule[{di}]");
                            let Some(day) = day_val.as_object() else {
                                push_err(&mut errors, &dp, "Each day entry must be an object.");
                                continue;
                            };
                            let dow = match day.get("dayOfWeek").and_then(as_pos_int) {
                                Some(n) if (1..=7).contains(&n) => {
                                    if !seen_days.insert(n) {
                                        push_err(&mut errors, format!("{dp}.dayOfWeek"), format!("Duplicate dayOfWeek {n}."));
                                        continue;
                                    }
                                    n
                                }
                                _ => {
                                    push_err(&mut errors, format!("{dp}.dayOfWeek"), "dayOfWeek must be an integer from 1 (Monday) to 7 (Sunday).");
                                    continue;
                                }
                            };
                            let Some(blocks) = day.get("blocks").and_then(Value::as_array) else {
                                push_err(&mut errors, format!("{dp}.blocks"), "blocks must be an array.");
                                continue;
                            };
                            let mut seen_on_day: BTreeSet<String> = BTreeSet::new();
                            for (bi, block_val) in blocks.iter().enumerate() {
                                let bp = format!("{dp}.blocks[{bi}]");
                                let Some(block) = block_val.as_object() else {
                                    push_err(&mut errors, &bp, "Block must be an object.");
                                    continue;
                                };
                                if block.get("id").and_then(Value::as_str).map(str::trim).is_none_or(str::is_empty) {
                                    push_warn(&mut warnings, format!("{bp}.id"), "missing_id", "Add a stable id to each block so edits diff cleanly.");
                                }
                                let kind = block.get("kind").and_then(Value::as_str).unwrap_or("");
                                if !PROGRAM_BLOCK_KINDS.contains(&kind) {
                                    push_err(&mut errors, format!("{bp}.kind"), format!("Unknown block kind '{kind}'."));
                                    continue;
                                }
                                if kind != "workout" && kind != "rest" {
                                    push_warn(&mut warnings, format!("{bp}.kind"), "planner_visibility", "The web Planner currently displays 'workout' blocks; other block kinds remain stored in the schedule.");
                                }
                                if kind != "workout" {
                                    continue;
                                }
                                total_workout_blocks += 1;
                                scheduled_days.insert(dow);
                                let wid = block.get("workoutId").and_then(Value::as_str).map(str::trim).unwrap_or("");
                                if wid.is_empty() {
                                    push_err(&mut errors, format!("{bp}.workoutId"), "workoutId is required for workout blocks.");
                                    continue;
                                }
                                if let Some((_, name, seg_len)) = saved_by_app_id.get(wid) {
                                    referenced_workout_ids.insert(wid.to_string());
                                    if *seg_len == 0 {
                                        push_warn(&mut warnings, format!("{bp}.workoutId"), "empty_workout", format!("Saved workout '{name}' has no segments yet."));
                                    }
                                } else if let Some((aid, name, _)) = saved_by_id.get(wid).filter(|(aid, _, _)| aid != wid) {
                                    push_err(&mut errors, format!("{bp}.workoutId"), format!("Use workout app_id '{aid}' for '{name}' instead of its server record id."));
                                    continue;
                                } else if let Some(draft) = pending_by_app_id.get(wid) {
                                    referenced_workout_ids.insert(wid.to_string());
                                    referenced_pending_map.entry(draft.draft_id.clone()).or_insert_with(|| {
                                        json!({
                                            "draft_id": draft.draft_id,
                                            "workout_id": wid,
                                            "name": draft.name,
                                        })
                                    });
                                    if draft.segment_count == 0 {
                                        push_warn(&mut warnings, format!("{bp}.workoutId"), "empty_workout", format!("Pending workout draft '{}' has no segments yet.", draft.name));
                                    }
                                } else if pending_by_draft_id.contains_key(wid) {
                                    push_err(&mut errors, format!("{bp}.workoutId"), "Do not use a draft id as workoutId; set external_id: \"client:<id>\" on the workout draft and reference <id>.");
                                    continue;
                                } else {
                                    push_err(&mut errors, format!("{bp}.workoutId"), format!("Unknown workoutId '{wid}'. Use a saved workout app_id or a pending workout draft's client id."));
                                    continue;
                                }

                                if !seen_on_day.insert(wid.to_string()) {
                                    push_warn(&mut warnings, format!("{bp}.workoutId"), "duplicate_workout_on_day", format!("Workout '{wid}' is scheduled more than once on day {dow}."));
                                }
                                day_workouts.entry(dow).or_default().push(wid.to_string());
                            }
                        }
                    }
                }
            }

            let planned_days = scheduled_days.len() as i64;
            let rest_days = (7 - planned_days).max(0);
            if total_workout_blocks == 0 && errors.is_empty() {
                push_warn(&mut warnings, "weekly_schedule", "empty_schedule", "This weekly plan has no workout blocks scheduled.");
            }
            for (d1, d2) in [(1, 2), (2, 3), (3, 4), (4, 5), (5, 6), (6, 7), (7, 1)] {
                let s1: BTreeSet<&str> = day_workouts.get(&d1).into_iter().flatten().map(String::as_str).collect();
                let s2: BTreeSet<&str> = day_workouts.get(&d2).into_iter().flatten().map(String::as_str).collect();
                for wid in s1.intersection(&s2) {
                    push_warn(&mut warnings, "weekly_schedule", "consecutive_repeat", format!("Workout '{wid}' is scheduled on consecutive days ({d1} and {d2})."));
                }
            }
            if let Some(target_days) = typical_days {
                if planned_days > target_days + 1 {
                    push_warn(
                        &mut warnings,
                        "weekly_schedule",
                        "profile_alignment",
                        format!("Planned training days ({planned_days}) exceed typicalTrainingDaysPerWeek ({target_days}) by more than 1 day."),
                    );
                } else if target_days >= 2 && planned_days < target_days - 1 {
                    push_warn(
                        &mut warnings,
                        "weekly_schedule",
                        "profile_alignment",
                        format!("Planned training days ({planned_days}) are fewer than typicalTrainingDaysPerWeek ({target_days}) by more than 1 day."),
                    );
                }
            }

            Ok(json!({
                "valid": errors.is_empty(),
                "errors": errors,
                "warnings": warnings,
                "planned_days": planned_days,
                "rest_days": rest_days,
                "total_workout_blocks": total_workout_blocks,
                "referenced_workout_ids": referenced_workout_ids.into_iter().collect::<Vec<_>>(),
                "referenced_pending_drafts": referenced_pending_map.into_values().collect::<Vec<_>>(),
            }))
        })
        .await?;
    Ok(Json(out).into_response())
}
