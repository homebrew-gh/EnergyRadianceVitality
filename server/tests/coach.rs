//! [H8, B12, B14] The coach: off by default, asked only at an allowed address, sent exactly what the
//! browser showed, with a key nobody is shown again. The AI service here is made up.

mod common;
use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::Router;
use common::*;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tower::ServiceExt;

const KEY: &str = "maple-made-up-key-w9x8";

/// What the fake service was sent: its path, its `Authorization`, and the body.
#[derive(Clone, Default)]
struct Maple {
    seen: Arc<Mutex<Vec<(String, String, Value)>>>,
    /// Told each time an answer that never ends is hung up on.
    hung_up: Arc<tokio::sync::Notify>,
}

struct OnDrop(Arc<tokio::sync::Notify>);
impl Drop for OnDrop {
    fn drop(&mut self) {
        self.0.notify_one();
    }
}

fn piece(t: &str) -> String {
    format!("data: {}\n\n", json!({"choices": [{"delta": {"content": t}}]}))
}

async fn chat(State(m): State<Maple>, h: HeaderMap, body: String) -> Response {
    let auth = h.get(header::AUTHORIZATION).map(|v| v.to_str().unwrap().to_string()).unwrap_or_default();
    let v: Value = serde_json::from_str(&body).unwrap();
    m.seen.lock().unwrap().push(("chat".into(), auth, v.clone()));
    let events = |b: Body| ([(header::CONTENT_TYPE, "text/event-stream")], b).into_response();
    match v["model"].as_str().unwrap() {
        "plain" if v.get("temperature").is_some() => StatusCode::BAD_REQUEST.into_response(),
        "paid" => (StatusCode::PAYMENT_REQUIRED, "PLANTEDWORD from the service").into_response(),
        "endless" => {
            let guard = OnDrop(m.hung_up.clone());
            events(Body::from_stream(futures_util::stream::unfold(guard, |g| async move {
                tokio::time::sleep(Duration::from_millis(20)).await;
                // Only thinking, so nothing is passed on that would show the page is gone.
                let e = format!("data: {}\n\n", json!({"choices": [{"delta": {"reasoning": "hm"}}]}));
                Some((Ok::<_, std::io::Error>(e), g))
            })))
        }
        "broken" => events(Body::from(piece("half"))),
        _ if v["stream"] == json!(true) => events(Body::from(format!(
            "data: {}\n\n{}{}data: {}\n\ndata: [DONE]\n\n",
            json!({"choices": [{"delta": {"reasoning_content": "hidden thought"}}]}),
            piece("Good\nweek"),
            piece(" ✓"),
            json!({"choices": [{"delta": {}, "finish_reason": "stop"}]})
        ))),
        _ => axum::Json(json!({"model": "m-1", "choices": [{"message": {"content": "Fine."}}], "usage": {"prompt_tokens": 4, "completion_tokens": 2}})).into_response(),
    }
}

