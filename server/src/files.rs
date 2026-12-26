//! Detail (SCHEMA §2.4, §2.6): GPS routes, heart rate recordings and body photos. Each is a file in
//! the crate's store, named in `record_files` with what lists need: how many points, when, and a
//! small preview. Lists never open a file.

use std::collections::HashMap;
use std::io::Read;
use std::path::PathBuf;

use axum::extract::{Path, Query, State as AxState};
use axum::http::Method;
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use rusqlite::{params, OptionalExtension, Transaction};
use serde::Deserialize;
use serde_json::value::RawValue;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

use homebrew_server::auth::{Caller, CallerKind};
use homebrew_server::records::{self, Record, WriteCtx};
use homebrew_server::routes::{Access, Ctx, RouteTable, Scope};
use homebrew_server::{ApiError, ApiResult, State};

use crate::types::invalid;

/// The most JSON one recording may hold: more than a week at a point a second.
pub const MAX_DETAIL: usize = 64 * 1024 * 1024;
/// The most points in a preview.
pub const PREVIEW: usize = 200;
/// The most files one record names.
const MAX_FILES: i64 = 200;

/// The kinds of file each type may hold.
pub fn roles(rtype: &str) -> &'static [&'static str] {
    match rtype {
        "cardio_session" => &["gps", "heart_rate"],
        "weight_workout" | "workout_run" | "unified_session" => &["heart_rate"],
        "body_day" => &["photo"],
        _ => &[],
    }
}

// ---- Who sees what (SCHEMA §1.6) ----

/// The owner's phone: a person's own session, sent as a bearer token. The web app's comes in a
/// cookie, and a key or a signed request is neither.
pub fn is_phone(c: &Caller) -> bool {
    c.kind == CallerKind::Session && !c.via_cookie
}

pub fn is_mcp(c: &Caller) -> bool {
    c.kind == CallerKind::Mcp
}

/// Whether `caller`, who can see `rec`, may also see its route, preview and samples.
pub fn may_see_detail(caller: &Caller, rec: &Record) -> bool {
    rec.owner_user_id == caller.user_id || rec.fields.get("share_detail").and_then(Value::as_bool) == Some(true)
}

/// Whether `caller`, who can see `rec`, may open its files of this role. An agent opens no route or
/// photo, and heart rate only when its person said so.
fn may_open(tx: &Transaction<'_>, caller: &Caller, rec: &Record, role: &str) -> rusqlite::Result<bool> {
    Ok(match role {
        "photo" => rec.owner_user_id == caller.user_id && is_phone(caller),
        _ if !may_see_detail(caller, rec) => false,
        "heart_rate" if is_mcp(caller) => crate::agents::sees_heart_rate(tx, caller)?,
        _ => !is_mcp(caller),
    })
}

// ---- Reading a recording ----

pub fn path_of(s: &State, sha: &str) -> Option<PathBuf> {
    (sha.len() == 64).then(|| s.data.as_ref().map(|d| d.files().join(&sha[0..2]).join(&sha[2..4]).join(sha)))?
}

/// Unpack a recording, stopping at the limit. `None`: not one whole gzip file, or too large.
fn unpack(gz: &[u8]) -> Option<Vec<u8>> {
    let mut d = flate2::bufread::GzDecoder::new(gz);
    let mut out = vec![];
    d.by_ref().take(MAX_DETAIL as u64 + 1).read_to_end(&mut out).ok()?;
    (out.len() <= MAX_DETAIL && d.into_inner().is_empty()).then_some(out)
}

#[derive(Deserialize)]
struct Gps<'a> {
    #[serde(borrow)]
    points: Vec<&'a RawValue>,
}
#[derive(Deserialize)]
struct HeartRate<'a> {
    #[serde(borrow)]
    samples: Vec<&'a RawValue>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Point {
    lat: f64,
    lon: f64,
    epoch_seconds: i64,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Sample {
    epoch_seconds: i64,
    bpm: i64,
}

/// A recording's points as they were written.
fn items<'a>(role: &str, json: &'a [u8]) -> Option<Vec<&'a RawValue>> {
    match role {
        "gps" => Some(serde_json::from_slice::<Gps>(json).ok()?.points),
        "heart_rate" => Some(serde_json::from_slice::<HeartRate>(json).ok()?.samples),
        _ => None,
    }
}

