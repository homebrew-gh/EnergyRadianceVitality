//! Asking an OpenAI-compatible service, through the crate's outbound client only (B §12).

use std::time::Duration;

use serde_json::{json, Value};

use homebrew_server::outbound::{AdminStream, StreamLimits};
use homebrew_server::State;

/// An answer can take minutes, but not minutes of nothing.
const LIMITS: StreamLimits = StreamLimits { silence: Duration::from_secs(120), total: Duration::from_secs(600), bytes: 4 * 1024 * 1024 };

pub struct Call {
    pub task: &'static str,
    pub base_url: String,
    pub key: Option<String>,
    pub model: String,
    pub system: String,
    pub user: String,
    pub json_object: bool,
    pub temperature: f64,
    pub max_tokens: u32,
}

/// Why there is no answer. The service's own words are never passed on.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Failure {
    Down,
    Key,
    Plan,
    Model,
    Busy,
    Refused,
    Broken,
    Cancelled,
}

impl Failure {
    pub fn of(status: Option<u16>) -> Failure {
        match status {
            None => Failure::Down,
            Some(401 | 403) => Failure::Key,
            Some(402) => Failure::Plan,
            Some(404) => Failure::Model,
            Some(429) => Failure::Busy,
            Some(_) => Failure::Refused,
        }
    }

    pub fn text(self) -> &'static str {
        match self {
            Failure::Down => "The AI service can't be reached. Check that Maple Proxy is running, and that this server is allowed to use its address.",
            Failure::Key => "The API key is missing or was rejected.",
            Failure::Plan => "Maple credits are used up, or your plan doesn't include this model.",
            Failure::Model => "The AI service doesn't have that model. Pick another in Settings.",
            Failure::Busy => "The AI service is busy. Try again in a minute.",
            Failure::Refused => "The AI service refused the request.",
            Failure::Broken => "The answer broke off before it was complete. Try again.",
            Failure::Cancelled => "Request cancelled.",
        }
    }
}

/// Send the call. A service that refuses the optional settings is asked once more without them.
pub async fn ask(s: &State, call: &Call, stream: bool) -> Result<AdminStream, Failure> {
    let url = format!("{}/v1/chat/completions", call.base_url);
    let plain = json!({
        "model": call.model,
        "messages": [{"role": "system", "content": call.system}, {"role": "user", "content": call.user}],
        "stream": stream,
    });
    let mut full = plain.clone();
    full["temperature"] = json!(call.temperature);
    full["max_tokens"] = json!(call.max_tokens);
    if call.json_object {
        full["response_format"] = json!({"type": "json_object"});
    }
    let send = |body: Value| {
        let url = &url;
        async move { s.outbound.post_json_admin_stream(url, &body, call.key.as_deref(), LIMITS).await }
    };
    match send(full).await {
        Err(Some(400)) => send(plain).await,
        r => r,
    }
    .map_err(Failure::of)
}

/// The whole answer at once.
pub async fn whole(s: &State, call: &Call) -> Result<Value, Failure> {
    let mut answer = ask(s, call, false).await?;
    let mut all = Vec::new();
    while let Some(b) = answer.next().await.map_err(|_| Failure::Broken)? {
        all.extend_from_slice(&b);
    }
    let v: Value = serde_json::from_slice(&all).map_err(|_| Failure::Broken)?;
    let content = v.pointer("/choices/0/message/content").and_then(Value::as_str).filter(|c| !c.is_empty()).ok_or(Failure::Broken)?;
    let count = |k: &str| v.pointer(k).and_then(Value::as_u64);
    Ok(json!({
        "content": content,
        "model": v["model"].as_str().unwrap_or(&call.model),
        "usage": {"prompt_tokens": count("/usage/prompt_tokens"), "completion_tokens": count("/usage/completion_tokens")},
    }))
}

#[derive(Debug, PartialEq, Eq)]
pub enum Piece {
    Text(String),
    /// Characters of hidden reasoning. Not passed on.
    Reasoning(usize),
    Finish(String),
    Done,
}

/// Server-sent events from bytes cut anywhere, also inside a letter.
#[derive(Default)]
pub struct Decoder {
    rest: Vec<u8>,
}

impl Decoder {
    pub fn push(&mut self, bytes: &[u8]) -> Vec<Piece> {
        let mut out = vec![];
        for b in bytes {
            if *b != b'\n' {
                self.rest.push(*b);
                continue;
            }
            // Each event of these services is one `data:` line.
            let line = std::mem::take(&mut self.rest);
            if let Some(data) = String::from_utf8_lossy(&line).trim_end().strip_prefix("data:") {
                pieces(data.trim(), &mut out);
            }
        }
        out
    }
}

fn pieces(data: &str, out: &mut Vec<Piece>) {
    if data == "[DONE]" {
        return out.push(Piece::Done);
    }
    let Ok(v) = serde_json::from_str::<Value>(data) else { return };
    let text = |k: &str| v.pointer(k).and_then(Value::as_str).filter(|t| !t.is_empty()).map(str::to_string);
    if let Some(r) = text("/choices/0/delta/reasoning_content").or_else(|| text("/choices/0/delta/reasoning")) {
        out.push(Piece::Reasoning(r.chars().count()));
    }
    out.extend(text("/choices/0/delta/content").map(Piece::Text));
    out.extend(text("/choices/0/finish_reason").map(Piece::Finish));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn events_are_read_however_the_bytes_are_cut() {
        let sent = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm\"}}]}\r\n\r\n: ping\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"Très\\n bien\"}}]}\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n";
        let want = vec![Piece::Reasoning(3), Piece::Text("Très\n bien".into()), Piece::Finish("length".into()), Piece::Done];
        for size in [1, 2, 7, sent.len()] {
            let mut d = Decoder::default();
            let got: Vec<Piece> = sent.as_bytes().chunks(size).flat_map(|c| d.push(c)).collect();
            assert_eq!(got, want, "in pieces of {size}");
        }
    }
}
