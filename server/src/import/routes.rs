//! The import's routes (SCHEMA §8). Each answers only the person whose import it is.

use std::collections::HashMap;
use std::io::{Seek, SeekFrom, Write};
use std::path::PathBuf;

use axum::body::Bytes;
use axum::extract::{Path, Query, State as AxState};
use axum::http::{Method, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Map, Value};

use homebrew_server::accounts::household_tx;
use homebrew_server::auth::Caller;
use homebrew_server::records::{import_rows, Created};
use homebrew_server::routes::{Access, Ctx, RouteOpts, RouteTable};
use homebrew_server::util::new_id;
use homebrew_server::{ApiError, ApiResult, State};

use super::phone::Item;
use super::{allowed, cleanup, import_row, run, Options, IMPORTER};

/// The largest part of an upload.
pub const PART: usize = 16 * 1024 * 1024;
/// The largest export.
const LARGEST: u64 = 16 * 1024 * 1024 * 1024;

pub fn register(t: &mut RouteTable) {
    // The router is built before anything is served.
    cleanup(t.state());
    let part = RouteOpts { access: Access::Session, max_body: PART, binary_body: true };
    t.add(Method::POST, "/households/{slug}/import/files", Access::Session, start_file);
    t.add_with(Method::PUT, "/households/{slug}/import/files/{id}", part, put_part);
    t.add(Method::POST, "/households/{slug}/import/runs", Access::Session, start_run);
    t.add(Method::GET, "/households/{slug}/import/runs", Access::Session, runs_route);
    t.add(Method::GET, "/households/{slug}/import/runs/{id}", Access::Session, run_route);
    t.add(Method::GET, "/households/{slug}/import/items", Access::Session, items_route);
    t.add(Method::GET, "/households/{slug}/import/items/file", Access::Session, file_route);
    t.add(Method::POST, "/households/{slug}/import/items/accept", Access::Session, accept_route);
}

/// Where an upload is: its name holds whose it is, so nobody else can reach it.
fn part_path(s: &State, caller: &Caller, id: &str) -> ApiResult<PathBuf> {
    let id = uuid::Uuid::parse_str(id).map_err(|_| ApiError::NotFound)?;
    let data = s.data.as_ref().ok_or_else(|| ApiError::internal("no data folder"))?;
    Ok(data.staging().join(format!("part-{}-{id}", caller.user_id)))
}

async fn may(s: &State, caller: &Caller, slug: &str) -> ApiResult<()> {
    let (c, slug) = (caller.clone(), slug.to_string());
    s.db.read(move |tx| allowed(tx, &c, &slug).map(|_| ())).await
}

/// Begin an upload: `{}` answers `{"id", "part_bytes"}`.
async fn start_file(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>) -> ApiResult<Response> {
    let caller = ctx.caller()?;
    may(&s, caller, &slug).await?;
    cleanup(&s);
    let id = new_id();
    std::fs::File::create_new(part_path(&s, caller, &id)?).map_err(ApiError::internal)?;
    Ok((StatusCode::CREATED, Json(json!({"id": id, "part_bytes": PART}))).into_response())
}

