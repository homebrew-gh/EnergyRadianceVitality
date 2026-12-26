//! The coach (SCHEMA §11.2). The browser builds the training context and shows it; the server adds
//! the instructions and passes it to the one AI service an admin set, normally Maple Proxy on the
//! same box. Nothing asked or answered is stored or logged here: a finished review comes back as a
//! `coach_review` record like any other.

use std::collections::HashMap;
use std::convert::Infallible;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Instant;

use axum::body::Bytes;
use axum::extract::State as AxState;
use axum::http::Method;
use axum::response::sse::{Event, KeepAlive, Sse};
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use serde_json::{json, Value};
use tokio::sync::{mpsc, Notify};

use homebrew_server::routes::{Access, Ctx, RouteTable};
use homebrew_server::{ApiError, ApiResult, State};

pub mod prompts;
mod provider;
mod request;
mod settings;

use provider::{ask, Call, Decoder, Failure, Piece};

pub fn register(t: &mut RouteTable) {
    t.add(Method::GET, "/ai/settings", Access::Session, settings::get_route);
    t.add(Method::PUT, "/ai/settings", Access::Admin, settings::put_route);
    t.add(Method::POST, "/ai/test", Access::Admin, settings::test_route);
    t.add(Method::GET, "/ai/models", Access::Session, settings::models_route);
    t.add(Method::POST, "/ai/complete", Access::Session, complete_route);
    t.add(Method::POST, "/ai/stream", Access::Session, stream_route);
    t.add(Method::POST, "/ai/cancel", Access::Session, cancel_route);
    t.add(Method::GET, "/ai/status", Access::Session, status_route);
}

/// Who is waiting for an answer. One at a time for each person: answers cost money.
fn waiting() -> &'static Mutex<HashMap<String, Arc<Notify>>> {
    static W: OnceLock<Mutex<HashMap<String, Arc<Notify>>>> = OnceLock::new();
    W.get_or_init(Default::default)
}

/// A person's one request. Dropping it lets them ask again.
struct Turn {
    user: String,
    cancel: Arc<Notify>,
}

impl Turn {
    fn take(user: &str) -> ApiResult<Turn> {
        let mut w = waiting().lock().unwrap();
        if w.contains_key(user) {
            return Err(ApiError::Conflict);
        }
        let cancel = Arc::new(Notify::new());
        w.insert(user.to_string(), cancel.clone());
        Ok(Turn { user: user.to_string(), cancel })
    }
}

impl Drop for Turn {
    fn drop(&mut self) {
        waiting().lock().unwrap().remove(&self.user);
    }
}

async fn cancel_route(Extension(ctx): Extension<Ctx>) -> ApiResult<Response> {
    let turn = waiting().lock().unwrap().get(&ctx.caller()?.user_id).cloned();
    if let Some(t) = &turn {
        t.notify_one();
    }
    Ok(Json(json!({"cancelled": turn.is_some()})).into_response())
}

async fn status_route(Extension(ctx): Extension<Ctx>) -> ApiResult<Response> {
    let busy = waiting().lock().unwrap().contains_key(&ctx.caller()?.user_id);
    Ok(Json(json!({"busy": busy, "queued": 0, "last_error": null})).into_response())
}

/// What the log says of a request: how it went, never what was asked or answered.
fn log(call: &Call, began: Instant, failed: Option<Failure>, finish: Option<&str>, reasoning: usize, content: usize) {
    tracing::info!(
        task = call.task,
        elapsed_ms = began.elapsed().as_millis() as u64,
        outcome = if failed.is_none() { "ok" } else { "error" },
        finish_reason = match finish {
            Some("stop") => "stop",
            Some("length") => "length",
            Some(_) => "other",
            None => "",
        },
        reasoning_chars = reasoning,
        content_chars = content,
        "ai answer"
    );
}

async fn complete_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, b: Bytes) -> ApiResult<Response> {
    let call = request::prepare(&s, &ctx.caller()?.user_id, &b).await?;
    let turn = Turn::take(&ctx.caller()?.user_id)?;
    let began = Instant::now();
    let got = tokio::select! {
        _ = turn.cancel.notified() => Err(Failure::Cancelled),
        r = provider::whole(&s, &call) => r,
    };
    log(&call, began, got.as_ref().err().copied(), None, 0, got.as_ref().map_or(0, |v| v["content"].as_str().map_or(0, |c| c.chars().count())));
    let mut v = got.map_err(|f| ApiError::BadRequest(f.text()))?;
    v["prompt_version"] = json!(prompts::PROMPT_VERSION);
    Ok(Json(v).into_response())
}

async fn stream_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, b: Bytes) -> ApiResult<Response> {
    let call = request::prepare(&s, &ctx.caller()?.user_id, &b).await?;
    let turn = Turn::take(&ctx.caller()?.user_id)?;
    let (tx, rx) = mpsc::channel::<Event>(16);
    tokio::spawn(async move {
        let began = Instant::now();
        let (mut finish, mut reasoning, mut content) = (None, 0, 0);
        let end = tokio::select! {
            _ = turn.cancel.notified() => Err(Failure::Cancelled),
            // The browser went away: hang up, so nothing more is paid for.
            _ = tx.closed() => Err(Failure::Cancelled),
            r = pass_on(&s, &call, &tx, &mut finish, &mut reasoning, &mut content) => r,
        };
        log(&call, began, end.err(), finish.as_deref(), reasoning, content);
        // Free before the last word, so the page can ask again at once.
        drop(turn);
        let last = match end {
            Err(f) => Event::default().event("error").data(f.text()),
            Ok(()) => Event::default().event("done").data(
                json!({"model": call.model, "promptVersion": prompts::PROMPT_VERSION, "finishReason": finish, "reasoningChars": reasoning, "contentChars": content}).to_string(),
            ),
        };
        let _ = tx.send(last).await;
    });
    let events = futures_util::stream::unfold(rx, |mut rx| async move { rx.recv().await.map(|e| (Ok::<_, Infallible>(e), rx)) });
    Ok(Sse::new(events).keep_alive(KeepAlive::default()).into_response())
}

/// Hand the answer's text on as it arrives. Hidden reasoning is only counted.
async fn pass_on(s: &State, call: &Call, tx: &mpsc::Sender<Event>, finish: &mut Option<String>, reasoning: &mut usize, content: &mut usize) -> Result<(), Failure> {
    let mut answer = ask(s, call, true).await?;
    let mut decoder = Decoder::default();
    while let Some(bytes) = answer.next().await.map_err(|_| Failure::Broken)? {
        for piece in decoder.push(&bytes) {
            match piece {
                Piece::Text(t) => {
                    *content += t.chars().count();
                    // An event can't hold a carriage return.
                    tx.send(Event::default().event("delta").data(t.replace('\r', ""))).await.map_err(|_| Failure::Cancelled)?;
                }
                Piece::Reasoning(n) => *reasoning += n,
                Piece::Finish(r) => *finish = Some(r),
                Piece::Done => return Ok(()),
            }
        }
    }
    // Some services end without saying so; one that said why it finished is complete.
    if finish.is_some() { Ok(()) } else { Err(Failure::Broken) }
}

/// What a model list answers, for the settings page.
fn models_of(v: &Value) -> Option<Vec<String>> {
    Some(v["data"].as_array()?.iter().filter_map(|m| m["id"].as_str()).filter(|i| !i.is_empty()).map(str::to_string).collect())
}
