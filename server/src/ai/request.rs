//! What may be sent to the coach. The browser shows a person the context before it goes; this makes
//! sure that nothing [H8] rules out is in it, whatever sent it.

use axum::body::Bytes;
use serde_json::{Map, Value};

use homebrew_server::{ApiError, ApiResult, State};

use super::prompts::{system_prompt, user_message};
use super::provider::Call;
use super::settings;
use crate::types::invalid;

const MOST_BYTES: usize = 64 * 1024;
const MOST_PROMPT: usize = 2_000;
const TASKS: &[&str] = &["analysis", "workout_suggest_changes", "workout_generate", "plan_suggest"];

const CONTEXT: &[&str] = &[
    "ervTrainingContextVersion", "exportedAtEpochSeconds", "profile", "progressionGuardrails", "snapshot", "equipment", "savedWorkouts",
    "savedWeightRoutines", "savedCardioRoutineNames", "savedStretchRoutineNames", "customExerciseNames", "contextLevel", "units", "today",
    "periodWeeks", "periodStart", "periodEnd", "recentSessionSummaries", "recentExerciseRows", "liftTrends", "weeklyTraining",
    "weeklySetsByMuscle", "bodyWeight", "wellness", "catalogs", "activeProgram", "previousReview", "latestCoachReview",
];

/// Where a person was, and pictures. At any depth, however they are spelled.
const NEVER: &[&str] = &["lat", "lon", "lng", "latitude", "longitude", "coordinates", "gps", "gpstrack", "photo", "photos", "routeimageurl", "location"];

const PLACE: &str = "The context holds a place, a route or a photo, so it was not sent.";
const SECRET: &str = "That text includes a secret key and was not sent.";
const PUBLIC: &str = "That text includes a public key and was not sent.";
const RELAY: &str = "That text includes a relay URL and was not sent.";
const MEDIA: &str = "That text includes a media URL and was not sent.";

pub async fn prepare(s: &State, user: &str, b: &Bytes) -> ApiResult<Call> {
    let m = homebrew_server::routes::json_object(b)?;
    let set = settings::load(s).await?;
    if !set.enabled {
        return Err(ApiError::BadRequest("Turn on the AI coach in Settings first."));
    }
    if crate::agents::coach_of(s, user).await? != "MAPLE" {
        return Err(ApiError::BadRequest("You chose another coach in Settings, so nothing was sent."));
    }
    let text = |k: &str| m.get(k).and_then(Value::as_str).unwrap_or("").trim();
    let task = *TASKS.iter().find(|t| **t == text("task")).ok_or_else(|| invalid("task"))?;
    let json_object = match text("response_format") {
        "" => task != "analysis",
        "markdown" => false,
        "json" => true,
        _ => return Err(invalid("response_format")),
    };
    let context = m.get("context").ok_or_else(|| invalid("context"))?;
    object(context, CONTEXT, "context")?;
    if context["ervTrainingContextVersion"].as_u64() != Some(1) {
        return Err(invalid("context"));
    }
    let subject = m.get("subject").filter(|v| !v.is_null());
    match subject {
        Some(v) => object(v, &["workout", "program"], "subject")?,
        None if task == "workout_suggest_changes" => return Err(invalid("subject")),
        None => {}
    }
    let prompt = text("user_prompt");
    if prompt.chars().count() > MOST_PROMPT {
        return Err(invalid("user_prompt"));
    }
    clean(prompt)?;
    let model = match text("model_id") {
        "" if task == "analysis" => set.analysis_model_id.clone(),
        "" => set.generation_model_id.clone(),
        m => settings::model_id(m, "model_id")?,
    };
    if model.is_empty() {
        return Err(ApiError::BadRequest("Choose a model in Settings first."));
    }
    let (temperature, max_tokens) = if task == "analysis" { (0.3, 8_000) } else { (0.2, 6_000) };
    Ok(Call {
        task,
        key: settings::key(s, &set).await?,
        base_url: set.base_url,
        model,
        system: system_prompt(task, json_object),
        user: user_message(context, subject, prompt),
        json_object,
        temperature,
        max_tokens,
    })
}

fn object(v: &Value, known: &[&str], field: &str) -> ApiResult<()> {
    let m: &Map<String, Value> = v.as_object().ok_or_else(|| invalid(field))?;
    if m.keys().any(|k| !known.contains(&k.as_str())) || v.to_string().len() > MOST_BYTES {
        return Err(invalid(field));
    }
    allowed(v)
}

fn allowed(v: &Value) -> ApiResult<()> {
    match v {
        Value::String(t) => clean(t),
        Value::Array(a) => a.iter().try_for_each(allowed),
        Value::Object(m) => m.iter().try_for_each(|(k, v)| {
            let k = k.replace('_', "").to_ascii_lowercase();
            if NEVER.contains(&k.as_str()) {
                return Err(ApiError::BadRequest(PLACE));
            }
            allowed(v)
        }),
        _ => Ok(()),
    }
}

fn clean(text: &str) -> ApiResult<()> {
    let t = text.to_ascii_lowercase();
    let no = |why| Err(ApiError::BadRequest(why));
    if t.contains("nsec1") {
        return no(SECRET);
    }
    if t.contains("npub1") {
        return no(PUBLIC);
    }
    if t.contains("wss://") || t.contains("ws://") {
        return no(RELAY);
    }
    let media = |url: &str| {
        let path = url.split('?').next().unwrap_or(url);
        [".jpg", ".jpeg", ".png", ".gif", ".webp", ".mp4", ".mov", ".webm", ".m4a", ".mp3", ".wav"].iter().any(|e| path.ends_with(e))
            || url.contains("/blossom")
            || url.contains("/blob/")
    };
    let urls = t.split(|c: char| c.is_whitespace() || c == '"' || c == '\'').filter(|w| w.contains("http://") || w.contains("https://"));
    if urls.into_iter().any(media) {
        return no(MEDIA);
    }
    Ok(())
}
