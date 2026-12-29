//! Cards (SCHEMA §4) and the MCP tools (§5), and that neither says more than it should (B2, H8).

mod common;
use common::*;

#[tokio::test]
async fn cards_say_what_the_spec_says() {
    let w = world();
    let ts = &w.ts;
    let mut seen = 0;
    for (t, i) in make_all(ts, &w.owner, "home", false, 1).await {
        let r = ts.get(&format!("/api/v1/cards/erv:{t}:{i}"), b(&w.owner)).await;
        assert_eq!(r.code(), 200, "{t}: {}", said(&r));
        let c = &r.json;
        let d = json!(day(1));
        let fig = |l: &str| c["figures"].as_array().unwrap().iter().find(|f| f["label"] == json!(l)).map(|f| f["value"].as_str().unwrap().to_string());
        assert_eq!(c["url"], json!(format!("{}/{}/{i}", homebrew_server::testkit::PUBLIC_URL, plural(t))), "{t}");
        let (title, summary, date): (&str, Value, Value) = match t {
            "weight_workout" => ("Push 1", json!("2 exercises"), d),
            "cardio_session" => ("Run", Value::Null, d),
            "stretch_session" => ("Evening 1", Value::Null, d),
            "workout_run" => ("Orbit Day 1", json!("0 parts"), d),
            "equipment" => ("Moon Bar 1", json!("barbell"), Value::Null),
            "exercise" => ("Moon Press 1", Value::Null, Value::Null),
            "stretch" => ("Comet Reach 1", Value::Null, Value::Null),
            "cardio_activity" => ("Dune Hopping 1", Value::Null, Value::Null),
            "workout" => ("Orbit Day 1", Value::Null, Value::Null),
            "program" => ("Lunar Block 1", Value::Null, Value::Null),
            "weight_routine" => ("Push 1", Value::Null, Value::Null),
            "cardio_routine" => ("Easy Miles 1", Value::Null, Value::Null),
            "cardio_quick_launch" => ("Quick Run 1", Value::Null, Value::Null),
            "stretch_routine" => ("Evening 1", Value::Null, Value::Null),
            // Everything else: its kind, and its day if it has one.
            "program_mark" => ("Plan check", Value::Null, d),
            "unified_session" => ("Unified workout", Value::Null, d),
            "unified_routine" => ("Unified routine", Value::Null, Value::Null),
            "heat_cold_session" => ("Sauna or cold plunge", Value::Null, d),
            "light_device" => ("Light device", Value::Null, Value::Null),
            "light_routine" => ("Light routine", Value::Null, Value::Null),
            "light_session" => ("Light session", Value::Null, d),
            "supplement" => ("Supplement", Value::Null, Value::Null),
            "supplement_routine" => ("Supplement routine", Value::Null, Value::Null),
            "supplement_log" => ("Supplement log", Value::Null, d),
            "fast" => ("Fast", Value::Null, d),
            "body_day" => ("Body log", Value::Null, d),
            "reminder" => ("Reminder", Value::Null, Value::Null),
            "goal" => ("Goal", Value::Null, Value::Null),
            "training_profile" => ("Training profile", Value::Null, Value::Null),
            "standard" => ("Standard", Value::Null, Value::Null),
            "standard_result" => ("Standard result", Value::Null, d),
            "coach_review" => ("Coach review", Value::Null, d),
            _ => panic!("{t}"),
        };
        assert_eq!((&c["title"], &c["summary"], &c["date"]), (&json!(title), &summary, &date), "{t}");
        match t {
            "weight_workout" => assert_eq!((fig("Sets"), fig("Duration")), (Some("2".into()), Some("1 h 0 min".into()))),
            "cardio_session" => assert_eq!((fig("Duration"), fig("Distance")), (Some("1 h 0 min".into()), Some("9.88 km (6.14 mi)".into()))),
            "stretch_session" => assert_eq!(fig("Duration"), Some("12 min".into())),
            "workout_run" => assert_eq!(fig("Duration"), Some("1 h 0 min".into())),
            _ => assert_eq!(c["figures"], json!([]), "{t}"),
        }
        seen += 1;
    }
    assert_eq!(seen, 32);
    // Without a routine, and without anything.
    let plain = make(ts, &w.owner, "home", "weight_workout", json!({"date": "2024-01-01", "source": "MANUAL", "entries": [{"exerciseId": "x", "sets": []}]})).await;
    let c = ts.get(&format!("/api/v1/cards/erv:weight_workout:{plain}"), b(&w.owner)).await.json;
    assert_eq!((&c["title"], &c["summary"], &c["figures"]), (&json!("Lifting"), &json!("1 exercise"), &json!([{"label": "Sets", "value": "0"}])));
    let plain = make(ts, &w.owner, "home", "stretch_session", json!({"date": "2024-01-01", "logged_utc": "2024-01-01T00:00:00Z", "total_minutes": 90})).await;
    assert_eq!(ts.get(&format!("/api/v1/cards/erv:stretch_session:{plain}"), b(&w.owner)).await.json["title"], json!("Stretching"));
}

