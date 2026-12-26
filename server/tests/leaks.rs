//! [H8] Nothing the server says outside its data folder holds a person's data: the real binary, with
//! its log turned up, given marked values in every field of every type.

mod common;
use common::process::*;
use common::*;

const WORD: &str = "PLANTEDWORD";
const NUMBER: f64 = 7654321.25;
/// Pieces of a place that appears nowhere else.
const LAT: &str = "-47.1234";
const KEY: &str = "made-up-coach-key-1234";

/// Put the marks in every place of `v` that will take one.
fn plant(v: &mut Value, key: &str) {
    match v {
        Value::Object(m) => m.iter_mut().for_each(|(k, v)| plant(v, k)),
        Value::Array(a) => a.iter_mut().for_each(|v| plant(v, key)),
        Value::Number(n) if n.is_f64() => *v = json!(NUMBER),
        Value::String(s) => {
            let fixed = key.ends_with("_utc") || key.ends_with("date") || key.starts_with("period_") || s.chars().all(|c| c.is_ascii_uppercase() || c == '_') || ["kind", "push_or_pull", "equipment", "section"].contains(&key);
            if !fixed {
                *s = format!("{WORD} {s}");
            }
        }
        _ => {}
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn planted_values_never_leak() {
    let (tmp, _, sess) = bootstrapped().await;
    let d = tmp.path().to_str().unwrap().to_string();
    let logs = TempDir::new("logs");
    let log = logs.path().join("log.txt");
    let (child, h) = serve_logging(&d, "info,erv=trace,homebrew_server=trace,tower_http=trace", std::fs::File::create(&log).unwrap()).await;
    let route = String::from_utf8(gps(30, 1)).unwrap().replace("\"lat\":-30.", &format!("\"lat\":{LAT}"));
    assert!(route.contains(LAT));
    let beat = String::from_utf8(hr(30, 1)).unwrap();
    let mut planted = 0;
    let mut said = vec![];
    for (t, pl) in TYPES.iter().filter(|(t, _)| !HISTORY.contains(t)) {
        let mut body = body_for(t, 1);
        plant(&mut body, "");
        if erv::app().record(t).unwrap().field("notes").is_some() {
            body["notes"] = json!(WORD);
        }
        body["fromTomorrow"] = json!({"place": WORD});
        let one = |bytes: Vec<u8>| { let h = &h; let sess = &sess; async move { h.upload(&format!("{API}/files"), sess, &bytes).await.unwrap().1["sha256"].as_str().unwrap().to_string() } };
        body["files"] = match *t {
            "cardio_session" => json!([{"role": "gps", "sha256": one(gz(route.as_bytes())).await, "content_sha256": sha(route.as_bytes())}]),
            "weight_workout" | "workout_run" => json!([{"role": "heart_rate", "sha256": one(gz(beat.as_bytes())).await, "content_sha256": sha(beat.as_bytes())}]),
            "body_day" => json!([{"role": "photo", "sha256": one(photo(1)).await}]),
            _ => json!([]),
        };
        assert!(body.to_string().contains(WORD) || body.to_string().contains("7654321.25"), "[B19] nothing planted in {t}");
        planted += body.to_string().matches(WORD).count();
        let (code, v) = h.req("POST", &format!("{API}/{pl}"), Some(&sess), Some(&body)).await.unwrap();
        assert_eq!(code, 201, "{t}: {v}");
        let p = format!("{API}/{pl}/{}", id(&v));
        // Reads, an edit, and every way to be refused.
        let mut paths = vec![p.clone(), format!("{API}/{pl}"), format!("/api/v1/cards/erv:{t}:{}", id(&v)), format!("{p}/series?role=gps"), format!("{API}/{pl}?owner={WORD}")];
        paths.extend(v["files"].as_array().into_iter().flatten().map(|f| format!("{p}/files/{}", id(f))));
        for q in paths {
            h.req("GET", &q, Some(&sess), None).await.unwrap();
        }
        for bad in [json!({"expected_version": 9, "note": WORD}), json!({"expected_version": 1, "date": WORD}), json!({"expected_version": 1, "files": [{"role": WORD}]}), json!({"expected_version": 1, "extra": WORD})] {
            let (_, v) = h.req("PATCH", &p, Some(&sess), Some(&bad)).await.unwrap();
            if let Some(e) = v["error"].as_str() {
                said.push(e.to_string());
            }
        }
        for key in ["heart_rate", "entries", "activity", "date", "name"] {
            let mut b = body.clone();
            b[key] = json!({"samples": [WORD], "x": NUMBER});
            let (_, v) = h.req("POST", &format!("{API}/{pl}"), Some(&sess), Some(&b)).await.unwrap();
            if let Some(e) = v["error"].as_str() {
                said.push(e.to_string());
            }
        }
        let (code, _) = h.req("POST", &format!("{API}/drafts"), Some(&sess), Some(&json!({"record_type": t, "content": body}))).await.unwrap();
        said.push(code.to_string());
        h.req("DELETE", &p, Some(&sess), None).await.unwrap();
    }
    for q in [format!("{API}/changes"), format!("{API}/search?q={WORD}")] {
        assert_eq!(h.req("GET", &q, Some(&sess), None).await.unwrap().0, 200);
    }
    h.req("POST", &format!("{API}/sync/match"), Some(&sess), Some(&json!({"type": "body_day", "app_ids": [WORD]}))).await.unwrap();
    h.req("POST", &format!("{API}/sync/held"), Some(&sess), Some(&json!({"files": [{"record_id": WORD, "content_sha256": WORD}]}))).await.unwrap();
    // The coach: asked, answered, refused, and failed by a service that repeats what it was sent.
    let ear = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let at = format!("http://{}", ear.local_addr().unwrap());
    let answers = axum::Router::new().fallback(|body: String| async move {
        let code = if body.contains("fail-") { 500 } else { 200 };
        let event = json!({"choices": [{"delta": {"content": WORD}, "finish_reason": "stop"}], "echo": body});
        (axum::http::StatusCode::from_u16(code).unwrap(), format!("data: {event}\n\ndata: [DONE]\n\n"))
    });
    tokio::spawn(async move { axum::serve(ear, answers).await.unwrap() });
    let set = json!({"enabled": true, "provider": "MAPLE", "base_url": at, "key_mode": "ERV_SEALED", "api_key": KEY, "analysis_model_id": "m-1"});
    assert_eq!(h.req("PUT", "/api/v1/ai/settings", Some(&sess), Some(&set)).await.unwrap().0, 200);
    h.req("POST", "/api/v1/ai/test", Some(&sess), Some(&set)).await.unwrap();
    for (model, extra) in [("m-1", "profile"), ("fail-1", "profile"), ("m-1", WORD)] {
        let ask = json!({"task": "analysis", "model_id": model, "context": {"ervTrainingContextVersion": 1, extra: {"goal": WORD, "best": NUMBER}}, "user_prompt": WORD});
        for p in ["stream", "complete"] {
            let (code, v) = h.req("POST", &format!("/api/v1/ai/{p}"), Some(&sess), Some(&ask)).await.unwrap();
            assert_eq!(code == 200, p == "stream" && extra != WORD, "{p}: {v}");
            said.extend(v["error"].as_str().map(str::to_string));
        }
    }
    stop(child);
    let wrote = std::fs::read_to_string(&log).unwrap();
    assert!(wrote.contains("ai answer"), "[B19] the coach's log line");
    let mut out = vec![("the log", wrote.clone()), ("an error answer", said.join("\n"))];
    // Its other commands, one of them with a photo gone.
    let c = rusqlite::Connection::open(tmp.path().join("erv.db")).unwrap();
    let ph: String = c.query_row("SELECT sha256 FROM record_files WHERE role = 'photo'", [], |r| r.get(0)).unwrap();
    std::fs::remove_file(tmp.path().join("files").join(&ph[..2]).join(&ph[2..4]).join(&ph)).unwrap();
    let (ok, checked) = cli(&["check", "--data", &d], None);
    assert!(!ok && checked.contains("its photo file is missing"), "{checked}");
    out.push(("check", checked));
    out.push(("backup", cli(&["backup", "--data", &d], None).1));
    // And the tables that feed notices and jobs.
    for t in ["jobs", "notification_channels"] {
        if c.prepare("SELECT 1 FROM sqlite_master WHERE name = ?1").unwrap().exists([t]).unwrap() {
            let mut st = c.prepare(&format!("SELECT * FROM {t}")).unwrap();
            let n = st.column_count();
            let rows: Vec<String> = st.query_map([], |r| Ok((0..n).map(|k| format!("{:?}", r.get_ref(k).unwrap())).collect::<String>())).unwrap().collect::<Result<_, _>>().unwrap();
            out.push(("a job or channel", rows.join("\n")));
        }
    }
    let marks = [WORD, KEY, "7654321", LAT, &ph, "\"bpm\"", "moon-press", "client:day-"];
    for (what, text) in &out {
        for m in marks {
            assert!(!text.contains(m), "[H8] {what} holds {m}: {}", text.lines().find(|l| l.contains(m)).unwrap_or(""));
        }
    }
    println!("[H8] {planted} marks planted, {} bytes of log searched", wrote.len());
    assert!(planted >= 90 && !wrote.is_empty(), "[B19] {planted} marks, {} bytes of log", wrote.len());
}
