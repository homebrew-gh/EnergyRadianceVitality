//! [H8] A person's own agent: heart rate only when they say so, routes and photos never, and what it
//! writes as the coach waits for them.

mod common;
use common::*;

fn agent(ts: &TestServer, p: &Person) -> (String, String) {
    ts.mint(p, "mcp", &["read", "draft"], &["*"], &["private", "household"])
}

/// [H8]
#[tokio::test]
async fn agent_heart_rate_is_off_until_its_person_says_so() {
    let w = world();
    let ts = &w.ts;
    let (token_id, tok) = agent(ts, &w.owner);
    let (other_id, other) = agent(ts, &w.owner);
    let (i, v) = session_with_detail(ts, &w.owner, "home", 1, 300).await;
    let edit = json!({"expected_version": 1, "heart_rate": {"avgBpm": 7654321}, "route_image_url": "https://pictures.example/a.png"});
    assert_eq!(ts.patch(&url("home", "cardio_session", &i), b(&w.owner), &edit).await.code(), 200);
    let r = format!("erv:cardio_session:{i}");
    let file = |role: &str| v["files"].as_array().unwrap().iter().find(|f| f["role"] == role).map(id).unwrap();
    let (gps, beat) = (file("gps"), file("heart_rate"));
    let one = url("home", "cardio_session", &i);
    let reads = [
        ("get", json!({"ref": r})),
        ("recent_changes", json!({"household": "home"})),
        ("list_records", json!({"household": "home", "type": "cardio_session"})),
    ];
    let recording = json!({"household": "home", "type": "cardio_session", "id": i, "points": 50});
    assert!(!mcp(ts, &tok, "get", json!({"ref": r})).await.1.contains("7654321"), "[H8] off before anyone chose");
    let mut n = 0;
    for (tok, on) in [(&tok, false), (&other, false), (&tok, true), (&other, false), (&tok, false)] {
        if *tok != other {
            assert_eq!(ts.patch(&format!("/api/v1/agents/{token_id}"), web(&w.owner), &json!({"heart_rate": on})).await.code(), 200);
        }
        for (tool, args) in &reads {
            let (err, text) = mcp(ts, tok, tool, args.clone()).await;
            assert!(!err && text.contains(&i), "{tool}: {text}");
            assert_eq!(text.contains("7654321"), on, "[H8] {tool} with heart rate {on}: {text}");
            assert_eq!(text.contains(r#""role":"heart_rate""#), on, "[H8] {tool} with heart rate {on}: {text}");
            assert!(!text.contains("pictures.example") && !text.contains("-120."), "[H8] {tool} shows the route: {text}");
        }
        let (err, text) = mcp(ts, tok, "heart_rate", recording.clone()).await;
        assert_eq!((err, text.contains(r#""bpm""#), text.contains(r#""item_count":300"#)), (!on, on, on), "[H8] {text}");
        for (p, open) in [
            (format!("{one}/series?role=heart_rate"), on),
            (format!("{one}/files/{beat}"), on),
            (format!("{one}/series?role=gps"), false),
            (format!("{one}/files/{gps}"), false),
        ] {
            assert_eq!(ts.get(&p, Cred::Bearer(tok)).await.code(), if open { 200 } else { 404 }, "[H8] {p} with heart rate {on}");
        }
        n += 1;
    }
    assert_eq!(n, 5);
    // It goes with the key.
    assert_eq!(ts.patch(&format!("/api/v1/agents/{token_id}"), b(&w.owner), &json!({"heart_rate": true})).await.code(), 200);
    assert_eq!(ts.delete(&format!("/api/v1/auth/tokens/{token_id}"), b(&w.owner)).await.code(), 204);
    assert_eq!(ts.sql(|c| c.query_row("SELECT count(*) FROM agent_access", [], |r| r.get::<_, i64>(0)).unwrap()), 0);
    let left = ts.get("/api/v1/agents", b(&w.owner)).await.json;
    assert_eq!(left["agents"].as_array().unwrap().iter().map(id).collect::<Vec<_>>(), [other_id]);
}

/// [H8] Every place a logged session keeps a heart rate figure.
#[tokio::test]
async fn heart_rate_off_covers_every_session_type() {
    let w = world();
    let ts = &w.ts;
    let (_, tok) = agent(ts, &w.owner);
    let mut n = 0;
    for t in ["workout_run", "weight_workout", "cardio_session"] {
        let mut body = body_for(t, 1);
        body["heart_rate"] = json!({"avgBpm": 7654321});
        if t == "weight_workout" {
            body["heart_rate_exercise_segments"] = json!([{"exerciseId": "moon-press", "avgBpm": 7654321}]);
        }
        if t == "workout_run" {
            body["workout_snapshot"] = json!({"sessionHeartRate": {"avgBpm": 7654321}, "segments": [{"hrTargetBpm": 1234567}]});
        }
        let v = ts.create(b(&w.owner), "home", plural(t), body).await;
        let (err, text) = mcp(ts, &tok, "get", json!({"ref": v["ref"]})).await;
        assert!(!err && !text.contains("7654321"), "[H8] {t}: {text}");
        assert_eq!(text.contains("1234567"), t == "workout_run", "a target is part of the plan");
        assert!(ts.get(&url("home", t, &id(&v)), b(&w.owner)).await.json["heart_rate"]["avgBpm"] == json!(7654321));
        n += 1;
    }
    assert_eq!(n, 3);
}

/// [H8] Only the person whose agent it is, signed in, changes what it sees.
#[tokio::test]
async fn an_agent_cannot_give_itself_heart_rate() {
    let w = world();
    let ts = &w.ts;
    let (token_id, tok) = agent(ts, &w.owner);
    let (api_id, api) = ts.mint(&w.owner, "api", &["read", "draft", "write"], &["*"], &["private", "household"]);
    let p = format!("/api/v1/agents/{token_id}");
    let on = json!({"heart_rate": true});
    for (cred, want) in [(Cred::Bearer(&tok), 401), (Cred::Bearer(&api), 401), (b(&w.member), 404), (b(&w.admin), 404)] {
        assert_eq!(ts.patch(&p, cred, &on).await.code(), want, "[H8]");
    }
    assert_eq!(ts.get("/api/v1/agents", Cred::Bearer(&tok)).await.code(), 401);
    assert_eq!(ts.patch(&format!("/api/v1/agents/{api_id}"), b(&w.owner), &on).await.code(), 404, "not an agent's key");
    for bad in [json!({}), json!({"heart_rate": "yes"}), json!({"heart_rate": null})] {
        assert_eq!(ts.patch(&p, b(&w.owner), &bad).await.code(), 400);
    }
    assert_eq!(ts.sql(|c| c.query_row("SELECT count(*) FROM agent_access", [], |r| r.get::<_, i64>(0)).unwrap()), 0);
    assert_eq!(ts.get("/api/v1/agents", b(&w.member)).await.json, json!({"agents": []}), "[H8] someone else's agents");
}

/// An agent reads the guide, drafts the week, and it is a record once its person approves it.
#[tokio::test]
async fn an_agents_review_waits_for_its_person() {
    let w = world();
    let ts = &w.ts;
    let (_, tok) = agent(ts, &w.owner);
    let (err, guide) = mcp(ts, &tok, "coach_guide", json!({})).await;
    assert!(!err);
    for word in ["headline", "nextWeek", "watchOuts", "external_id", "week_start", "create_draft"] {
        assert!(guide.contains(word), "the guide leaves out {word}: {guide}");
    }
    let content = json!({"kind": "weekly", "week_start": "2024-05-06", "external_id": "client:week-2024-05-06", "period_label": "May 6 to 12", "period_start": "2024-05-06",
        "period_end": "2024-05-12", "generated_utc": "2024-05-13T12:00:00Z", "weight_unit": "lb", "model": "Moon Agent", "review": {"headline": "Steady", "nextWeek": [{"action": "Rest", "why": ""}]}});
    let (err, text) = mcp(ts, &tok, "create_draft", json!({"household": "home", "record_type": "coach_review", "content": content})).await;
    assert!(!err, "{text}");
    let list = format!("{API}/coach-reviews");
    assert_eq!(ts.get(&list, b(&w.owner)).await.json["coach_reviews"].as_array().map(Vec::len), Some(0), "an agent only drafts");
    let d = ts.get(&format!("{API}/drafts?drafted_by=agent"), b(&w.owner)).await.json["drafts"][0].clone();
    assert_eq!(ts.post(&format!("{API}/drafts/{}/done", id(&d)), b(&w.owner), &json!({})).await.code(), 200);
    let got = ts.get(&list, b(&w.owner)).await.json;
    assert_eq!((&got["coach_reviews"][0]["model"], &got["coach_reviews"][0]["week_start"]), (&json!("Moon Agent"), &json!("2024-05-06")), "{got}");
}