/// `most` places spread evenly over `n`, the first and last always among them.
fn spread(n: usize, most: usize) -> Vec<usize> {
    if n <= most {
        return (0..n).collect();
    }
    (0..most).map(|i| i * (n - 1) / (most - 1)).collect()
}

/// What the row keeps of a recording.
pub(crate) struct Facts {
    pub(crate) count: i64,
    first: Option<String>,
    last: Option<String>,
    preview: Option<String>,
}

fn utc(epoch: i64) -> Option<String> {
    time::OffsetDateTime::from_unix_timestamp(epoch).ok().map(homebrew_server::clock::fmt_utc).and_then(|t| homebrew_server::clock::normalize_utc(&t))
}

/// Check every point and work out the row's facts. `None`: not a recording of this role.
pub(crate) fn facts(role: &str, json: &[u8]) -> Option<Facts> {
    let raw = items(role, json)?;
    let mut times = Vec::with_capacity(raw.len());
    let mut small = Vec::with_capacity(raw.len());
    for r in &raw {
        if role == "gps" {
            let p: Point = serde_json::from_str(r.get()).ok()?;
            if !(-90.0..=90.0).contains(&p.lat) || !(-180.0..=180.0).contains(&p.lon) {
                return None;
            }
            times.push(p.epoch_seconds);
            // About a metre: enough to draw with, and a third of the size.
            let short = |v: f64| (v * 1e5).round() / 1e5;
            small.push(json!([short(p.lat), short(p.lon)]));
        } else {
            let s: Sample = serde_json::from_str(r.get()).ok()?;
            times.push(s.epoch_seconds);
            small.push(json!([s.epoch_seconds, s.bpm]));
        }
    }
    let preview: Vec<&Value> = spread(small.len(), PREVIEW).into_iter().map(|i| &small[i]).collect();
    let at = |t: Option<&i64>| -> Option<Option<String>> { t.map_or(Some(None), |t| utc(*t).map(Some)) };
    Some(Facts { count: raw.len() as i64, first: at(times.iter().min())?, last: at(times.iter().max())?, preview: serde_json::to_string(&preview).ok() })
}

// ---- Attaching and removing ----

struct Wanted<'a> {
    role: &'a str,
    sha256: Option<String>,
    content_sha256: Option<String>,
    app_id: Option<&'a str>,
    added_utc: Option<String>,
    item_count: Option<i64>,
    missing: bool,
}

fn hash_of(v: &Value, k: &str) -> ApiResult<Option<String>> {
    match v.get(k) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()) => Ok(Some(s.to_ascii_lowercase())),
        _ => Err(invalid(&format!("files.{k}"))),
    }
}

/// One entry of `files`. Keys it doesn't know are ignored, so the list as it was answered can be
/// sent back.
fn wanted<'a>(rtype: &str, v: &'a Value) -> ApiResult<Wanted<'a>> {
    let role = v.get("role").and_then(Value::as_str).filter(|r| roles(rtype).contains(r)).ok_or_else(|| invalid("files.role"))?;
    let missing = match v.get("status").and_then(Value::as_str) {
        None | Some("stored") => false,
        Some("missing") if role == "photo" => true,
        _ => return Err(invalid("files.status")),
    };
    let app_id = match v.get("app_id") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if !s.is_empty() && s.len() <= 200 && !homebrew_server::util::has_controls(s, false) => Some(s.as_str()),
        _ => return Err(invalid("files.app_id")),
    };
    let added_utc = match v.get("added_utc") {
        None | Some(Value::Null) => None,
        Some(t) => Some(t.as_str().and_then(homebrew_server::clock::normalize_utc).ok_or_else(|| invalid("files.added_utc"))?),
    };
    let item_count = match v.get("item_count") {
        None | Some(Value::Null) => None,
        Some(n) => Some(n.as_i64().ok_or_else(|| invalid("files.item_count"))?),
    };
    let (sha256, content) = (hash_of(v, "sha256")?, hash_of(v, "content_sha256")?);
    let content_sha256 = if role == "photo" { content.or_else(|| sha256.clone()) } else { content };
    if missing && app_id.is_none() {
        return Err(invalid("files.app_id"));
    }
    if !missing && content_sha256.is_none() {
        return Err(invalid("files.content_sha256"));
    }
    Ok(Wanted { role, sha256, content_sha256, app_id, added_utc, item_count, missing })
}

