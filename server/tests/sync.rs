//! `/sync/match`, `/sync/held`, `/share` and `/link-targets` (SCHEMA §3.2, §4.1, §9.5, §9.6).

mod common;
use common::*;

async fn matched(ts: &TestServer, cred: Cred<'_>, t: &str, app_ids: &[&str]) -> Vec<Value> {
    let r = ts.post(&format!("{API}/sync/match"), cred, &json!({"type": t, "app_ids": app_ids})).await;
    assert_eq!(r.code(), 200, "{}", said(&r));
    let m = r.json["matches"].as_array().unwrap().clone();
    assert_eq!(m.iter().map(|x| x["app_id"].as_str().unwrap()).collect::<Vec<_>>(), app_ids, "one answer for each, in order");
    m
}

#[tokio::test]
async fn match_says_here_deleted_or_unknown() {
    let w = world();
    let ts = &w.ts;
    let me = b(&w.owner);
    let mut n = 0;
    for (t, _) in TYPES {
        let key = |x: &str| match *t {
            "body_day" => format!("day-{}", day(x.len())),
            "training_profile" => "me".to_string(),
            _ => format!("{t}-{x}"),
        };
        let a = key("a");
        let i = import(ts, &w.owner, "home", t, &a, body_for(t, a.len().min(1))).await.unwrap_or_else(|_| panic!("{t}"));
        let one = url("home", t, &i);
        let m = matched(ts, me, t, &[&a, "never-seen"]).await;
        assert_eq!(m, vec![json!({"app_id": a, "state": "here", "id": i, "version": 1, "edited": false}), json!({"app_id": "never-seen", "state": "unknown"})], "{t}");
        if !HISTORY.contains(t) {
            ts.patch(&one, me, &json!({"expected_version": 1, "x": 1})).await;
            assert_eq!(matched(ts, me, t, &[&a]).await[0], json!({"app_id": a, "state": "here", "id": i, "version": 2, "edited": true}), "{t}");
        }
        // Deleted, back, and gone for good.
        assert_eq!(ts.delete(&one, me).await.code(), 204);
        assert_eq!(matched(ts, me, t, &[&a]).await[0], json!({"app_id": a, "state": "deleted"}), "{t}");
        ts.post(&format!("{one}/restore"), me, &json!({})).await;
        assert_eq!(matched(ts, me, t, &[&a]).await[0]["state"], json!("here"), "{t}");
        assert_eq!(ts.delete(&format!("{one}?hard=true"), me).await.code(), 204);
        assert_eq!(matched(ts, me, t, &[&a]).await[0], json!({"app_id": a, "state": "deleted"}), "{t}");
        // Uploaded again on purpose, it is here again.
        let again = import(ts, &w.owner, "home", t, &a, body_for(t, 1)).await.unwrap_or_else(|_| panic!("{t}"));
        assert_eq!(matched(ts, me, t, &[&a]).await[0]["id"], json!(again), "{t}");
        assert_eq!(ts.count("SELECT count(*) FROM deleted_app_ids"), 0, "{t}");
        n += 1;
    }
    assert_eq!(n, 32);
    // A record made without an app id goes by its own id.
    let g = id(&ts.create(me, "home", "goals", body_for("goal", 1)).await);
    assert_eq!(matched(ts, me, "goal", &[&g]).await[0]["id"], json!(g));
}

