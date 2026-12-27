//! ERV's own routes (SCHEMA §3.2). Each answers only from records the caller can see
//! (B §16 rule 2).

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::{Path, Query, State as AxState};
use axum::http::{Method, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::types::Value as SqlValue;
use rusqlite::{params, params_from_iter, OptionalExtension};
use serde_json::{json, Map, Value};

use homebrew_server::accounts::household_tx;
use homebrew_server::records::{self, Created};
use homebrew_server::routes::{Access, Ctx, RouteTable, Scope};
use homebrew_server::{ApiError, ApiResult, State};

use crate::files;
use crate::types::{invalid, HISTORY};

pub fn register(t: &mut RouteTable) {
    t.add(Method::POST, "/households/{slug}/sync/match", Access::Session, match_route);
    t.add(Method::GET, "/households/{slug}/sync/counts", Access::Session, counts_route);
    t.add(Method::POST, "/households/{slug}/sync/held", Access::Session, held_route);
    t.add(Method::POST, "/households/{slug}/sync/history", Access::Session, history_route);
    t.add(Method::POST, "/households/{slug}/share", Access::Session, share_route);
    t.add(Method::GET, "/link-targets", Access::Token(Scope::Peer), targets_route);
}

fn body(b: &Bytes) -> ApiResult<Map<String, Value>> {
    match serde_json::from_slice(b) {
        Ok(Value::Object(m)) => Ok(m),
        _ => Err(ApiError::BadRequest(homebrew_server::error::bad::BODY)),
    }
}

/// `m[k]` as a list of at most `most` strings; `None` when it isn't sent.
fn strings(m: &Map<String, Value>, k: &str, most: usize) -> ApiResult<Option<Vec<String>>> {
    match m.get(k) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Array(a)) if a.len() <= most => a.iter().map(|x| x.as_str().map(str::to_string).ok_or_else(|| invalid(k))).collect::<Result<_, _>>().map(Some),
        _ => Err(invalid(k)),
    }
}

/// `{type, app_ids}`: what the server knows of each of the caller's own app ids.
async fn match_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let m = body(&b)?;
    let st = s.clone();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Vec<Value>> {
            let h = household_tx(tx, &caller, &slug)?;
            let rt = m.get("type").and_then(Value::as_str).and_then(|t| st.app.record(t)).ok_or_else(|| invalid("type"))?;
            let ids = strings(&m, "app_ids", 500)?.ok_or_else(|| invalid("app_ids"))?;
            // One pass over the person's records of this type, deleted ones included.
            let mut found: HashMap<String, (String, i64, bool)> = HashMap::new();
            let mut st = tx.prepare(&format!(
                "SELECT COALESCE(substr(external_id, 8), id), id, version, deleted_utc IS NULL FROM {}
                 WHERE household_id = ?1 AND creator_user_id = ?2 AND owner_user_id = ?2
                   AND COALESCE(substr(external_id, 8), id) IN (SELECT value FROM json_each(?3))",
                rt.table
            ))?;
            let rows = st.query_map(params![h.id, caller.user_id, json!(ids).to_string()], |r| Ok((r.get::<_, String>(0)?, (r.get(1)?, r.get(2)?, r.get(3)?))))?;
            for row in rows {
                let (app_id, rec) = row?;
                // One made again after it was deleted is here.
                if !found.get(&app_id).is_some_and(|f| f.2) {
                    found.insert(app_id, rec);
                }
            }
            let mut gone = tx.prepare("SELECT 1 FROM deleted_app_ids WHERE household_id = ?1 AND user_id = ?2 AND record_type = ?3 AND app_id = ?4")?;
            ids.into_iter()
                .map(|a| {
                    Ok(match found.get(&a) {
                        Some((id, version, true)) => json!({"app_id": a, "state": "here", "id": id, "version": version, "edited": *version > 1}),
                        Some(_) => json!({"app_id": a, "state": "deleted"}),
                        None if gone.exists(params![h.id, caller.user_id, rt.name, a])? => json!({"app_id": a, "state": "deleted"}),
                        None => json!({"app_id": a, "state": "unknown"}),
                    })
                })
                .collect()
        })
        .await?;
    Ok(Json(json!({"matches": out})).into_response())
}