/// Attach files to a record (SCHEMA §1.5): what is already there stays, and nothing is ever removed
/// by leaving it out. Each file must be one the caller uploaded, and its content must be what they
/// say it is.
pub fn add(tx: &Transaction<'_>, ctx: &WriteCtx<'_>, rec: &Record, list: &Value) -> ApiResult<()> {
    let list = list.as_array().ok_or_else(|| invalid("files"))?;
    for v in list {
        let w = wanted(rec.rtype, v)?;
        if w.role == "photo" && !is_phone(ctx.caller) && !matches!(ctx.caller.kind, CallerKind::Importer(_)) {
            return Err(invalid("files.role"));
        }
        // Already here, by content or by the photo's own id.
        let row = |cond: &str, v: &str| {
            tx.query_row(
                &format!("SELECT id, status FROM record_files WHERE record_id = ?1 AND role = ?2 AND {cond} = ?3"),
                params![rec.id, w.role, v],
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
            )
            .optional()
        };
        if let Some(c) = &w.content_sha256 {
            if row("content_sha256", c)?.is_some() {
                continue;
            }
        }
        let slot = match w.app_id {
            Some(a) => row("app_id", a)?,
            None => None,
        };
        match &slot {
            Some(_) if w.missing => continue,
            // This photo id already has other bytes.
            Some((_, status)) if status == "stored" => return Err(invalid("files.app_id")),
            _ => {}
        }
        let (mut stored, mut f) = (None, Facts { count: 0, first: None, last: None, preview: None });
        if !w.missing {
            let sha = w.sha256.as_deref().ok_or_else(|| invalid("files.sha256"))?;
            // Someone else may have uploaded the same bytes; that says nothing to this caller.
            let importer = matches!(ctx.caller.kind, CallerKind::Importer(_));
            if !importer && !homebrew_server::files::uploaded_by(tx, sha, &ctx.caller.user_id, &ctx.household.id)? {
                return Err(invalid("files.sha256"));
            }
            let (bytes, mime) = homebrew_server::files::file_meta(tx, sha)?.ok_or_else(|| invalid("files.sha256"))?;
            let content = w.content_sha256.as_deref().unwrap_or(sha);
            if w.role == "photo" {
                if !mime.starts_with("image/") || content != sha {
                    return Err(invalid("files.sha256"));
                }
            } else {
                let path = path_of(ctx.state, sha).ok_or_else(|| ApiError::internal("no data folder"))?;
                let json = unpack(&std::fs::read(path).map_err(ApiError::internal)?).ok_or_else(|| invalid("files.sha256"))?;
                if homebrew_server::util::sha256_hex(&json) != content {
                    return Err(invalid("files.content_sha256"));
                }
                f = facts(w.role, &json).ok_or_else(|| invalid("files.sha256"))?;
                if w.item_count.is_some_and(|n| n != f.count) {
                    return Err(invalid("files.item_count"));
                }
            }
            stored = Some((sha, content, bytes));
        }
        let count = (w.role != "photo").then_some(f.count);
        if let (Some((id, _)), Some((sha, content, bytes))) = (&slot, stored) {
            tx.execute(
                "UPDATE record_files SET sha256 = ?2, content_sha256 = ?3, bytes = ?4, status = 'stored', added_utc = COALESCE(?5, added_utc) WHERE id = ?1",
                params![id, sha, content, bytes, w.added_utc],
            )?;
            continue;
        }
        let (held, next): (i64, i64) =
            tx.query_row("SELECT count(*), COALESCE(max(position) + 1, 0) FROM record_files WHERE record_id = ?1", [&rec.id], |r| Ok((r.get(0)?, r.get(1)?)))?;
        if held >= MAX_FILES {
            return Err(invalid("files"));
        }
        tx.execute(
            "INSERT INTO record_files (id, household_id, record_type, record_id, role, app_id, sha256, content_sha256, status, bytes,
                                       item_count, first_utc, last_utc, added_utc, preview_json, position, created_utc, created_by)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18)",
            params![
                homebrew_server::util::new_id(),
                rec.household_id,
                rec.rtype,
                rec.id,
                w.role,
                w.app_id,
                stored.map(|s| s.0),
                stored.map(|s| s.1),
                if w.missing { "missing" } else { "stored" },
                stored.map(|s| s.2),
                count,
                f.first,
                f.last,
                w.added_utc,
                f.preview,
                next,
                ctx.state.now(),
                ctx.caller.provenance()
            ],
        )?;
    }
    Ok(())
}

