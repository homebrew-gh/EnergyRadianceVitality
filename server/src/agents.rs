//! A person's agents (SCHEMA §5): what each may see of heart rate, and how one writes a coach review.
//! The keys themselves are the crate's `mcp` tokens.

use axum::body::Bytes;
use axum::extract::{Path, State as AxState};
use axum::http::Method;
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::{params, OptionalExtension, Transaction};
use serde_json::{json, Map, Value};

use homebrew_server::auth::Caller;
use homebrew_server::routes::{json_object, Access, Ctx, RouteTable, Scope};
use homebrew_server::{ApiError, ApiResult, State};

use crate::ai::prompts;
use crate::types::invalid;

pub fn register(t: &mut RouteTable) {
    t.add(Method::GET, "/agents", Access::Session, list_route);
    t.add(Method::PATCH, "/agents/{id}", Access::Session, set_route);
    t.add(Method::PUT, "/coach", Access::Session, choose_route);
    t.add(Method::GET, "/coach-guide", Access::Token(Scope::Read), guide_route);
}

/// Whether this agent's key was given heart rate. Off until its person turns it on.
pub fn sees_heart_rate(tx: &Transaction<'_>, caller: &Caller) -> rusqlite::Result<bool> {
    let on = tx.prepare_cached("SELECT heart_rate FROM agent_access WHERE token_id = ?1")?.query_row([&caller.token_id], |r| r.get(0)).optional()?;
    Ok(on.unwrap_or(false))
}

const COACHES: &[&str] = &["MAPLE", "AGENT", "OFF"];

/// Who coaches this person: the server's AI service unless they chose otherwise.
pub async fn coach_of(s: &State, user: &str) -> ApiResult<String> {
    let user = user.to_string();
    let c = s.db.read(move |tx| -> ApiResult<Option<String>> { Ok(tx.query_row("SELECT coach FROM coach_choices WHERE user_id = ?1", [&user], |r| r.get(0)).optional()?) }).await?;
    Ok(c.unwrap_or_else(|| COACHES[0].into()))
}

async fn choose_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, b: Bytes) -> ApiResult<Response> {
    let me = ctx.caller()?.user_id.clone();
    let m = json_object(&b)?;
    let coach = *m.get("coach").and_then(Value::as_str).and_then(|c| COACHES.iter().find(|x| **x == c)).ok_or_else(|| invalid("coach"))?;
    s.db
        .write(move |tx| -> ApiResult<usize> {
            Ok(tx.execute("INSERT INTO coach_choices (user_id, coach) VALUES (?1, ?2) ON CONFLICT (user_id) DO UPDATE SET coach = excluded.coach", params![me, coach])?)
        })
        .await?;
    Ok(Json(json!({"coach": coach})).into_response())
}

/// Take everything measured about heart rate out of a logged session: figures, zones and
/// recordings. A target in the plan it followed stays.
pub fn hide_heart_rate(v: &mut Map<String, Value>) {
    v.retain(|k, _| !k.replace('_', "").to_ascii_lowercase().contains("heartrate"));
    for x in v.values_mut() {
        inside(x);
    }
}

fn inside(v: &mut Value) {
    match v {
        Value::Object(m) => hide_heart_rate(m),
        Value::Array(a) => {
            a.retain(|x| x["role"] != json!("heart_rate"));
            a.iter_mut().for_each(inside);
        }
        _ => {}
    }
}

async fn list_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>) -> ApiResult<Response> {
    let me = ctx.caller()?.user_id.clone();
    let agents = s
        .db
        .read(move |tx| -> ApiResult<Vec<Value>> {
            let mut st = tx.prepare(
                "SELECT t.id, t.label, t.created_utc, t.last_used_utc, COALESCE(a.heart_rate, 0), t.allowed_visibilities_json LIKE '%\"private\"%'
                 FROM auth_tokens t LEFT JOIN agent_access a ON a.token_id = t.id WHERE t.user_id = ?1 AND t.kind = 'mcp' ORDER BY t.created_utc DESC, t.id",
            )?;
            let rows = st.query_map([&me], |r| {
                Ok(json!({"id": r.get::<_, String>(0)?, "label": r.get::<_, String>(1)?, "created_utc": r.get::<_, String>(2)?, "last_used_utc": r.get::<_, Option<String>>(3)?,
                    "heart_rate": r.get::<_, bool>(4)?, "private_records": r.get::<_, bool>(5)?}))
            })?;
            Ok(rows.collect::<Result<_, _>>()?)
        })
        .await?;
    Ok(Json(json!({"agents": agents})).into_response())
}

async fn set_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, Path(id): Path<String>, b: Bytes) -> ApiResult<Response> {
    let me = ctx.caller()?.user_id.clone();
    let on = json_object(&b)?.get("heart_rate").and_then(Value::as_bool).ok_or_else(|| invalid("heart_rate"))?;
    s.db
        .write(move |tx| -> ApiResult<()> {
            let n = tx.execute(
                "INSERT INTO agent_access (token_id, heart_rate) SELECT id, ?3 FROM auth_tokens WHERE id = ?1 AND user_id = ?2 AND kind = 'mcp'
                 ON CONFLICT (token_id) DO UPDATE SET heart_rate = excluded.heart_rate",
                params![id, me, on],
            )?;
            if n == 0 { Err(ApiError::NotFound) } else { Ok(()) }
        })
        .await?;
    Ok(Json(json!({"heart_rate": on})).into_response())
}

/// How to write a review that the apps can show. The same for everyone, so it holds nobody's data.
async fn guide_route() -> ApiResult<Response> {
    Ok(Json(json!({"guide": prompts::agent_guide(), "prompt_version": prompts::PROMPT_VERSION})).into_response())
}