/// How many of the caller's own records of each type there are, for the phone to show before it
/// connects and to compare afterwards.
async fn counts_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let st = s.clone();
    let out = s
        .db
        .read(move |tx| -> ApiResult<Map<String, Value>> {
            let h = household_tx(tx, &caller, &slug)?;
            let mut out = Map::new();
            for t in st.app.records.iter() {
                let n: i64 = tx.query_row(
                    &format!("SELECT count(*) FROM {} WHERE household_id = ?1 AND owner_user_id = ?2 AND deleted_utc IS NULL", t.table),
                    params![h.id, caller.user_id],
                    |r| r.get(0),
                )?;
                out.insert(t.name.to_string(), n.into());
            }
            Ok(out)
        })
        .await?;
    Ok(Json(json!({"counts": out})).into_response())
}

/// `{files: [{record_id, content_sha256}]}`: which of the caller's own files the server really holds.
/// Every one is read from disk, now, because the phone may let go of its copy on this answer.
async fn held_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let m = body(&b)?;
    let rows = s
        .db
        .read(move |tx| -> ApiResult<Vec<(String, String, Option<(String, String)>)>> {
            let h = household_tx(tx, &caller, &slug)?;
            let bad = || invalid("files");
            let asked = m.get("files").and_then(Value::as_array).filter(|a| a.len() <= 100).ok_or_else(bad)?;
            let mut out = vec![];
            for f in asked {
                let get = |k: &str| f.get(k).and_then(Value::as_str).map(str::to_ascii_lowercase).ok_or_else(bad);
                let (rec, content) = (get("record_id")?, get("content_sha256")?);
                let row: Option<(String, String, String)> = tx
                    .query_row(
                        "SELECT role, sha256, record_type FROM record_files WHERE household_id = ?1 AND record_id = ?2 AND content_sha256 = ?3 AND status = 'stored'",
                        params![h.id, rec, content],
                        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                    )
                    .optional()?;
                let mut hit = None;
                if let Some((role, sha, t)) = row {
                    if let Some(rt) = s_record(&t) {
                        let mine: bool = tx.query_row(
                            &format!("SELECT EXISTS (SELECT 1 FROM {rt} WHERE id = ?1 AND owner_user_id = ?2 AND deleted_utc IS NULL)"),
                            params![rec, caller.user_id],
                            |r| r.get(0),
                        )?;
                        hit = mine.then_some((role, sha));
                    }
                }
                out.push((rec, content, hit));
            }
            Ok(out)
        })
        .await?;
    let st = s.clone();
    let out = tokio::task::spawn_blocking(move || {
        rows.into_iter()
            .map(|(rec, content, hit)| {
                let held = hit.is_some_and(|(role, sha)| files::intact(&st, &role, &sha, &content));
                json!({"record_id": rec, "content_sha256": content, "held": held})
            })
            .collect::<Vec<_>>()
    })
    .await
    .map_err(ApiError::internal)?;
    Ok(Json(json!({"files": out})).into_response())
}

/// `{type, record}`: an old Unified Workouts entry from the owner's phone, for a server that never had an
/// import (SCHEMA §9.6). Nothing else makes one, and sending it again makes no second one.
async fn history_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    if !files::is_phone(&caller) {
        return Err(ApiError::Forbidden);
    }
    let mut m = body(&b)?;
    let t = m.get("type").and_then(Value::as_str).filter(|t| HISTORY.contains(t)).ok_or_else(|| invalid("type"))?.to_string();
    let Some(Value::Object(record)) = m.remove("record") else { return Err(invalid("record")) };
    if !record.get("external_id").is_some_and(Value::is_string) {
        return Err(invalid("external_id"));
    }
    let st = s.clone();
    let (status, v) = s
        .db
        .write(move |tx| -> ApiResult<(StatusCode, Value)> {
            let h = household_tx(tx, &caller, &slug)?;
            let rt = st.app.record(&t).ok_or_else(|| invalid("type"))?;
            let (status, r) = match records::create(tx, &st, &caller, &h, rt, record)? {
                Created::New(r) => (StatusCode::CREATED, r),
                Created::Existing(r) => (StatusCode::OK, r),
            };
            Ok((status, records::to_json(tx, &st, &caller, rt, &r, &h.slug)?))
        })
        .await?;
    Ok((status, Json(v)).into_response())
}