/// [B1] Another person's record, or household, answers as one that never was.
#[tokio::test]
async fn inv_match_is_no_oracle() {
    let w = world();
    let ts = &w.ts;
    let mut held = vec![];
    let mut n = 0;
    for (t, _) in TYPES {
        let mut body = body_for(t, 1);
        if SHAREABLE.contains(t) {
            body["visibility"] = json!("household");
        }
        let key = match *t {
            "body_day" => format!("day-{}", day(1)),
            "training_profile" => "me".into(),
            _ => "one".to_string(),
        };
        let i = import(ts, &w.owner, "home", t, &key, body).await.unwrap_or_else(|_| panic!("{t}"));
        import(ts, &w.stranger, "away", t, &key, body_for(t, 1)).await.unwrap_or_else(|_| panic!("{t}"));
        for who in [&w.member, &w.reader] {
            for k in [key.as_str(), i.as_str()] {
                assert_eq!(matched(ts, b(who), t, &[k]).await[0], json!({"app_id": k, "state": "unknown"}), "[B1] {t}");
                n += 1;
            }
        }
        if *t == "goal" {
            ts.delete(&format!("{}?hard=true", url("home", t, &i)), b(&w.owner)).await;
            assert_eq!(matched(ts, b(&w.member), t, &[&key]).await[0]["state"], json!("unknown"), "[B1] a deleted one");
        }
    }
    assert_eq!(n, 128);
    let (i, v) = session_with_detail(ts, &w.owner, "home", 1, 20).await;
    ts.patch(&url("home", "cardio_session", &i), b(&w.owner), &json!({"expected_version": 1, "visibility": "household", "share_detail": true})).await;
    for f in v["files"].as_array().unwrap() {
        held.push(json!({"record_id": i, "content_sha256": f["content_sha256"]}));
    }
    for who in [&w.member, &w.reader] {
        let r = ts.post(&format!("{API}/sync/held"), b(who), &json!({"files": held})).await;
        assert!(r.json["files"].as_array().unwrap().iter().all(|f| f["held"] == json!(false)), "[B1] {}", said(&r));
    }
    // A household they aren't in.
    for p in ["match", "held"] {
        let a = ts.post(&format!("{API}/sync/{p}"), b(&w.stranger), &json!({"type": "goal", "app_ids": [], "files": []})).await;
        let z = ts.post(&format!("/api/v1/households/nosuch/sync/{p}"), b(&w.stranger), &json!({"type": "goal", "app_ids": [], "files": []})).await;
        assert_eq!((a.code(), &a.body), (z.code(), &z.body), "[B1]");
    }
}

#[tokio::test]
async fn match_and_held_refuse_what_they_cant_answer() {
    let w = world();
    let many: Vec<String> = (0..501).map(|i| format!("a{i}")).collect();
    let files: Vec<Value> = (0..101).map(|_| json!({"record_id": homebrew_server::util::new_id(), "content_sha256": sha(b"x")})).collect();
    for (p, body) in [
        ("match", json!({"type": "nosuch", "app_ids": []})),
        ("match", json!({"type": "goal"})),
        ("match", json!({"type": "goal", "app_ids": [1]})),
        ("match", json!({"type": "goal", "app_ids": many})),
        ("held", json!({"files": files})),
        ("held", json!({"files": [{"record_id": "x"}]})),
        ("held", json!({})),
    ] {
        let r = w.ts.post(&format!("{API}/sync/{p}"), b(&w.owner), &body).await;
        assert_eq!(r.code(), 400, "{p}: {}", said(&r));
    }
    let m = matched(&w.ts, b(&w.owner), "goal", &many[..500].iter().map(String::as_str).collect::<Vec<_>>()).await;
    assert_eq!(m.len(), 500);
}

/// The phone may let go of detail only on this answer, so it must come from the bytes on disk.
#[tokio::test]
async fn held_reads_the_files() {
    let w = world();
    let ts = &w.ts;
    let me = &w.owner;
    let ask = |files: Value| async move {
        let r = ts.post(&format!("{API}/sync/held"), b(me), &json!({"files": files})).await;
        assert_eq!(r.code(), 200, "{}", said(&r));
        r.json["files"].as_array().unwrap().iter().map(|f| f["held"].as_bool().unwrap()).collect::<Vec<_>>()
    };
    let (i, v) = session_with_detail(ts, &w.owner, "home", 1, 300).await;
    let (other, _) = session_with_detail(ts, &w.owner, "home", 2, 300).await;
    let q = |r: &str, c: &Value| json!({"record_id": r, "content_sha256": c});
    let (g, h) = (v["files"][0]["content_sha256"].clone(), v["files"][1]["content_sha256"].clone());
    assert_eq!(ask(json!([q(&i, &g), q(&i, &h), q(&other, &g), q(&i, &json!(sha(b"no")))])).await, [true, true, false, false]);
    // One byte changed on disk, then cut short, then gone.
    let p = blob(ts, &stored_sha(ts, &i, "gps"));
    let good = std::fs::read(&p).unwrap();
    let mut bad = good.clone();
    *bad.last_mut().unwrap() ^= 1;
    for (what, bytes) in [("changed", Some(&bad[..])), ("cut short", Some(&good[..good.len() / 2])), ("empty", Some(&[][..])), ("gone", None)] {
        std::fs::remove_file(&p).ok();
        if let Some(x) = bytes {
            std::fs::write(&p, x).unwrap();
        }
        assert_eq!(ask(json!([q(&i, &g), q(&i, &h)])).await, [false, true], "{what}");
    }
    std::fs::write(&p, &good).unwrap();
    assert_eq!(ask(json!([q(&i, &g)])).await, [true]);
    // [O7] Damaged, and sent again by the phone, it is whole again.
    std::fs::write(&p, &bad).unwrap();
    upload(ts, me, "home", &good).await;
    assert_eq!(ask(json!([q(&i, &g)])).await, [true], "[O7]");
    // Lost by the server and sent again by the phone, it is whole again.
    std::fs::remove_file(&p).unwrap();
    assert_eq!(ask(json!([q(&i, &g)])).await, [false]);
    upload(ts, me, "home", &good).await;
    assert_eq!(ask(json!([q(&i, &g)])).await, [true]);
    // A deleted workout's detail isn't kept for anyone.
    ts.delete(&url("home", "cardio_session", &i), b(&w.owner)).await;
    assert_eq!(ask(json!([q(&i, &g)])).await, [false]);
    // Photos.
    let mut body = body_for("body_day", 1);
    let e = photo_entry(ts, &w.owner, "home", 1).await;
    body["files"] = json!([e]);
    let d = id(&ts.create(b(&w.owner), "home", "body-days", body).await);
    assert_eq!(ask(json!([q(&d, &e["sha256"])])).await, [true]);
}