/// `PUT …?offset=`: the bytes from there on. Sending a part again is harmless; leaving a gap is refused.
async fn put_part(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path((slug, id)): Path<(String, String)>, Query(q): Query<HashMap<String, String>>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?;
    may(&s, caller, &slug).await?;
    let offset: u64 = q.get("offset").and_then(|o| o.parse().ok()).ok_or(ApiError::Validation("offset".into()))?;
    let mut f = std::fs::OpenOptions::new().write(true).open(part_path(&s, caller, &id)?).map_err(|_| ApiError::NotFound)?;
    let have = f.metadata().map_err(ApiError::internal)?.len();
    if offset > have {
        return Err(ApiError::Validation("offset".into()));
    }
    if offset + b.len() as u64 > LARGEST {
        return Err(ApiError::TooLarge);
    }
    f.seek(SeekFrom::Start(offset)).and_then(|_| f.write_all(&b)).map_err(ApiError::internal)?;
    Ok(Json(json!({"bytes": have.max(offset + b.len() as u64)})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Start {
    phone: String,
    relay: Option<String>,
    #[serde(default)]
    dry_run: bool,
    #[serde(default)]
    accept_incomplete: Vec<String>,
}

fn parse<T: serde::de::DeserializeOwned>(b: &Bytes) -> ApiResult<T> {
    serde_json::from_slice(b).map_err(|_| ApiError::BadRequest("invalid request body"))
}

async fn start_run(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let q: Start = parse(&b)?;
    let phone = part_path(&s, &caller, &q.phone)?;
    let relay = q.relay.as_deref().map(|r| part_path(&s, &caller, r)).transpose()?;
    if !phone.exists() || relay.as_ref().is_some_and(|r| !r.exists()) {
        return Err(ApiError::NotFound);
    }
    let opts = Options { dry: q.dry_run, accept_incomplete: q.accept_incomplete };
    // On its own, so it ends the same way when the browser stops waiting: its report is in the runs.
    let work = tokio::spawn(async move {
        let rep = run(&s, &caller, &slug, &phone, relay.as_deref(), opts).await?;
        // Kept after a dry run or a refusal, so the same upload can be used for the real one.
        if !q.dry_run && rep["status"] == "ok" {
            for f in [Some(phone), relay].into_iter().flatten() {
                let _ = std::fs::remove_file(f);
            }
        }
        Ok::<_, ApiError>(rep)
    });
    let rep = work.await.map_err(ApiError::internal)??;
    Ok(Json(rep).into_response())
}

const RUN_COLS: &str = "id, started_utc, finished_utc, dry_run, status, phone_sha256, relay_sha256, phone_complete, relay_complete, report_json";

fn run_json(r: &rusqlite::Row<'_>, full: bool) -> rusqlite::Result<Value> {
    let mut v = json!({
        "id": r.get::<_, String>(0)?, "started_utc": r.get::<_, String>(1)?, "finished_utc": r.get::<_, String>(2)?, "dry_run": r.get::<_, bool>(3)?,
        "status": r.get::<_, String>(4)?, "phone_sha256": r.get::<_, String>(5)?, "relay_sha256": r.get::<_, Option<String>>(6)?,
        "phone_complete": r.get::<_, bool>(7)?, "relay_complete": r.get::<_, Option<bool>>(8)?,
    });
    if full {
        v["report"] = serde_json::from_str(&r.get::<_, String>(9)?).unwrap_or(Value::Null);
    }
    Ok(v)
}

/// The caller's own runs, newest first.
async fn runs_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let runs = s
        .db
        .read(move |tx| -> ApiResult<Vec<Value>> {
            let h = household_tx(tx, &caller, &slug)?;
            let mut st = tx.prepare(&format!("SELECT {RUN_COLS} FROM import_runs WHERE household_id = ?1 AND user_id = ?2 ORDER BY id DESC LIMIT 100"))?;
            let v = st.query_map(params![h.id, caller.user_id], |r| run_json(r, false))?.collect::<Result<_, _>>()?;
            Ok(v)
        })
        .await?;
    Ok(Json(json!({"runs": runs})).into_response())
}

async fn run_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path((slug, id)): Path<(String, String)>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let run = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let sql = format!("SELECT {RUN_COLS} FROM import_runs WHERE household_id = ?1 AND user_id = ?2 AND id = ?3");
            tx.query_row(&sql, params![h.id, caller.user_id, id], |r| run_json(r, true)).optional()?.ok_or(ApiError::NotFound)
        })
        .await?;
    Ok(Json(run).into_response())
}

/// Entries that need a look, with what they say: `?outcome=`, and `after=` for the next page.
async fn items_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, Query(q): Query<HashMap<String, String>>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let outcome = q.get("outcome").cloned().ok_or(ApiError::Validation("outcome".into()))?;
    let after: i64 = q.get("after").map_or(Ok(0), |a| a.parse()).map_err(|_| ApiError::Validation("after".into()))?;
    let v = s
        .db
        .read(move |tx| -> ApiResult<Value> {
            let h = household_tx(tx, &caller, &slug)?;
            let mut st = tx.prepare(
                "SELECT rowid, source, record_type, app_id, place, outcome, why, target_id, kept_json, kept_sha256, other_json FROM import_items
                 WHERE household_id = ?1 AND user_id = ?2 AND outcome = ?3 AND rowid > ?4 ORDER BY rowid LIMIT 51",
            )?;
            // JSON as JSON; text that isn't stays text.
            let open = |t: Option<String>| t.map(|t| serde_json::from_str(&t).unwrap_or(Value::String(t)));
            let mut items = st
                .query_map(params![h.id, caller.user_id, outcome, after], |r| {
                    Ok((
                        r.get::<_, i64>(0)?,
                        json!({
                            "source": r.get::<_, String>(1)?, "record_type": r.get::<_, String>(2)?, "app_id": r.get::<_, String>(3)?, "place": r.get::<_, String>(4)?,
                            "outcome": r.get::<_, String>(5)?, "why": r.get::<_, Option<String>>(6)?, "record_id": r.get::<_, Option<String>>(7)?,
                            "kept": open(r.get(8)?), "kept_sha256": r.get::<_, Option<String>>(9)?, "other": open(r.get(10)?),
                        }),
                    ))
                })?
                .collect::<Result<Vec<_>, _>>()?;
            let more = items.len() > 50;
            items.truncate(50);
            let next = more.then(|| items.last().map(|i| i.0)).flatten();
            // The copy that was used is the record itself; name it for the side that wasn't.
            for (_, i) in &mut items {
                if i["record_id"].is_null() {
                    let id: Option<String> = tx
                        .query_row(
                            "SELECT target_id FROM import_items WHERE household_id = ?1 AND user_id = ?2 AND record_type = ?3 AND app_id = ?4 AND target_id IS NOT NULL LIMIT 1",
                            params![h.id, caller.user_id, i["record_type"].as_str(), i["app_id"].as_str()],
                            |r| r.get(0),
                        )
                        .optional()?;
                    i["record_id"] = json!(id);
                }
            }
            Ok(json!({"items": items.into_iter().map(|i| i.1).collect::<Vec<_>>(), "next": next}))
        })
        .await?;
    Ok(Json(v).into_response())
}