async fn models(State(m): State<Maple>, h: HeaderMap) -> Response {
    let auth = h.get(header::AUTHORIZATION).map(|v| v.to_str().unwrap().to_string()).unwrap_or_default();
    m.seen.lock().unwrap().push(("models".into(), auth.clone(), Value::Null));
    if auth.contains("wrong") {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    axum::Json(json!({"data": [{"id": "m-1"}, {"id": "m-2"}, {"id": ""}]})).into_response()
}

async fn maple() -> (String, Maple) {
    let m = Maple::default();
    let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let at = format!("http://{}", l.local_addr().unwrap());
    let r = Router::new().route("/v1/chat/completions", post(chat)).route("/v1/models", get(models)).with_state(m.clone());
    tokio::spawn(async move { axum::serve(l, r).await.unwrap() });
    (at, m)
}

fn on(at: &str) -> Value {
    json!({"enabled": true, "provider": "MAPLE", "base_url": format!("{at}/v1/"), "key_mode": "ERV_SEALED", "api_key": KEY,
        "analysis_model_id": "m-1", "generation_model_id": "m-2", "context_level": "STANDARD", "always_show_context_preview": true})
}
fn question() -> Value {
    json!({"task": "analysis", "context": {"ervTrainingContextVersion": 1, "today": "2026-11-24", "liftTrends": [{"name": "Bench Press", "best": 101.25, "note": "Très bien"}], "bodyWeight": {"unit": "lb"}}, "user_prompt": "Review my last 4 weeks.", "response_format": "json"})
}

/// A world with the coach on.
async fn coached() -> (World, String, Maple) {
    let (at, m) = maple().await;
    let w = world();
    w.ts.state.outbound.allow_host_for_test("127.0.0.1");
    let r = w.ts.send("PUT", "/api/v1/ai/settings", web(&w.admin), Some(&on(&at))).await;
    assert_eq!(r.code(), 200, "{}", said(&r));
    (w, at, m)
}

/// Ask for a stream, and read it to its end.
async fn stream(w: &World, who: &Person, q: &Value) -> (u16, String) {
    let r = w.ts.post("/api/v1/ai/stream", web(who), q).await;
    (r.code(), String::from_utf8(r.body.to_vec()).unwrap())
}

#[tokio::test]
async fn it_is_off_until_an_admin_turns_it_on() {
    let (at, m) = maple().await;
    let w = world();
    let v = w.ts.get("/api/v1/ai/settings", web(&w.owner)).await.json;
    assert_eq!((&v["enabled"], &v["provider"], &v["can_edit"]), (&json!(false), &json!("OFF"), &json!(false)));
    for p in ["complete", "stream"] {
        let r = w.ts.post(&format!("/api/v1/ai/{p}"), web(&w.owner), &question()).await;
        assert_eq!((r.code(), r.json["error"].as_str().unwrap().contains("Settings")), (400, true));
    }
    let r = w.ts.send("PUT", "/api/v1/ai/settings", web(&w.owner), Some(&on(&at))).await;
    assert_eq!(r.code(), 403, "only an admin sets it");
    // Turned on needs an address, and a key when this server is to hold it.
    for bad in [json!({"base_url": ""}), json!({"provider": "OFF"}), json!({"api_key": ""}), json!({"base_url": "ftp://x"}), json!({"base_url": "http://me:pw@x"}), json!({"base_url": "x"}), json!({"api_key": "nsec1abc"}), json!({"key_mode": "?"}), json!({"analysis_model_id": "a b"})] {
        let mut b = on(&at);
        b.as_object_mut().unwrap().extend(bad.as_object().unwrap().clone());
        let r = w.ts.send("PUT", "/api/v1/ai/settings", web(&w.admin), Some(&b)).await;
        assert_eq!(r.code(), 400, "{bad}: {}", said(&r));
    }
    assert_eq!(w.ts.count("SELECT count(*) FROM credentials"), 0);
    assert!(m.seen.lock().unwrap().is_empty());
}

/// [B12] The key goes to the service and nowhere else.
#[tokio::test]
async fn inv_ai_key_never_shown() {
    let (w, at, m) = coached().await;
    let mut said = vec![];
    for (who, path) in [(&w.admin, "ai/settings"), (&w.owner, "ai/settings"), (&w.owner, "ai/models"), (&w.owner, "ai/status"), (&w.admin, "admin/credentials"), (&w.owner, "households/home/preferences")] {
        let r = w.ts.get(&format!("/api/v1/{path}"), web(who)).await;
        assert_eq!(r.code(), 200, "{path}");
        said.extend(r.body.to_vec());
    }
    let v = w.ts.get("/api/v1/ai/settings", web(&w.admin)).await.json;
    assert_eq!((&v["api_key_masked"], &v["has_sealed_api_key"], &v["base_url"]), (&json!("…w9x8"), &json!(true), &json!(at)));
    let v = w.ts.get("/api/v1/ai/settings", web(&w.owner)).await.json;
    assert_eq!((&v["api_key_masked"], &v["has_sealed_api_key"], &v["base_url"]), (&Value::Null, &json!(false), &json!("")), "a member learns nothing of it");
    assert!(!String::from_utf8_lossy(&said).contains(KEY));
    // Nor is it in any file of the data folder.
    let mut files = 0;
    let mut dirs = vec![w.ts.dir.path().to_path_buf()];
    while let Some(d) = dirs.pop() {
        for e in std::fs::read_dir(d).unwrap().map(|e| e.unwrap().path()) {
            if e.is_dir() {
                dirs.push(e);
            } else {
                files += 1;
                assert!(!std::fs::read(&e).unwrap().windows(KEY.len()).any(|x| x == KEY.as_bytes()), "[B12] {}", e.display());
            }
        }
    }
    assert!(files >= 2);
    // It is sent, kept when settings are saved without it, and gone when the proxy holds it.
    assert_eq!(m.seen.lock().unwrap()[0].1, format!("Bearer {KEY}"));
    let mut b = on(&at);
    b["api_key"] = json!("");
    assert_eq!(w.ts.send("PUT", "/api/v1/ai/settings", web(&w.admin), Some(&b)).await.json["has_sealed_api_key"], json!(true));
    b["key_mode"] = json!("PROXY_HELD");
    assert_eq!(w.ts.send("PUT", "/api/v1/ai/settings", web(&w.admin), Some(&b)).await.json["has_sealed_api_key"], json!(false));
    assert_eq!(w.ts.count("SELECT count(*) FROM credentials"), 0);
    w.ts.get("/api/v1/ai/models", web(&w.owner)).await;
    assert_eq!(m.seen.lock().unwrap().last().unwrap().1, "");
}

/// [H8] The service gets the context as the browser sent it, letter for letter, and the answer
/// comes back as it arrives.
#[tokio::test]
async fn coach_context_is_what_was_shown() {
    let (w, _, m) = coached().await;
    let q = question();
    let (code, got) = stream(&w, &w.owner, &q).await;
    assert_eq!(code, 200, "{got}");
    let sent = m.seen.lock().unwrap().last().unwrap().2.clone();
    let user = sent["messages"][1]["content"].as_str().unwrap();
    assert_eq!(user, format!("Context:\n{}\n\nRequest:\nReview my last 4 weeks.", q["context"]));
    assert_eq!((&sent["model"], &sent["response_format"]["type"], sent["messages"].as_array().unwrap().len()), (&json!("m-1"), &json!("json_object"), 2));
    assert!(got.starts_with("event: delta\ndata: Good\ndata: week\n\nevent: delta\ndata:  ✓\n\nevent: done\n"), "{got}");
    assert!(got.contains("\"finishReason\":\"stop\"") && got.contains("\"reasoningChars\":14") && !got.contains("hidden thought"), "{got}");
    let r = w.ts.post("/api/v1/ai/complete", web(&w.owner), &json!({"task": "analysis", "context": {"ervTrainingContextVersion": 1}, "user_prompt": "Hi"})).await;
    assert_eq!((&r.json["content"], &r.json["model"], &r.json["prompt_version"]), (&json!("Fine."), &json!("m-1"), &json!("6")));
    // Nothing of it was kept.
    for t in ["coach_reviews", "drafts", "jobs"] {
        assert_eq!(w.ts.count(&format!("SELECT count(*) FROM {t}")), 0, "{t}");
    }
}

/// [H8] Places, photos, keys and unknown fields never leave, whatever client asked.
#[tokio::test]
async fn what_may_not_be_sent_is_not() {
    let (w, _, m) = coached().await;
    let with = |k: &str, v: Value| {
        let mut q = question();
        q["context"][k] = v;
        q
    };
    let mut bad = vec![
        with("bodyLog", json!("x")),
        with("snapshot", json!({"last": [{"lat": 1.5}]})),
        with("snapshot", json!({"gps_track": []})),
        with("wellness", json!({"photos": ["a"]})),
        with("profile", json!({"notes": "nsec1qqq"})),
        with("profile", json!({"notes": "see wss://relay.example"})),
        with("profile", json!({"notes": "https://x.example/me.JPG?s=1"})),
        with("profile", json!({"notes": "a".repeat(70_000)})),
        with("ervTrainingContextVersion", json!(2)),
    ];
    for (k, v) in [("task", json!("poem")), ("context", json!([])), ("user_prompt", json!("a".repeat(2001))), ("user_prompt", json!("npub1abc")), ("subject", json!({"x": 1})), ("response_format", json!("xml")), ("model_id", json!("a b"))] {
        let mut q = question();
        q[k] = v;
        bad.push(q);
    }
    for q in &bad {
        for p in ["complete", "stream"] {
            let r = w.ts.post(&format!("/api/v1/ai/{p}"), web(&w.owner), q).await;
            assert_eq!(r.code(), 400, "{}", said(&r));
        }
    }
    assert!(m.seen.lock().unwrap().is_empty(), "[H8] {:?}", m.seen.lock().unwrap());
}

#[tokio::test]
async fn failures_are_told_in_our_words() {
    let (w, at, m) = coached().await;
    let ask = |model: &str| {
        let mut q = question();
        q["model_id"] = json!(model);
        q
    };
    let (_, got) = stream(&w, &w.owner, &ask("paid")).await;
    assert!(got.starts_with("event: error\ndata: Maple credits") && !got.contains("PLANTEDWORD"), "{got}");
    let (_, got) = stream(&w, &w.owner, &ask("broken")).await;
    assert!(got.contains("data: half") && got.contains("event: error") && !got.contains("event: done"), "a broken answer is never called complete: {got}");
    // A service that takes no optional settings is asked again without them.
    let (_, got) = stream(&w, &w.owner, &ask("plain")).await;
    assert!(got.contains("event: done"), "{got}");
    let last = m.seen.lock().unwrap().last().unwrap().2.clone();
    assert!(last.get("temperature").is_none() && last.get("response_format").is_none());
    let test = |key: &str| json!({"base_url": at, "key_mode": "ERV_SEALED", "api_key": key});
    let r = w.ts.post("/api/v1/ai/test", web(&w.admin), &test("wrong")).await.json;
    assert_eq!((&r["reachable"], &r["auth_ok"]), (&json!(true), &json!(false)));
    let r = w.ts.post("/api/v1/ai/test", web(&w.admin), &test("")).await.json;
    assert_eq!((&r["auth_ok"], &r["models"], &r["error"]), (&json!(true), &json!(["m-1", "m-2"]), &Value::Null));
}

/// [B14] Only an address the server was told it may reach.
#[tokio::test]
async fn inv_outbound_only_where_allowed() {
    let (at, m) = maple().await;
    let w = world();
    let r = w.ts.send("PUT", "/api/v1/ai/settings", web(&w.admin), Some(&on(&at))).await;
    assert_eq!(r.code(), 200);
    assert_eq!(r.json["detected_endpoints"], json!([]));
    let (_, got) = stream(&w, &w.owner, &question()).await;
    assert!(got.contains("can't be reached"), "{got}");
    let r = w.ts.post("/api/v1/ai/test", web(&w.admin), &json!({"base_url": at, "key_mode": "PROXY_HELD"})).await.json;
    assert_eq!((&r["reachable"], &r["auth_ok"]), (&json!(false), &json!(false)));
    assert!(m.seen.lock().unwrap().is_empty());
    // ERV's own code has no other way out.
    let mut n = 0;
    for f in ["ai/mod", "ai/provider", "ai/request", "ai/settings", "ai/prompts", "routes", "files", "cards", "mcp", "types"] {
        let src = std::fs::read_to_string(format!("{}/src/{f}.rs", env!("CARGO_MANIFEST_DIR"))).unwrap();
        for word in ["reqwest", "TcpStream", "UdpSocket", "lookup_host", ".client("] {
            assert!(!src.contains(word), "[B14] {f}.rs uses {word}");
        }
        n += src.matches(".outbound.").count();
    }
    assert_eq!(n, 2, "[B19] the coach asks in two places");
    // The package's address is offered once it is allowed.
    let ts = TestServer::with_config(erv::app(), |c| c.outbound_allow = vec!["maple-proxy.startos".into()]);
    let ada = ts.person("ada", true);
    assert_eq!(ts.get("/api/v1/ai/settings", Cred::Cookie(&ada.session)).await.json["detected_endpoints"][0]["base_url"], json!("http://maple-proxy.startos:8080"));
}

/// One answer at a time for each person, and leaving or cancelling hangs up on the service.
#[tokio::test]
async fn a_request_ends_when_it_is_cancelled_or_the_page_is_closed() {
    let (w, _, m) = coached().await;
    let mut q = question();
    q["model_id"] = json!("endless");
    let open = |who: &Person| {
        let req = axum::http::Request::builder().method("POST").uri("/api/v1/ai/stream").header("authorization", format!("Bearer {}", who.session)).header("content-type", "application/json").body(Body::from(q.to_string())).unwrap();
        w.ts.router.clone().oneshot(req)
    };
    let busy = |who: &Person| { let c = format!("Bearer {}", who.session); let r = w.ts.router.clone(); async move {
        let r = r.oneshot(axum::http::Request::builder().uri("/api/v1/ai/status").header("authorization", c).body(Body::empty()).unwrap()).await.unwrap();
        serde_json::from_slice::<Value>(&axum::body::to_bytes(r.into_body(), 1000).await.unwrap()).unwrap()["busy"] == json!(true)
    } };
    let running = open(&w.owner).await.unwrap();
    assert_eq!(running.status(), 200);
    let r = w.ts.post("/api/v1/ai/stream", web(&w.owner), &question()).await;
    assert_eq!(r.code(), 409, "a second at once");
    // Someone else isn't held up, and can't cancel it.
    assert!(stream(&w, &w.member, &question()).await.1.contains("event: done"));
    assert_eq!(w.ts.post("/api/v1/ai/cancel", web(&w.member), &json!({})).await.json["cancelled"], json!(false));
    assert!(busy(&w.owner).await);
    assert_eq!(w.ts.post("/api/v1/ai/cancel", web(&w.owner), &json!({})).await.json["cancelled"], json!(true));
    let all = tokio::time::timeout(Duration::from_secs(3), axum::body::to_bytes(running.into_body(), 1 << 20)).await.expect("it went on").unwrap();
    assert!(String::from_utf8_lossy(&all).ends_with("event: error\ndata: Request cancelled.\n\n"));
    tokio::time::timeout(Duration::from_secs(3), m.hung_up.notified()).await.expect("[B14] the service was still answering");
    // The page is closed.
    let running = open(&w.owner).await.unwrap();
    tokio::time::sleep(Duration::from_millis(100)).await;
    drop(running);
    tokio::time::timeout(Duration::from_secs(3), m.hung_up.notified()).await.expect("[B14] the service was still answering");
    for _ in 0..50 {
        if !busy(&w.owner).await {
            return;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("still busy after the page was closed");
}

/// [H8] Someone with another coach, or none, sends the service nothing.
#[tokio::test]
async fn another_coach_means_nothing_is_sent() {
    let (w, _, m) = coached().await;
    let ts = &w.ts;
    let choose = async |who: &Person, c: Value| ts.send("PUT", "/api/v1/coach", web(who), Some(&json!({"coach": c}))).await.code();
    let coach = async |who: &Person| ts.get("/api/v1/ai/settings", web(who)).await.json["coach"].clone();
    assert_eq!(coach(&w.owner).await, "MAPLE", "until they choose");
    for bad in [json!("maple"), json!(null), json!(1)] {
        assert_eq!(choose(&w.owner, bad).await, 400);
    }
    for c in ["AGENT", "OFF"] {
        assert_eq!(choose(&w.owner, json!(c)).await, 200);
        assert_eq!(coach(&w.owner).await, c);
        for route in ["stream", "complete"] {
            let r = ts.post(&format!("/api/v1/ai/{route}"), web(&w.owner), &question()).await;
            assert_eq!((r.code(), said(&r).contains("nothing was sent")), (400, true), "[H8] {route} {c}: {}", said(&r));
        }
        assert_eq!(m.seen.lock().unwrap().len(), 0, "[H8] {c}");
    }
    assert_eq!((coach(&w.member).await, stream(&w, &w.member, &question()).await.0), (json!("MAPLE"), 200), "each person chooses for themselves");
    assert_eq!(choose(&w.owner, json!("MAPLE")).await, 200);
    assert_eq!(stream(&w, &w.owner, &question()).await.0, 200);
    assert_eq!(m.seen.lock().unwrap().len(), 2);
}

#[tokio::test]
async fn maple_authoring_accepts_catalogs_and_program_subject() {
    let (w, _, m) = coached().await;
    let ts = &w.ts;

    let workout_edit = json!({
        "task": "workout_suggest_changes",
        "context": {
            "ervTrainingContextVersion": 1,
            "today": "2026-12-28",
            "latestCoachReview": {"date": "2026-12-21", "periodLabel": "Last 4 weeks", "weightUnit": "lb", "liftTargets": []},
            "catalogs": {"exercises": [{"id": "erv-weight-exercise-bench-v1", "name": "Bench Press"}], "stretches": [], "cardio": []}
        },
        "subject": {"workout": {"id": "w-1", "name": "Upper", "segments": []}},
        "user_prompt": "Make it shorter.",
        "response_format": "json"
    });
    assert_eq!(ts.post("/api/v1/ai/complete", web(&w.owner), &workout_edit).await.code(), 200);

    let workout_gen = json!({
        "task": "workout_generate",
        "context": {
            "ervTrainingContextVersion": 1,
            "today": "2026-12-28",
            "catalogs": {"exercises": [{"id": "erv-weight-exercise-squat-v1", "name": "Squat"}], "stretches": [], "cardio": []}
        },
        "user_prompt": "45-min lower workout.",
        "response_format": "json"
    });
    assert_eq!(ts.post("/api/v1/ai/complete", web(&w.owner), &workout_gen).await.code(), 200);

    let plan = json!({
        "task": "plan_suggest",
        "context": {
            "ervTrainingContextVersion": 1,
            "today": "2026-12-28",
            "savedWorkouts": [{"id": "w-1", "name": "Upper"}],
            "activeProgram": {"id": "p-1", "name": "Current Week", "days": []},
            "previousReview": {"date": "2026-12-21", "periodLabel": "Last 4 weeks", "lifts": []},
            "latestCoachReview": {"date": "2026-12-21", "periodLabel": "Last 4 weeks", "weightUnit": "lb", "liftTargets": []}
        },
        "subject": {"program": {"id": "p-1", "name": "Current Week", "weeklySchedule": []}},
        "user_prompt": "Build a 3-day week.",
        "response_format": "json"
    });
    assert_eq!(ts.post("/api/v1/ai/complete", web(&w.owner), &plan).await.code(), 200);

    assert_eq!(m.seen.lock().unwrap().len(), 3);
}