/// `remove_files`: the ids of files to let go of, each one of this record's.
pub fn remove(tx: &Transaction<'_>, ctx: &WriteCtx<'_>, rec: &Record, ids: &Value) -> ApiResult<()> {
    let bad = || invalid("remove_files");
    for id in ids.as_array().ok_or_else(bad)? {
        let id = id.as_str().ok_or_else(bad)?;
        // A photo's id is unknown to anyone but the owner's phone.
        let photos = is_phone(ctx.caller);
        let n = tx.execute("DELETE FROM record_files WHERE record_id = ?1 AND id = ?2 AND (?3 OR role <> 'photo')", params![rec.id, id, photos])?;
        if n != 1 {
            return Err(bad());
        }
    }
    Ok(())
}

// ---- Showing ----

pub fn count(tx: &Transaction<'_>, rec: &Record) -> rusqlite::Result<i64> {
    tx.prepare_cached("SELECT count(*) FROM record_files WHERE record_id = ?1")?.query_row([&rec.id], |r| r.get(0))
}

/// A record's files as the API shows them, from their rows alone.
pub fn list_json(tx: &Transaction<'_>, rec: &Record, previews: bool) -> rusqlite::Result<Value> {
    let mut st = tx.prepare_cached(
        "SELECT id, role, app_id, status, content_sha256, bytes, item_count, first_utc, last_utc, added_utc, preview_json
         FROM record_files WHERE record_id = ?1 ORDER BY position, id",
    )?;
    let rows = st.query_map([&rec.id], |r| {
        let role: String = r.get(1)?;
        let mut m = json!({
            "id": r.get::<_, String>(0)?,
            "role": role,
            "app_id": r.get::<_, Option<String>>(2)?,
            "status": r.get::<_, String>(3)?,
            "content_sha256": r.get::<_, Option<String>>(4)?,
            "bytes": r.get::<_, Option<i64>>(5)?,
        });
        if role == "photo" {
            m["added_utc"] = json!(r.get::<_, Option<String>>(9)?);
        } else {
            m["item_count"] = json!(r.get::<_, Option<i64>>(6)?);
            m["first_utc"] = json!(r.get::<_, Option<String>>(7)?);
            m["last_utc"] = json!(r.get::<_, Option<String>>(8)?);
            if previews {
                let p: Option<String> = r.get(10)?;
                m["preview"] = p.and_then(|p| serde_json::from_str(&p).ok()).unwrap_or(Value::Null);
            }
        }
        Ok(m)
    })?;
    Ok(Value::Array(rows.collect::<Result<_, _>>()?))
}

// ---- Routes ----

type Q = Query<HashMap<String, String>>;

pub fn register(t: &mut RouteTable) {
    let types: Vec<(&'static str, &'static str)> = t.state().app.records.iter().filter(|r| !roles(r.name).is_empty()).map(|r| (r.name, r.plural)).collect();
    for (name, plural) in types {
        let one = format!("/households/{{slug}}/{plural}/{{id}}");
        t.add(Method::GET, &format!("{one}/files/{{file_id}}"), Access::Token(Scope::Read), move |s, e, p| file_route(s, e, p, name));
        if roles(name) != ["photo"] {
            t.add(Method::GET, &format!("{one}/series"), Access::Token(Scope::Read), move |s, e, p, q| series_route(s, e, p, q, name));
        }
    }
}

