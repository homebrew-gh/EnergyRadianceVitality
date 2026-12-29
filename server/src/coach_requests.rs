//! Coaching request queue: lets an athlete queue workout/plan requests or draft feedback
//! for their external MCP agent, which reads open requests and marks them fulfilled.

use axum::body::Bytes;
use axum::extract::{Path, Query, State as AxState};
use axum::http::{Method, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::{params, OptionalExtension, Row, Transaction};
use serde_json::{json, Map, Value};
use std::collections::HashMap;

use homebrew_server::accounts::household_tx;
use homebrew_server::routes::{json_object, Access, Ctx, RouteTable, Scope};
use homebrew_server::util::new_id;
use homebrew_server::{ApiError, ApiResult, State};

use crate::types::invalid;

const KINDS: &[&str] = &["workout_edit", "workout_create", "plan_suggest", "draft_feedback"];
const STATUSES: &[&str] = &["open", "fulfilled", "dismissed"];
const MAX_PROMPT_CHARS: usize = 2_000;
const MAX_CHIPS: usize = 12;
const MAX_CHIP_CHARS: usize = 80;
const MAX_TARGET_ID_CHARS: usize = 200;
const LIST_LIMIT: i64 = 100;

const COLS: &str = "id, kind, status, target_workout_id, target_program_id, target_draft_id, prompt, chips_json, fulfilled_draft_id, fulfilled_by, created_utc, updated_utc";

pub fn register(t: &mut RouteTable) {
    t.add(Method::GET, "/households/{slug}/coach-requests", Access::Token(Scope::Read), list_route);
    t.add(Method::POST, "/households/{slug}/coach-requests", Access::Session, create_route);
    t.add(Method::PATCH, "/households/{slug}/coach-requests/{id}", Access::Token(Scope::Draft), patch_route);
    t.add(Method::DELETE, "/households/{slug}/coach-requests/{id}", Access::Session, delete_route);
}

fn row_to_json(r: &Row<'_>) -> rusqlite::Result<Value> {
    let chips_raw: String = r.get(7)?;
    let chips: Value = serde_json::from_str(&chips_raw).unwrap_or_else(|_| json!([]));
    Ok(json!({
        "id": r.get::<_, String>(0)?,
        "kind": r.get::<_, String>(1)?,
        "status": r.get::<_, String>(2)?,
        "target_workout_id": r.get::<_, Option<String>>(3)?,
        "target_program_id": r.get::<_, Option<String>>(4)?,
        "target_draft_id": r.get::<_, Option<String>>(5)?,
        "prompt": r.get::<_, String>(6)?,
        "chips": chips,
        "fulfilled_draft_id": r.get::<_, Option<String>>(8)?,
        "fulfilled_by": r.get::<_, Option<String>>(9)?,
        "created_utc": r.get::<_, String>(10)?,
        "updated_utc": r.get::<_, String>(11)?,
    }))
}

/// Returns the caller's open requests in this household, newest first.
pub fn load_open_requests(tx: &Transaction<'_>, household_id: &str, user_id: &str) -> rusqlite::Result<Vec<Value>> {
    let mut stmt = tx.prepare(&format!(
        "SELECT {COLS} FROM coach_requests
         WHERE household_id = ?1 AND user_id = ?2 AND status = 'open'
         ORDER BY created_utc DESC, id DESC LIMIT ?3"
    ))?;
    let rows = stmt.query_map(params![household_id, user_id, LIST_LIMIT], row_to_json)?;
    rows.collect()
}

fn opt_id(m: &Map<String, Value>, key: &'static str) -> ApiResult<Option<String>> {
    match m.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                Ok(None)
            } else if trimmed.chars().count() > MAX_TARGET_ID_CHARS {
                Err(invalid(key))
            } else {
                Ok(Some(trimmed.to_string()))
            }
        }
        Some(_) => Err(invalid(key)),
    }
}

fn parse_chips(m: &Map<String, Value>) -> ApiResult<Vec<String>> {
    let Some(v) = m.get("chips").filter(|v| !v.is_null()) else {
        return Ok(Vec::new());
    };
    let Some(arr) = v.as_array() else {
        return Err(invalid("chips"));
    };
    if arr.len() > MAX_CHIPS {
        return Err(invalid("chips"));
    }
    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        let Some(s) = item.as_str() else {
            return Err(invalid("chips"));
        };
        let trimmed = s.trim();
        if trimmed.is_empty() || trimmed.chars().count() > MAX_CHIP_CHARS {
            return Err(invalid("chips"));
        }
        out.push(trimmed.to_string());
    }
    Ok(out)
}

