//! The coach's settings: one AI service for the server, set by an admin. The key is one of the
//! crate's encrypted server credentials (B §9) and is never shown again.

use axum::body::Bytes;
use axum::extract::State as AxState;
use axum::response::{IntoResponse, Response};
use axum::{Extension, Json};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use homebrew_server::routes::{json_body, Ctx};
use homebrew_server::secrets::{server_credential, set_server_credential};
use homebrew_server::{db, ApiError, ApiResult, State};

use super::provider::Failure;
use crate::types::invalid;

const KIND: &str = "ai_provider";
const META: &str = "ai_settings";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub enabled: bool,
    pub provider: String,
    pub base_url: String,
    pub key_mode: String,
    pub analysis_model_id: String,
    pub generation_model_id: String,
    pub context_level: String,
    pub always_show_context_preview: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            enabled: false,
            provider: "OFF".into(),
            base_url: String::new(),
            key_mode: "PROXY_HELD".into(),
            analysis_model_id: String::new(),
            generation_model_id: String::new(),
            context_level: "STANDARD".into(),
            always_show_context_preview: true,
        }
    }
}

pub async fn load(s: &State) -> ApiResult<Settings> {
    let text = s.db.read(|tx| -> ApiResult<Option<String>> { Ok(db::meta_get(tx, META)?) }).await?;
    Ok(text.and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default())
}

/// The key to send, when this server holds it.
pub async fn key(s: &State, set: &Settings) -> ApiResult<Option<String>> {
    if set.key_mode != "ERV_SEALED" {
        return Ok(None);
    }
    server_credential(s, KIND).await.map(Some).ok_or(ApiError::BadRequest(Failure::Key.text()))
}

async fn answer(s: &State, ctx: &Ctx) -> ApiResult<Response> {
    let set = load(s).await?;
    let admin = ctx.caller()?.is_admin;
    let mut v = serde_json::to_value(&set).map_err(ApiError::internal)?;
    v["can_edit"] = json!(admin);
    v["coach"] = json!(crate::agents::coach_of(s, &ctx.caller()?.user_id).await?);
    v["timeout_seconds"] = json!(600);
    let (held, opened) = if admin { (stored(s).await?, server_credential(s, KIND).await) } else { (false, None) };
    v["has_sealed_api_key"] = json!(held);
    v["api_key_masked"] = json!(opened.map(|k| masked(&k)));
    if !admin {
        v["base_url"] = json!("");
    }
    v["detected_endpoints"] = if admin { json!(detected(s)) } else { json!([]) };
    Ok(Json(v).into_response())
}

async fn stored(s: &State) -> ApiResult<bool> {
    s.db.read(|tx| -> ApiResult<bool> { Ok(tx.prepare("SELECT 1 FROM credentials WHERE owner_user_id IS NULL AND household_id IS NULL AND kind = ?1")?.exists([KIND])?) }).await
}

fn masked(key: &str) -> String {
    let n = key.chars().count();
    if n < 12 { "••••".into() } else { format!("…{}", key.chars().skip(n - 4).collect::<String>()) }
}

/// Maple Proxy, when the package has allowed its address.
fn detected(s: &State) -> Vec<Value> {
    let host = "maple-proxy.startos";
    s.cfg.outbound_allow.iter().filter(|h| h.eq_ignore_ascii_case(host)).take(1).map(|_| json!({"label": "Maple Proxy", "provider": "MAPLE", "base_url": format!("http://{host}:8080")})).collect()
}

pub async fn get_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>) -> ApiResult<Response> {
    answer(&s, &ctx).await
}

#[derive(Deserialize)]
struct Update {
    #[serde(flatten)]
    set: Settings,
    /// Only ever sent in. Empty keeps the stored one.
    #[serde(default)]
    api_key: String,
    #[serde(default)]
    clear_api_key: bool,
}

fn one_of(v: &str, of: &[&str], field: &str) -> ApiResult<()> {
    if of.contains(&v) { Ok(()) } else { Err(invalid(field)) }
}

pub fn model_id(v: &str, field: &str) -> ApiResult<String> {
    let v = v.trim();
    if v.len() > 128 || v.chars().any(|c| c.is_control() || c.is_whitespace()) { Err(invalid(field)) } else { Ok(v.to_string()) }
}