/// The table of a type that holds files.
fn s_record(t: &str) -> Option<&'static str> {
    Some(match t {
        "cardio_session" => "cardio_sessions",
        "weight_workout" => "weight_workouts",
        "workout_run" => "workout_runs",
        "unified_session" => "unified_sessions",
        "body_day" => "body_days",
        _ => return None,
    })
}

/// `{visibility, types?, ids?}`: share or unshare many of the caller's own records, all or none.
async fn share_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let m = body(&b)?;
    let vis = m.get("visibility").and_then(Value::as_str).filter(|v| ["private", "household"].contains(v)).ok_or_else(|| invalid("visibility"))?.to_string();
    let (types, ids) = (strings(&m, "types", 1000)?.unwrap_or_default(), strings(&m, "ids", 1000)?.unwrap_or_default());
    if types.is_empty() && ids.is_empty() {
        return Err(invalid("ids"));
    }
    let st = s.clone();
    let changed = s
        .db
        .write(move |tx| -> ApiResult<usize> {
            let h = household_tx(tx, &caller, &slug)?;
            let mut todo = vec![];
            for t in &types {
                let rt = st.app.record(t).ok_or_else(|| invalid("types"))?;
                if rt.always_private && vis == "household" {
                    return Err(invalid("types"));
                }
                let mut q = tx.prepare(&format!("SELECT id FROM {} WHERE household_id = ?1 AND owner_user_id = ?2 AND deleted_utc IS NULL ORDER BY id", rt.table))?;
                for id in q.query_map([&h.id, &caller.user_id], |r| r.get::<_, String>(0))? {
                    todo.push((rt, id?));
                }
            }
            for id in &ids {
                let (rt, r) = records::find_any(tx, &st, &id.to_ascii_lowercase())?.ok_or(ApiError::NotFound)?;
                if r.household_id != h.id || !records::can_see(tx, &caller, &r)? {
                    return Err(ApiError::NotFound);
                }
                if r.owner_user_id != caller.user_id {
                    return Err(ApiError::Forbidden);
                }
                todo.push((rt, r.id));
            }
            let mut n = 0;
            for (rt, id) in todo {
                let r = records::load(tx, rt, &id)?.ok_or(ApiError::NotFound)?;
                if r.visibility != vis {
                    let v = r.version;
                    records::edit(tx, &st, &caller, &h, rt, &r, Map::from_iter([("visibility".to_string(), json!(vis))]), v)?;
                    n += 1;
                }
            }
            Ok(n)
        })
        .await?;
    Ok(Json(json!({"changed": changed})).into_response())
}

/// `?type=equipment&q=`: the caller's own gear that is switched on for CypherLog (SCHEMA §4.1).
async fn targets_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Query(q): Query<HashMap<String, String>>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    if q.get("type").map(String::as_str) != Some("equipment") {
        return Err(invalid("type"));
    }
    let st = s.clone();
    let list = s
        .db
        .read(move |tx| -> ApiResult<Vec<Value>> {
            let rt = st.app.record("equipment").ok_or(ApiError::NotFound)?;
            let (vis, vp) = records::visible_clause(&caller);
            let mut p = vec![SqlValue::Text(q.get("q").map(|x| x.trim().to_lowercase()).unwrap_or_default()), SqlValue::Text(caller.user_id.clone())];
            p.extend(vp);
            let cols = rt.select_cols().split(", ").map(|c| format!("r.{c}")).collect::<Vec<_>>().join(", ");
            let sql = format!(
                "SELECT {cols} FROM equipment r WHERE r.deleted_utc IS NULL AND r.show_in_cypherlog = 1 AND instr(lower(r.name), ?) > 0
                   AND r.owner_user_id = ? AND {vis} ORDER BY lower(r.name), r.id LIMIT 500"
            );
            let rows = tx.prepare(&sql)?.query_map(params_from_iter(p), |r| records::row_to_record(rt, r))?.collect::<Result<Vec<_>, _>>()?;
            let mut out = vec![];
            for r in rows {
                // Also: the key must reach the household, and the person still be in it.
                if records::can_see(tx, &caller, &r)? {
                    out.push(json!({"ref": st.ref_of("equipment", &r.id), "type": "equipment", "name": r.str("name")}));
                }
            }
            Ok(out)
        })
        .await?;
    Ok(Json(json!({"targets": list})).into_response())
}