async fn list_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
    Query(q): Query<HashMap<String, String>>,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let status_filter = match q.get("status").map(|v| v.trim().to_ascii_lowercase()).as_deref() {
        None | Some("") | Some("open") => Some("open".to_string()),
        Some("fulfilled") => Some("fulfilled".to_string()),
        Some("dismissed") => Some("dismissed".to_string()),
        Some("all") => None,
        Some(_) => return Err(invalid("status")),
    };
    let requests = s
        .db
        .read(move |tx| -> ApiResult<Vec<Value>> {
            let h = household_tx(tx, &caller, &slug)?;
            if let Some(status) = status_filter {
                let mut stmt = tx.prepare(&format!(
                    "SELECT {COLS} FROM coach_requests
                     WHERE household_id = ?1 AND user_id = ?2 AND status = ?3
                     ORDER BY created_utc DESC, id DESC LIMIT ?4"
                ))?;
                let rows = stmt.query_map(params![h.id, caller.user_id, status, LIST_LIMIT], row_to_json)?;
                Ok(rows.collect::<Result<_, _>>()?)
            } else {
                let mut stmt = tx.prepare(&format!(
                    "SELECT {COLS} FROM coach_requests
                     WHERE household_id = ?1 AND user_id = ?2
                     ORDER BY created_utc DESC, id DESC LIMIT ?3"
                ))?;
                let rows = stmt.query_map(params![h.id, caller.user_id, LIST_LIMIT], row_to_json)?;
                Ok(rows.collect::<Result<_, _>>()?)
            }
        })
        .await?;
    Ok(Json(json!({ "requests": requests })).into_response())
}

async fn create_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path(slug): Path<String>,
    b: Bytes,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let m = json_object(&b)?;
    let kind = m
        .get("kind")
        .and_then(Value::as_str)
        .filter(|k| KINDS.contains(k))
        .ok_or_else(|| invalid("kind"))?
        .to_string();
    let prompt = m
        .get("prompt")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|p| !p.is_empty() && p.chars().count() <= MAX_PROMPT_CHARS)
        .ok_or_else(|| invalid("prompt"))?
        .to_string();
    let chips = parse_chips(&m)?;
    let target_workout_id = opt_id(&m, "target_workout_id")?;
    let target_program_id = opt_id(&m, "target_program_id")?;
    let target_draft_id = opt_id(&m, "target_draft_id")?;
    let now = s.now();
    let id = new_id();
    let chips_json = serde_json::to_string(&chips).map_err(ApiError::internal)?;
    let created = s
        .db
        .write(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            tx.execute(
                "INSERT INTO coach_requests (id, household_id, user_id, kind, status, target_workout_id, target_program_id, target_draft_id, prompt, chips_json, created_utc, updated_utc)
                 VALUES (?1, ?2, ?3, ?4, 'open', ?5, ?6, ?7, ?8, ?9, ?10, ?10)",
                params![id, h.id, caller.user_id, kind, target_workout_id, target_program_id, target_draft_id, prompt, chips_json, now],
            )?;
            let row = tx.query_row(&format!("SELECT {COLS} FROM coach_requests WHERE id = ?1"), [&id], row_to_json)?;
            Ok(row)
        })
        .await?;
    Ok((StatusCode::CREATED, Json(created)).into_response())
}

async fn patch_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path((slug, id)): Path<(String, String)>,
    b: Bytes,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let m = json_object(&b)?;
    let status = match m.get("status") {
        None => None,
        Some(Value::String(st)) if STATUSES.contains(&st.as_str()) => Some(st.clone()),
        Some(_) => return Err(invalid("status")),
    };
    if !caller.is_person() && status.as_deref() != Some("fulfilled") {
        return Err(ApiError::BadRequest("Agents may only mark a request as fulfilled."));
    }
    if caller.is_person() && status.is_none() && !m.contains_key("fulfilled_draft_id") {
        return Err(invalid("status"));
    }
    let has_fulfilled_draft = m.contains_key("fulfilled_draft_id");
    let fulfilled_draft_id = opt_id(&m, "fulfilled_draft_id")?;
    let now = s.now();
    let updated = s
        .db
        .write(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let existing: Option<(String, Option<String>, Option<String>)> = tx
                .query_row(
                    "SELECT status, fulfilled_draft_id, fulfilled_by FROM coach_requests WHERE id = ?1 AND household_id = ?2 AND user_id = ?3",
                    params![id, h.id, caller.user_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            let Some((cur_status, cur_draft, cur_by)) = existing else {
                return Err(ApiError::NotFound);
            };
            let next_status = status.unwrap_or(cur_status);
            let next_draft = if has_fulfilled_draft { fulfilled_draft_id } else { cur_draft };
            let next_by = if !caller.is_person() && next_status == "fulfilled" {
                Some(caller.provenance())
            } else if next_status == "open" {
                None
            } else {
                cur_by
            };
            tx.execute(
                "UPDATE coach_requests
                 SET status = ?1, fulfilled_draft_id = ?2, fulfilled_by = ?3, updated_utc = ?4
                 WHERE id = ?5 AND household_id = ?6 AND user_id = ?7",
                params![next_status, next_draft, next_by, now, id, h.id, caller.user_id],
            )?;
            let row = tx.query_row(&format!("SELECT {COLS} FROM coach_requests WHERE id = ?1"), [&id], row_to_json)?;
            Ok(row)
        })
        .await?;
    Ok(Json(updated).into_response())
}

async fn delete_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path((slug, id)): Path<(String, String)>,
) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    s.db.write(move |tx| -> ApiResult<()> {
        let h = household_tx(tx, &caller, &slug)?;
        let n = tx.execute(
            "DELETE FROM coach_requests WHERE id = ?1 AND household_id = ?2 AND user_id = ?3",
            params![id, h.id, caller.user_id],
        )?;
        if n == 0 {
            Err(ApiError::NotFound)
        } else {
            Ok(())
        }
    })
    .await?;
    Ok(StatusCode::NO_CONTENT.into_response())
}