/// [B2] Counts, cards, lists and search never count or name what the caller can't see.
#[tokio::test]
async fn inv_derived_follows_source() {
    let w = world();
    let ts = &w.ts;
    let mut run = body_for("workout_run", 1);
    run["external_id"] = json!("client:run-1");
    run["visibility"] = json!("household");
    let r = id(&ts.create(b(&w.owner), "home", "workout-runs", run).await);
    let mut parts = vec![];
    for (t, vis) in [("weight_workout", "household"), ("cardio_session", "private"), ("stretch_session", "private")] {
        let mut body = body_for(t, 1);
        body["run_id"] = json!("run-1");
        body["visibility"] = json!(vis);
        parts.push((t, make(ts, &w.owner, "home", t, body).await));
    }
    // Someone else naming the same run adds nothing to it.
    let mut theirs = body_for("stretch_session", 2);
    theirs["run_id"] = json!("run-1");
    theirs["visibility"] = json!("household");
    make(ts, &w.member, "home", "stretch_session", theirs).await;
    let summary = |cred: Cred<'static>| {
        let r = r.clone();
        async move { ts.get(&format!("/api/v1/cards/erv:workout_run:{r}"), cred).await.json["summary"].as_str().unwrap().to_string() }
    };
    let leak = |s: &str| -> &'static str { Box::leak(s.to_string().into_boxed_str()) };
    let (me, them) = (Cred::Bearer(leak(&w.owner.session)), Cred::Bearer(leak(&w.member.session)));
    assert_eq!((summary(me).await, summary(them).await), ("3 parts".into(), "1 part".into()), "[B2]");
    ts.delete(&url("home", parts[1].0, &parts[1].1), b(&w.owner)).await;
    assert_eq!(summary(me).await, "2 parts", "[B2] a deleted part is counted");
    let narrow = ts.mint(&w.owner, "api", &["read"], &["*"], &["household"]).1;
    assert_eq!(summary(Cred::Bearer(leak(&narrow))).await, "1 part", "[B2] a key that sees only shared records");
    // The exercise index.
    let mut hidden = body_for("weight_workout", 3);
    hidden["entries"] = json!([{"exerciseId": "secret-lift", "sets": []}]);
    make(ts, &w.owner, "home", "weight_workout", hidden).await;
    let a = ts.get(&format!("{API}/weight-workouts?exercise_id=secret-lift"), them).await;
    let z = ts.get(&format!("{API}/weight-workouts?exercise_id=no-such-lift"), them).await;
    assert_eq!((a.code(), &a.body), (200, &z.body), "[B2] the index names a hidden workout");
    // Search finds a person's own words, never a hidden record, and nothing by an id or an address.
    let found = |cred: Cred<'static>, q: &'static str| async move { ts.get(&format!("{API}/search?q={q}"), cred).await.json["results"].as_array().unwrap().len() };
    let mut s = body_for("cardio_session", 4);
    s["route_image_url"] = json!("https://pictures.example/atoll.png");
    s["visibility"] = json!("household");
    s["routine_name"] = json!("Tidal Loop");
    make(ts, &w.owner, "home", "cardio_session", s).await;
    make(ts, &w.owner, "home", "body_day", json!({"date": "2024-06-01", "note": "felt buoyant"})).await;
    for (q, mine, others) in [("tidal", 1, 1), ("buoyant", 1, 0), ("atoll", 0, 0), ("run-1", 0, 0)] {
        assert_eq!((found(me, q).await, found(them, q).await), (mine, others), "[B2] {q}");
    }
}

/// [H8] No card holds a weight, measurement, heart rate, place, note, supplement name or photo.
#[tokio::test]
async fn cards_hold_nothing_sensitive() {
    let w = world();
    let ts = &w.ts;
    let mut refs = vec![];
    let planted = "PLANTEDWORD";
    for (t, _) in TYPES {
        let mut body = body_for(t, 1);
        let m = body.as_object_mut().unwrap();
        for (k, v) in m.iter_mut() {
            let is_name = ["name", "routine_name", "workout_name", "title"].contains(&k.as_str());
            if v.is_string() && !(is_name && SHAREABLE.contains(t)) && ["notes", "note", "brand", "description", "procedure", "period_label", "name", "title", "routine_name"].contains(&k.as_str()) {
                *v = json!(planted);
            }
        }
        for k in ["weight_kg", "value", "temp_value", "ruck_load_kg", "estimated_kcal"] {
            if erv::app().record(t).unwrap().field(k).is_some() {
                m.insert(k.into(), json!(7654321.5));
            }
        }
        if erv::app().record(t).unwrap().field("heart_rate").is_some() {
            m.insert("heart_rate".into(), json!({"avgBpm": 7654321, "place": planted}));
        }
        refs.push(format!("erv:{t}:{}", make(ts, &w.owner, "home", t, body).await));
    }
    let r = ts.post("/api/v1/cards", b(&w.owner), &json!({"refs": refs})).await;
    assert_eq!(r.json["cards"].as_array().unwrap().len(), 32, "{}", said(&r));
    let text = String::from_utf8_lossy(&r.body);
    assert!(!text.contains(planted) && !text.contains("7654321"), "[H8] a card says too much: {text}");
}