/// `?sha256=`: something unreadable that was too large for its row, to the person it was imported for.
async fn file_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, Query(q): Query<HashMap<String, String>>) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let sha = q.get("sha256").cloned().ok_or(ApiError::Validation("sha256".into()))?;
    let (data, st) = (s.data.as_ref().ok_or_else(|| ApiError::internal("no data folder"))?.files(), s.clone());
    let sha = st
        .db
        .read(move |tx| -> ApiResult<String> {
            let h = household_tx(tx, &caller, &slug)?;
            // The stored spelling, never the caller's, becomes a path.
            tx.query_row("SELECT kept_sha256 FROM import_items WHERE household_id = ?1 AND user_id = ?2 AND kept_sha256 = ?3", params![h.id, caller.user_id, sha], |r| r.get(0))
                .optional()?
                .ok_or(ApiError::NotFound)
        })
        .await?;
    let bytes = tokio::fs::read(data.join(&sha[..2]).join(&sha[2..4]).join(&sha)).await.map_err(|_| ApiError::NotFound)?;
    let as_file = [("content-type", "application/octet-stream"), ("content-disposition", "attachment"), ("cache-control", "no-store")];
    Ok((as_file, bytes).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Accept {
    /// One entry, or without it every leftover of the type.
    app_id: Option<String>,
    record_type: String,
}

/// Bring in entries an import held back, from the copy it kept.
async fn accept_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(slug): Path<String>, b: Bytes) -> ApiResult<Response> {
    let caller = ctx.caller()?.clone();
    let q: Accept = parse(&b)?;
    let st = s.clone();
    let n = s
        .db
        .write(move |tx| -> ApiResult<usize> {
            let h = allowed(tx, &caller, &slug)?;
            let rt = st.app.record(&q.record_type).ok_or(ApiError::Validation("record_type".into()))?;
            let found: Vec<(String, String, String)> = tx
                .prepare(
                    "SELECT source, app_id, kept_json FROM import_items WHERE household_id = ?1 AND user_id = ?2 AND record_type = ?3 AND outcome = 'held_back'
                     AND kept_json IS NOT NULL AND (app_id = ?4 OR ?4 IS NULL AND why = 'leftover') ORDER BY source, app_id",
                )?
                .query_map(params![h.id, caller.user_id, rt.name, q.app_id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
                .collect::<Result<_, _>>()?;
            if found.is_empty() {
                return Err(ApiError::NotFound);
            }
            for (source, app_id, kept) in &found {
                let kept: Value = serde_json::from_str(kept).map_err(ApiError::internal)?;
                let part = |k: &str| kept[k].as_object().cloned();
                let entry: Map<String, Value> = part("entry").ok_or(ApiError::Validation("app_id".into()))?;
                let int = |k: &str| entry.get(k).and_then(Value::as_i64).filter(|n| *n > 0);
                let item = Item {
                    rtype: rt.name, counted: "", n: 0, app_id: app_id.clone(), files: vec![], link: part("link"), hash: String::new(),
                    created: int("createdAtEpochSeconds"), modified: int("lastModifiedEpochSeconds"), seen: None, note: None, entry,
                };
                let made = import_rows(tx, &st, IMPORTER, &caller, &slug, vec![import_row(&st, &item, &st.now())?])?;
                let id = made.into_iter().next().map(|c| match c { Created::New(r) | Created::Existing(r) => r.id });
                tx.execute(
                    "UPDATE import_items SET outcome = 'written', why = 'accepted', kept_json = NULL, target_id = ?6
                     WHERE household_id = ?1 AND user_id = ?2 AND source = ?3 AND record_type = ?4 AND app_id = ?5",
                    params![h.id, caller.user_id, source, rt.name, app_id, id],
                )?;
            }
            Ok(found.len())
        })
        .await?;
    Ok(Json(json!({"accepted": n})).into_response())
}