#[tokio::test]
async fn share_changes_all_or_none() {
    let w = world();
    let ts = &w.ts;
    let made = by_type(&make_all(ts, &w.owner, "home", false, 1).await);
    let theirs = make(ts, &w.member, "home", "workout", json!({"name": "Theirs", "visibility": "household"})).await;
    let share = |who: Cred<'static>, body: Value| async move { ts.post(&format!("{API}/share"), who, &body).await };
    let me: Cred<'static> = Cred::Bearer(Box::leak(w.owner.session.clone().into_boxed_str()));
    let shared = || ts.count("SELECT (SELECT count(*) FROM workouts WHERE visibility = 'household' AND name <> 'Theirs') + (SELECT count(*) FROM programs WHERE visibility = 'household')");
    let r = share(me, json!({"visibility": "household", "ids": [made["workout"], made["program"]]})).await;
    assert_eq!((r.code(), &r.json, shared()), (200, &json!({"changed": 2}), 2));
    let r = share(me, json!({"visibility": "household", "ids": [made["workout"]]})).await;
    assert_eq!(r.json, json!({"changed": 0}));
    let r = share(me, json!({"visibility": "private", "types": ["workout", "program"]})).await;
    assert_eq!((r.code(), &r.json, shared()), (200, &json!({"changed": 2}), 0));
    // One bad one stops them all.
    for (bad, code) in [(made["goal"].clone(), 400), (theirs.clone(), 403), (homebrew_server::util::new_id(), 404)] {
        let r = share(me, json!({"visibility": "household", "ids": [made["workout"], bad]})).await;
        assert_eq!((r.code(), shared()), (code, 0), "{}", said(&r));
    }
    for bad in [json!({"visibility": "public", "ids": []}), json!({"visibility": "household"}), json!({"visibility": "household", "types": ["nosuch"]}), json!({"visibility": "household", "ids": "x"})] {
        assert_eq!(share(me, bad.clone()).await.code(), 400, "{bad}");
    }
}

/// What CypherLog may offer: the caller's own gear, switched on (SCHEMA §4.1).
#[tokio::test]
async fn link_targets_lists_gear_that_is_switched_on() {
    let w = world();
    let ts = &w.ts;
    let gear = |name: &str, on: bool, vis: &str| json!({"name": name, "catalog_kind": "BARBELL", "show_in_cypherlog": on, "visibility": vis, "details": {"barbell": {"barType": "OLYMPIC_MENS"}}});
    let bar = id(&ts.create(b(&w.owner), "home", "equipment", gear("Moon Bar", true, "private")).await);
    let rack = id(&ts.create(b(&w.owner), "home", "equipment", gear("comet Rack", true, "household")).await);
    ts.create(b(&w.owner), "home", "equipment", gear("Rings", false, "household")).await;
    ts.create(b(&w.member), "home", "equipment", gear("Their Bar", true, "household")).await;
    let peer = ts.mint(&w.owner, "peer_app", &["read", "peer"], &["*"], &["private", "household"]).1;
    let shared_only = ts.mint(&w.owner, "peer_app", &["read", "peer"], &["*"], &["household"]).1;
    let list = |tok: String, q: &'static str| async move {
        let r = ts.get(&format!("/api/v1/link-targets?{q}"), Cred::Bearer(&tok)).await;
        assert_eq!(r.code(), 200, "{q}: {}", said(&r));
        r.json["targets"].as_array().unwrap().clone()
    };
    let all = list(peer.clone(), "type=equipment").await;
    assert_eq!(all, vec![json!({"ref": format!("erv:equipment:{rack}"), "type": "equipment", "name": "comet Rack"}), json!({"ref": format!("erv:equipment:{bar}"), "type": "equipment", "name": "Moon Bar"})]);
    assert_eq!(list(peer.clone(), "type=equipment&q=moon").await.len(), 1);
    assert_eq!(list(shared_only, "type=equipment").await.len(), 1, "a key that sees only shared records");
    for q in ["type=workout", "", "type=body_day"] {
        assert_eq!(ts.get(&format!("/api/v1/link-targets?{q}"), Cred::Bearer(&peer)).await.code(), 400, "{q}");
    }
    // Switched off, or deleted, it is gone from the list.
    ts.patch(&url("home", "equipment", &bar), b(&w.owner), &json!({"expected_version": 1, "show_in_cypherlog": false})).await;
    ts.delete(&url("home", "equipment", &rack), b(&w.owner)).await;
    assert_eq!(list(peer, "type=equipment").await, Vec::<Value>::new());
}