#[tokio::test]
async fn mcp_tools_read_and_show_no_detail() {
    let w = world();
    let ts = &w.ts;
    let tok = ts.mint(&w.owner, "mcp", &["read", "draft"], &["*"], &["private", "household"]).1;
    let list = ts.post("/mcp", Cred::Bearer(&tok), &json!({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})).await;
    let names: Vec<&str> = list.json["result"]["tools"].as_array().unwrap().iter().map(|t| t["name"].as_str().unwrap()).collect();
    assert_eq!(names, ["search", "get", "get_card", "list_links", "recent_changes", "create_draft", "list_records", "exercise_history", "coach_guide", "heart_rate", "workout_guide", "training_context", "list_catalog", "check_workout", "list_drafts", "revise_draft", "discard_draft", "program_guide", "check_program", "list_requests", "complete_request"]);
    let made = make_all(ts, &w.owner, "home", false, 1).await;
    for (t, i) in &made {
        let (err, text) = mcp(ts, &tok, "list_records", json!({"household": "home", "type": t, "filters": {"owner": "me"}, "limit": 5})).await;
        assert!(!err && text.contains(i.as_str()), "{t}: {text}");
    }
    let (_, text) = mcp(ts, &tok, "exercise_history", json!({"household": "home", "exercise_id": "moon-press", "from": "2020-01-01", "to": "2030-01-01"})).await;
    assert!(text.contains(&of(&made, "weight_workout")), "{text}");
    let (_, text) = mcp(ts, &tok, "exercise_history", json!({"household": "home", "exercise_id": "moon-press", "to": "2001-01-01"})).await;
    assert!(!text.contains(&of(&made, "weight_workout")));
    for (tool, args) in [
        ("list_records", json!({"household": "home", "type": "nosuch"})),
        ("list_records", json!({"household": "home", "type": "goal", "filters": {"nosuch": "x"}})),
        ("list_records", json!({"household": "home", "type": "goal", "filters": {"from": "2024-01-01"}})),
        ("exercise_history", json!({"household": "home"})),
    ] {
        assert!(mcp(ts, &tok, tool, args.clone()).await.0, "{tool} {args}");
    }
    // Every filter the tool names is one the route knows.
    for (t, _, filters) in erv::mcp::LIST_FILTERS {
        for f in *filters {
            let v = if ["from", "to"].contains(f) { "2024-01-01" } else { "x" };
            assert!(!mcp(ts, &tok, "list_records", json!({"household": "home", "type": t, "filters": {*f: v}})).await.0, "{t} {f}");
        }
    }
    // A route, its picture and its preview reach no tool, and no agent's direct request.
    let (i, v) = session_with_detail(ts, &w.owner, "home", 8, 300).await;
    ts.patch(&url("home", "cardio_session", &i), b(&w.owner), &json!({"expected_version": 1, "route_image_url": "https://pictures.example/a.png"})).await;
    let r = format!("erv:cardio_session:{i}");
    let mut n = 0;
    for (tool, args) in [
        ("get", json!({"ref": r})),
        ("get_card", json!({"ref": r})),
        ("recent_changes", json!({"household": "home"})),
        ("list_records", json!({"household": "home", "type": "cardio_session"})),
        ("search", json!({"household": "home", "q": "run"})),
    ] {
        let (err, text) = mcp(ts, &tok, tool, args).await;
        assert!(!err && text.contains(&i), "{tool}: {text}");
        assert!(!text.contains("\"preview\":[") && !text.contains("-120.") && !text.contains("pictures.example"), "[H8] mcp {tool} shows the route: {text}");
        n += 1;
    }
    let one = url("home", "cardio_session", &i);
    for p in [format!("{one}/files/{}", id(&v["files"][0])), format!("{one}/series?role=gps"), format!("{one}/series?role=heart_rate")] {
        assert_eq!(ts.get(&p, Cred::Bearer(&tok)).await.code(), 404, "[H8] {p}");
        n += 1;
    }
    assert_eq!(n, 8);
}