/// The stored hash of one of a record's files, if this caller may open it. Hidden, missing and never
/// there answer the same `404`.
async fn open(s: &State, caller: Caller, slug: String, id: String, name: &'static str, which: (&'static str, String)) -> ApiResult<(String, String, i64)> {
    let st = s.clone();
    s.db.read(move |tx| {
        let rt = st.app.record(name).ok_or(ApiError::NotFound)?;
        let h = homebrew_server::accounts::household_tx(tx, &caller, &slug)?;
        let rec = records::visible_in(tx, &caller, &h, rt, &id)?;
        let row: Option<(String, String, i64)> = tx
            .query_row(
                &format!("SELECT role, sha256, COALESCE(item_count, 0) FROM record_files WHERE record_id = ?1 AND {} = ?2 AND status = 'stored' ORDER BY position LIMIT 1", which.0),
                params![rec.id, which.1],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()?;
        match row {
            Some(r) if may_open(tx, &caller, &rec, &r.0)? => Ok(r),
            _ => Err(ApiError::NotFound),
        }
    })
    .await
}

async fn file_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path((slug, id, file_id)): Path<(String, String, String)>,
    name: &'static str,
) -> ApiResult<Response> {
    let (role, sha, _) = open(&s, ctx.caller()?.clone(), slug, id, name, ("id", file_id)).await?;
    let st = s.clone();
    tokio::task::spawn_blocking(move || homebrew_server::files::respond(&st, &sha, true, Some(&format!("{role}.json.gz")))).await.map_err(ApiError::internal)
}

/// `GET …/series?role=gps|heart_rate&points=`: a recording as JSON, thinned to at most `points`. Each
/// item is one of the recording's own points, unchanged.
async fn series_route(
    AxState(s): AxState<State>,
    Extension(ctx): Extension<Ctx>,
    Path((slug, id)): Path<(String, String)>,
    Query(q): Q,
    name: &'static str,
) -> ApiResult<Response> {
    let role = q.get("role").map(String::as_str).and_then(|r| ["gps", "heart_rate"].into_iter().find(|x| *x == r)).ok_or_else(|| invalid("role"))?;
    let most = homebrew_server::util::parse_limit(q.get("points").map(String::as_str), 2, 5000, 1000).ok_or_else(|| invalid("points"))? as usize;
    let (_, sha, count) = open(&s, ctx.caller()?.clone(), slug, id, name, ("role", role.into())).await?;
    let st = s.clone();
    let body = tokio::task::spawn_blocking(move || -> Option<String> {
        let gz = std::fs::read(path_of(&st, &sha)?).ok()?;
        let json = unpack(&gz)?;
        let all = items(role, &json)?;
        let some: Vec<&RawValue> = spread(all.len(), most).into_iter().map(|i| all[i]).collect();
        Some(format!(r#"{{"role":"{role}","item_count":{count},"items":{}}}"#, serde_json::to_string(&some).ok()?))
    })
    .await
    .map_err(ApiError::internal)?
    .ok_or(ApiError::NotFound)?;
    let v: Box<RawValue> = RawValue::from_string(body).map_err(ApiError::internal)?;
    let mut r = Json(v).into_response();
    r.headers_mut().insert("cache-control", axum::http::HeaderValue::from_static("private, no-store"));
    Ok(r)
}

/// Whether the bytes on disk are what the row says, all of them, read now (SCHEMA §9.5).
pub fn intact(s: &State, role: &str, sha: &str, content: &str) -> bool {
    let read = || -> Option<bool> {
        let bytes = std::fs::read(path_of(s, sha)?).ok()?;
        if homebrew_server::util::sha256_hex(&bytes) != sha {
            return Some(false);
        }
        if role == "photo" {
            return Some(sha == content);
        }
        let mut d = flate2::bufread::GzDecoder::new(&bytes[..]);
        let mut h = Sha256::new();
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            match d.read(&mut buf).ok()? {
                0 => break,
                n => h.update(&buf[..n]),
            }
        }
        Some(h.finalize().iter().map(|b| format!("{b:02x}")).collect::<String>() == content)
    };
    read().unwrap_or(false)
}