/// [O8] A phone that never had an import brings its old unified workouts too, once. Nothing else may make one.
#[tokio::test]
async fn the_phone_brings_its_unified_history() {
    let w = world();
    let ts = &w.ts;
    let at = format!("{API}/sync/history");
    for t in HISTORY {
        let mut record = body_for(t, 1);
        record["external_id"] = json!("client:old-1");
        let body = json!({"type": t, "record": record});
        assert_eq!(ts.post(&at, web(&w.owner), &body).await.code(), 403, "{t}: not from the web app");
        let first = ts.post(&at, b(&w.owner), &body).await;
        assert_eq!(first.code(), 201, "{t}: {}", said(&first));
        let again = ts.post(&at, b(&w.owner), &body).await;
        assert_eq!((again.code(), &again.json), (200, &first.json), "{t}");
        assert_eq!(first.json["visibility"], json!("private"), "[H6] {t}");
        assert_eq!(matched(ts, b(&w.owner), t, &["old-1"]).await[0]["state"], json!("here"), "{t}");
        assert_eq!(ts.count(&format!("SELECT count(*) FROM {}", table(t))), 1, "{t}");
    }
    // With its recording.
    let e = json!([detail(ts, &w.owner, "home", "heart_rate", &hr(9, 3)).await]);
    let mut record = body_for("unified_session", 3);
    record["external_id"] = json!("client:old-3");
    record["files"] = e;
    let r = ts.post(&at, b(&w.owner), &json!({"type": "unified_session", "record": record})).await;
    assert_eq!((r.code(), r.json["files"].as_array().map(Vec::len)), (201, Some(1)), "{}", said(&r));
    let bare = body_for("unified_routine", 2);
    for (t, rec) in [("goal", body_for("goal", 1)), ("unified_routine", bare)] {
        assert_eq!(ts.post(&at, b(&w.owner), &json!({"type": t, "record": rec})).await.code(), 400, "{t}");
    }
}

/// [B1] The counts are the caller's own live records, never anyone else's, shared or not.
#[tokio::test]
async fn counts_are_ones_own() {
    let w = world();
    let ts = &w.ts;
    let counts = |c: &'static str| format!("/api/v1/households/{c}/sync/counts");
    let mine = b(&w.owner);
    let first = id(&ts.create(mine, "home", "goals", body_for("goal", 1)).await);
    ts.create(mine, "home", "goals", body_for("goal", 2)).await;
    ts.create(b(&w.member), "home", "goals", body_for("goal", 3)).await;
    ts.post(&format!("{API}/share"), b(&w.member), &json!({"visibility": "household", "types": ["goal"]})).await;
    let r = ts.get(&counts("home"), mine).await;
    assert_eq!(r.json["counts"].as_object().unwrap().len(), TYPES.len());
    assert_eq!((&r.json["counts"]["goal"], &r.json["counts"]["workout"]), (&json!(2), &json!(0)), "[B1] {}", said(&r));
    ts.delete(&url("home", "goal", &first), mine).await;
    assert_eq!(ts.get(&counts("home"), mine).await.json["counts"]["goal"], json!(1));
    assert_eq!(ts.get(&counts("nosuch"), mine).await.code(), 404, "[B1]");
}