/// `http(s)://host[:port][/path]`, with no name or password in it, and no `/v1` at its end.
fn base_url(v: &str) -> ApiResult<String> {
    let uri: axum::http::Uri = v.trim().parse().map_err(|_| invalid("base_url"))?;
    let host = uri.authority().filter(|a| !a.as_str().contains('@') && !a.host().is_empty());
    if !matches!(uri.scheme_str(), Some("http" | "https")) || host.is_none() || uri.query().is_some() || v.contains('#') {
        return Err(invalid("base_url"));
    }
    let v = v.trim().trim_end_matches('/');
    Ok(v.strip_suffix("/v1").unwrap_or(v).trim_end_matches('/').to_string())
}

fn checked_key(k: &str) -> ApiResult<&str> {
    let k = k.trim();
    if k.starts_with("nsec1") || k.starts_with("npub1") {
        return Err(ApiError::BadRequest("That value looks like a Nostr key. Enter the Maple API key instead."));
    }
    if k.len() > 512 || k.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(invalid("api_key"));
    }
    Ok(k)
}

pub async fn put_route(AxState(s): AxState<State>, Extension(ctx): Extension<Ctx>, b: Bytes) -> ApiResult<Response> {
    let Update { mut set, api_key, clear_api_key } = json_body(&b)?;
    one_of(&set.provider, &["OFF", "MAPLE", "OPENAI_COMPAT"], "provider")?;
    one_of(&set.key_mode, &["PROXY_HELD", "ERV_SEALED"], "key_mode")?;
    one_of(&set.context_level, &["MINIMAL", "STANDARD", "FULL"], "context_level")?;
    if !set.base_url.trim().is_empty() {
        set.base_url = base_url(&set.base_url)?;
    }
    set.analysis_model_id = model_id(&set.analysis_model_id, "analysis_model_id")?;
    set.generation_model_id = model_id(&set.generation_model_id, "generation_model_id")?;
    if set.enabled && (set.base_url.is_empty() || set.provider == "OFF") {
        return Err(ApiError::BadRequest("Choose Maple Proxy or enter a server URL before turning on the coach."));
    }
    let key = checked_key(&api_key)?.to_string();
    let forget = clear_api_key || set.key_mode == "PROXY_HELD";
    if set.enabled && set.key_mode == "ERV_SEALED" && key.is_empty() && (clear_api_key || !stored(&s).await?) {
        return Err(ApiError::BadRequest("Enter an API key, or leave the key in Maple Proxy."));
    }
    let st = s.clone();
    s.db
        .write(move |tx| -> ApiResult<()> {
            if forget {
                set_server_credential(tx, &st, KIND, "AI coach", None)?;
            } else if !key.is_empty() {
                set_server_credential(tx, &st, KIND, "AI coach", Some(&key))?;
            }
            Ok(db::meta_set(tx, META, &serde_json::to_string(&set).map_err(ApiError::internal)?)?)
        })
        .await?;
    answer(&s, &ctx).await
}

/// Ask the service whether it is there, and which models it has.
async fn probe(s: &State, base: &str, key: Option<&str>) -> Result<Vec<String>, Failure> {
    let v = s.outbound.get_json_admin_open(&format!("{base}/v1/models"), key).await.map_err(Failure::of)?;
    super::models_of(&v).ok_or(Failure::Refused)
}

#[derive(Deserialize)]
struct Test {
    base_url: String,
    key_mode: String,
    #[serde(default)]
    api_key: String,
}

pub async fn test_route(AxState(s): AxState<State>, b: Bytes) -> ApiResult<Response> {
    let t: Test = json_body(&b)?;
    one_of(&t.key_mode, &["PROXY_HELD", "ERV_SEALED"], "key_mode")?;
    let base = base_url(&t.base_url)?;
    let key = match (t.key_mode.as_str(), checked_key(&t.api_key)?) {
        ("ERV_SEALED", "") => server_credential(&s, KIND).await,
        ("ERV_SEALED", k) => Some(k.to_string()),
        _ => None,
    };
    let got = if t.key_mode == "ERV_SEALED" && key.is_none() { Err(Failure::Key) } else { probe(&s, &base, key.as_deref()).await };
    let there = !matches!(got, Err(Failure::Down));
    Ok(Json(json!({"reachable": there, "health_ok": there, "auth_ok": got.is_ok(), "error": got.as_ref().err().map(|f| f.text()), "models": got.unwrap_or_default()})).into_response())
}

pub async fn models_route(AxState(s): AxState<State>) -> ApiResult<Response> {
    let set = load(&s).await?;
    if set.base_url.is_empty() {
        return Err(invalid("base_url"));
    }
    let key = key(&s, &set).await?;
    let got = probe(&s, &set.base_url, key.as_deref()).await;
    Ok(Json(json!({"error": got.as_ref().err().map(|f| f.text()), "models": got.unwrap_or_default()})).into_response())
}
