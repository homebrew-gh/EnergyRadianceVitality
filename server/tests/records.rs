//! Every record type over its routes (SCHEMA §1, §2, §3.1), and who may see it (§1.6; H6, B4).

mod common;
use common::*;

#[tokio::test]
async fn every_type_round_trips() {
    let w = world();
    let ts = &w.ts;
    let app = erv::app();
    assert_eq!(app.records.iter().map(|r| (r.name, r.plural)).collect::<Vec<_>>(), TYPES.to_vec());
    let mut fields = 0;
    for (t, i) in make_all(ts, &w.owner, "home", false, 1).await {
        let sent = body_for(t, 1);
        for cred in [b(&w.owner), web(&w.owner)] {
            let got = ts.get(&url("home", t, &i), cred).await;
            assert_eq!(got.code(), 200, "{t}: {}", said(&got));
            for (k, v) in sent.as_object().unwrap() {
                assert_eq!(&got.json[k], v, "{t}.{k}");
                fields += 1;
            }
        }
        // And in the type's list.
        let l = ts.get(&format!("{API}/{}", plural(t)), b(&w.owner)).await;
        assert_eq!(l.json[plural(t).replace('-', "_")][0]["id"], json!(i), "{t} list: {}", said(&l));
    }
    assert_eq!(fields, 2 * 147, "[B19] fields compared");
}

/// Numbers come back as the double that went in (SCHEMA §1.2).
#[tokio::test]
async fn numbers_come_back_exactly() {
    let w = world();
    let mut n = 0;
    for v in [80.739448f64, 61.23496995, 0.1 + 0.2, 1.0 / 3.0, 74.84274105000001, 1e-7, 123456789.12345679] {
        let r = w.ts.create(b(&w.owner), "home", "standard-results", json!({"date": "2024-01-01", "standard_id": "s", "event_id": "e", "value": v})).await;
        let back = w.ts.get(&url("home", "standard_result", &id(&r)), b(&w.owner)).await.json;
        assert_eq!(back["value"].as_f64().unwrap().to_bits(), v.to_bits());
        let r = w.ts.create(b(&w.owner), "home", "weight-workouts", json!({"date": "2024-01-01", "source": "MANUAL", "entries": [{"exerciseId": "x", "sets": [{"weightKg": v}]}]})).await;
        let back = w.ts.get(&url("home", "weight_workout", &id(&r)), b(&w.owner)).await.json;
        assert_eq!(back["entries"][0]["sets"][0]["weightKg"].as_f64().unwrap().to_bits(), v.to_bits());
        n += 1;
    }
    assert_eq!(n, 7);
}

/// [B4]
#[tokio::test]
async fn inv_unknown_fields_survive() {
    let w = world();
    let ts = &w.ts;
    let odd = json!({"nested": [1, {"deep": 0.30000000000000004}], "text": "kept"});
    let mut n = 0;
    for (t, _) in TYPES.iter().filter(|(t, _)| !HISTORY.contains(t)) {
        let mut body = body_for(t, 1);
        body["fieldFromTomorrow"] = odd.clone();
        // Through a draft a person approves, then an edit that doesn't mention it.
        let d = ts.post(&format!("{API}/drafts"), b(&w.owner), &json!({"record_type": t, "content": body})).await;
        assert_eq!(d.code(), 201, "{t}: {}", said(&d));
        let made = ts.post(&format!("{API}/drafts/{}/done", id(&d.json)), b(&w.owner), &json!({})).await;
        assert!(made.code() < 300, "{t}: {}", said(&made));
        let l = ts.get(&format!("{API}/{}", plural(t)), b(&w.owner)).await.json;
        let i = id(&l[plural(t).replace('-', "_")][0]);
        let e = ts.patch(&url("home", t, &i), b(&w.owner), &json!({"expected_version": 1, "another": 7})).await;
        assert_eq!(e.code(), 200, "{t}: {}", said(&e));
        let got = ts.get(&url("home", t, &i), b(&w.owner)).await.json;
        assert_eq!((&got["fieldFromTomorrow"], &got["another"]), (&odd, &json!(7)), "[B4] {t}");
        n += 1;
    }
    for t in HISTORY {
        let mut body = body_for(t, 1);
        body["fieldFromTomorrow"] = odd.clone();
        let i = make(ts, &w.owner, "home", t, body).await;
        assert_eq!(ts.get(&url("home", t, &i), b(&w.owner)).await.json["fieldFromTomorrow"], odd, "[B4] {t}");
        n += 1;
    }
    assert_eq!(n, 32);
}

/// Text that is never NULL takes `null` as empty, so a client may send either.
#[tokio::test]
async fn null_text_is_empty_text() {
    let w = world();
    let r = w.ts.create(b(&w.owner), "home", "light-devices", json!({"name": "Panel", "device_type": "RED_NIR", "notes": null})).await;
    assert_eq!(r["notes"], json!(""));
    let r = w.ts.patch(&url("home", "light_device", &id(&r)), b(&w.owner), &json!({"expected_version": 1, "brand": null})).await;
    assert_eq!((r.code(), &r.json["brand"]), (200, &json!("")), "{}", said(&r));
}

/// [H6]
#[tokio::test]
async fn private_by_default_with_two_members() {
    let w = world();
    let ts = &w.ts;
    let made = make_all(ts, &w.owner, "home", false, 1).await;
    assert_eq!(made.len(), 32);
    for (t, i) in &made {
        assert_eq!(ts.get(&url("home", t, i), b(&w.owner)).await.json["visibility"], json!("private"), "[H6] {t}");
        assert_eq!(ts.get(&url("home", t, i), b(&w.member)).await.code(), 404, "[H6] {t} is visible to another member");
    }
    // An agent's draft, once approved, too.
    let (_, tok) = ts.mint(&w.owner, "mcp", &["read", "draft"], &["*"], &["private", "household"]);
    let mut n = 0;
    for (t, _) in TYPES.iter().filter(|(t, _)| !HISTORY.contains(t) && !ONE_EACH.contains(t)) {
        let d = ts.post(&format!("{API}/drafts"), Cred::Bearer(&tok), &json!({"record_type": t, "content": body_for(t, 40)})).await;
        assert_eq!(d.code(), 201, "{t}: {}", said(&d));
        let r = ts.post(&format!("{API}/drafts/{}/done", id(&d.json)), web(&w.owner), &json!({})).await;
        assert!(r.code() < 300, "{t}: {}", said(&r));
        n += 1;
    }
    for (t, _) in TYPES {
        assert_eq!(ts.count(&format!("SELECT count(*) FROM {} WHERE visibility <> 'private'", table(t))), 0, "[H6] {t}");
    }
    assert_eq!(n, 29);
}

/// [H6]
#[tokio::test]
async fn never_shareable_types() {
    let w = world();
    let ts = &w.ts;
    let made = by_type(&make_all(ts, &w.owner, "home", false, 1).await);
    let (mut refused, mut shared) = (0, 0);
    for (t, pl) in TYPES {
        let one = url("home", t, &made[t]);
        let edit = ts.patch(&one, b(&w.owner), &json!({"expected_version": 1, "visibility": "household"})).await;
        let share = ts.post(&format!("{API}/share"), b(&w.owner), &json!({"visibility": "household", "ids": [made[t]]})).await;
        let share_type = ts.post(&format!("{API}/share"), b(&w.owner), &json!({"visibility": "household", "types": [t]})).await;
        if SHAREABLE.contains(t) {
            assert_eq!((edit.code(), share.code(), share_type.code()), (200, 200, 200), "{t}: {} {} {}", said(&edit), said(&share), said(&share_type));
            assert_eq!(ts.get(&one, b(&w.member)).await.code(), 200, "{t}");
            shared += 1;
            continue;
        }
        assert_eq!((share.code(), share_type.code()), (400, 400), "[H6] {t}: {} {}", said(&share), said(&share_type));
        assert!(edit.code() == 400 || HISTORY.contains(t) && edit.code() == 405, "[H6] {t}: {}", said(&edit));
        let mut body = body_for(t, 50);
        body["visibility"] = json!("household");
        assert!(import(ts, &w.owner, "home", t, "shared-by-import", body.clone()).await.is_err(), "[H6] {t} imported as shared");
        refused += 4;
        if !HISTORY.contains(t) {
            let r = ts.post(&format!("{API}/{pl}"), b(&w.owner), &body).await;
            assert_eq!(r.code(), 400, "[H6] {t} made as shared: {}", said(&r));
            let d = ts.post(&format!("{API}/drafts"), b(&w.owner), &json!({"record_type": t, "content": body})).await;
            if d.code() == 201 {
                let r = ts.post(&format!("{API}/drafts/{}/done", id(&d.json)), b(&w.owner), &json!({})).await;
                assert_eq!(r.code(), 400, "[H6] {t} approved as shared: {}", said(&r));
            }
            refused += 2;
        }
        assert_eq!(ts.count(&format!("SELECT count(*) FROM {} WHERE visibility = 'household'", table(t))), 0, "[H6] {t}");
    }
    assert_eq!((shared, refused), (14, 16 * 6 + 2 * 4));
}

/// Records with a natural key meet at one record, whoever made them (SCHEMA §1.3).
#[tokio::test]
async fn natural_keys() {
    let w = world();
    let ts = &w.ts;
    let ext = |i: &str, t: &str| ts.sql(|c| c.query_row(&format!("SELECT external_id FROM {} WHERE id = ?1", table(t)), [i], |r| r.get::<_, Option<String>>(0)).unwrap());
    let body = |d: &str| json!({"date": d, "weight_kg": 80.0});
    // Made without one, by an agent's draft for example: it gets it.
    let a = id(&ts.create(b(&w.owner), "home", "body-days", body("2024-03-01")).await);
    assert_eq!(ext(&a, "body_day").as_deref(), Some("client:day-2024-03-01"));
    // So the phone's own create of that day finds it.
    let mut again = body("2024-03-01");
    again["external_id"] = json!("client:day-2024-03-01");
    let r = ts.post(&format!("{API}/body-days"), b(&w.owner), &again).await;
    assert_eq!((r.code(), id(&r.json)), (200, a.clone()));
    // A second one, a wrong key and moving a day are refused.
    assert_eq!(ts.post(&format!("{API}/body-days"), b(&w.owner), &body("2024-03-01")).await.code(), 409);
    let mut wrong = body("2024-03-02");
    wrong["external_id"] = json!("client:day-2024-03-03");
    assert_eq!(ts.post(&format!("{API}/body-days"), b(&w.owner), &wrong).await.code(), 400);
    assert_eq!(ts.patch(&url("home", "body_day", &a), b(&w.owner), &json!({"expected_version": 1, "date": "2024-03-09"})).await.code(), 400);
    // The profile, and a week's review.
    let p = id(&ts.create(b(&w.owner), "home", "training-profiles", body_for("training_profile", 1)).await);
    assert_eq!(ext(&p, "training_profile").as_deref(), Some("client:me"));
    let mut week = body_for("coach_review", 1);
    week["kind"] = json!("weekly");
    assert_eq!(ts.post(&format!("{API}/coach-reviews"), b(&w.owner), &week).await.code(), 400, "a weekly review needs its week");
    week["week_start"] = json!("2026-01-26");
    let c = id(&ts.create(b(&w.owner), "home", "coach-reviews", week).await);
    assert_eq!(ext(&c, "coach_review").as_deref(), Some("client:week-2026-01-26"));
    // Any other app id must have the suite's form.
    let mut g = body_for("goal", 1);
    g["external_id"] = json!("nostr:goal:1");
    assert_eq!(ts.post(&format!("{API}/goals"), b(&w.owner), &g).await.code(), 400);
    assert_eq!(ts.count("SELECT count(*) FROM body_days"), 1);
}

/// [B3] Two members may hold equal app ids: each gets their own and learns nothing.
#[tokio::test]
async fn inv_external_id_no_cross_owner() {
    let w = world();
    let ts = &w.ts;
    let mut n = 0;
    for (t, _) in TYPES.iter().filter(|(t, _)| !HISTORY.contains(t)) {
        let mut body = body_for(t, 1);
        body["external_id"] = json!(match *t {
            "body_day" => format!("client:day-{}", day(1)),
            "training_profile" => "client:me".into(),
            _ => "client:same-id".to_string(),
        });
        let mine = ts.post(&format!("{API}/{}", plural(t)), b(&w.owner), &body).await;
        let theirs = ts.post(&format!("{API}/{}", plural(t)), b(&w.member), &body).await;
        assert_eq!((mine.code(), theirs.code()), (201, 201), "[B3] {t}: {} {}", said(&mine), said(&theirs));
        assert_ne!(mine.json["id"], theirs.json["id"], "[B3] {t}");
        let again = ts.post(&format!("{API}/{}", plural(t)), b(&w.owner), &body).await;
        assert_eq!((again.code(), &again.json["id"]), (200, &mine.json["id"]), "{t}");
        n += 1;
    }
    assert_eq!(n, 30);
}

#[tokio::test]
async fn one_active_fast() {
    let w = world();
    let mut f = body_for("fast", 1);
    f["status"] = json!("ACTIVE");
    f["ended_utc"] = Value::Null;
    let a = id(&w.ts.create(b(&w.owner), "home", "fasts", f.clone()).await);
    assert_eq!(w.ts.post(&format!("{API}/fasts"), b(&w.owner), &f).await.code(), 409);
    // Someone else's is their own.
    w.ts.create(b(&w.member), "home", "fasts", f.clone()).await;
    assert_eq!(w.ts.patch(&url("home", "fast", &a), b(&w.owner), &json!({"expected_version": 1, "status": "COMPLETED"})).await.code(), 200);
    w.ts.create(b(&w.owner), "home", "fasts", f).await;
    let l = w.ts.get(&format!("{API}/fasts?status=ACTIVE"), b(&w.owner)).await.json;
    assert_eq!(l["fasts"].as_array().unwrap().len(), 1);
}

/// The old unified records can only be deleted (SCHEMA §1.5).
#[tokio::test]
async fn unified_is_history_only() {
    let w = world();
    let ts = &w.ts;
    for t in HISTORY {
        let i = make(ts, &w.owner, "home", t, body_for(t, 1)).await;
        assert_eq!(ts.post(&format!("{API}/{}", plural(t)), b(&w.owner), &body_for(t, 2)).await.code(), 405, "{t}");
        assert_eq!(ts.patch(&url("home", t, &i), b(&w.owner), &json!({"expected_version": 1})).await.code(), 405, "{t}");
        let d = ts.post(&format!("{API}/drafts"), b(&w.owner), &json!({"record_type": t, "content": body_for(t, 2)})).await;
        assert_eq!(d.code(), 400, "{t}: {}", said(&d));
        assert_eq!(ts.delete(&url("home", t, &i), b(&w.owner)).await.code(), 204, "{t}");
        assert_eq!(ts.post(&format!("{}/restore", url("home", t, &i)), b(&w.owner), &json!({})).await.code(), 200, "{t}");
    }
}

#[tokio::test]
async fn lists_filter_by_day_owner_and_reference() {
    let w = world();
    let ts = &w.ts;
    let days = |v: &Value, key: &str| v[key].as_array().unwrap_or_else(|| panic!("{v}")).iter().map(|r| r["date"].as_str().unwrap().to_string()).collect::<Vec<_>>();
    let mut n = 0;
    for t in erv::types::DATED {
        for d in 1..=5 {
            let mut body = body_for(t, 1);
            body["date"] = json!(format!("2024-02-0{d}"));
            make(ts, &w.owner, "home", t, body).await;
        }
        let key = plural(t).replace('-', "_");
        let l = ts.get(&format!("{API}/{}?from=2024-02-02&to=2024-02-04", plural(t)), b(&w.owner)).await.json;
        assert_eq!(days(&l, &key), ["2024-02-04", "2024-02-03", "2024-02-02"], "{t}");
        assert_eq!(ts.get(&format!("{API}/{}?from=yesterday", plural(t)), b(&w.owner)).await.code(), 400, "{t}");
        n += 1;
    }
    assert_eq!(n, 11);
    // Owner.
    let mine = ts.create(b(&w.owner), "home", "workouts", json!({"name": "Mine", "visibility": "household"})).await;
    let theirs = ts.create(b(&w.member), "home", "workouts", json!({"name": "Theirs", "visibility": "household"})).await;
    for (q, want) in [("me", vec![id(&mine)]), ("all", vec![id(&mine), id(&theirs)]), (w.member.id.as_str(), vec![id(&theirs)])] {
        let l = ts.get(&format!("{API}/workouts?owner={q}"), b(&w.owner)).await.json;
        assert_eq!(l["workouts"].as_array().unwrap().iter().map(id).collect::<Vec<_>>(), want, "{q}");
    }
    assert_eq!(ts.get(&format!("{API}/workouts?owner=nobody"), b(&w.owner)).await.code(), 400);
    // The exercise index follows edits and deletes (SCHEMA §2.3).
    let me = &w.owner;
    let count = |ex: &'static str| async move {
        let l = ts.get(&format!("{API}/weight-workouts?exercise_id={ex}"), b(me)).await.json;
        l["weight_workouts"].as_array().unwrap().len()
    };
    let before = count("star-row").await;
    let one = ts.create(b(&w.owner), "home", "weight-workouts", body_for("weight_workout", 9)).await;
    assert_eq!(count("star-row").await, before + 1);
    let mut hiit = body_for("weight_workout", 9);
    hiit["entries"] = json!([{"exerciseId": "comet-swing", "hiitBlock": {"intervals": 5, "workSeconds": 20, "restSeconds": 10}}, {"exerciseId": "comet-swing", "sets": []}]);
    hiit["expected_version"] = json!(1);
    assert_eq!(ts.patch(&url("home", "weight_workout", &id(&one)), b(&w.owner), &hiit).await.code(), 200);
    assert_eq!((count("star-row").await, count("comet-swing").await), (before, 1));
    ts.delete(&url("home", "weight_workout", &id(&one)), b(&w.owner)).await;
    assert_eq!(count("comet-swing").await, 0);
    // The rest of SCHEMA §3.1's filters.
    for (t, field, value, other) in [
        ("weight_workout", "run_id", json!("r9"), json!("r8")),
        ("weight_workout", "routine_id", json!("r9"), json!("r8")),
        ("cardio_session", "run_id", json!("r9"), json!("r8")),
        ("cardio_session", "routine_id", json!("r9"), json!("r8")),
        ("stretch_session", "run_id", json!("r9"), json!("r8")),
        ("stretch_session", "routine_id", json!("r9"), json!("r8")),
        ("heat_cold_session", "mode", json!("COLD_PLUNGE"), json!("SAUNA")),
        ("program_mark", "program_id", json!("p9"), json!("p8")),
        ("fast", "kind", json!("INTERMITTENT"), json!("EXTENDED")),
        ("fast", "status", json!("CANCELLED"), json!("COMPLETED")),
        ("standard_result", "standard_id", json!("s9"), json!("s8")),
        ("coach_review", "kind", json!("weekly"), json!("review")),
    ] {
        for v in [&value, &other] {
            let mut body = body_for(t, 60);
            body["week_start"] = if *v == json!("weekly") { json!("2026-01-05") } else { Value::Null };
            body[field] = v.clone();
            make(ts, &w.owner, "home", t, body).await;
        }
        let l = ts.get(&format!("{API}/{}?{field}={}", plural(t), value.as_str().unwrap()), b(&w.owner)).await.json;
        let rows = l[plural(t).replace('-', "_")].as_array().unwrap().clone();
        assert!(!rows.is_empty() && rows.iter().all(|r| r[field] == value), "{t}?{field}");
    }
}

/// Full recordings are files. A record that carries one inside it is refused (SCHEMA §2.4).
#[tokio::test]
async fn detail_never_inline() {
    let w = world();
    let ts = &w.ts;
    let mut n = 0;
    for t in ["workout_run", "weight_workout", "cardio_session"] {
        for (k, v) in [
            ("heart_rate", json!({"avgBpm": 100, "samples": [{"epochSeconds": T0, "bpm": 100}]})),
            ("gpsTrack", json!({"points": [{"lat": -30.5, "lon": -120.0, "epochSeconds": T0}]})),
            ("heartRate", json!({"samples": [{"epochSeconds": T0, "bpm": 100}]})),
        ] {
            let mut body = body_for(t, 1);
            body[k] = v.clone();
            let r = ts.post(&format!("{API}/{}", plural(t)), b(&w.owner), &body).await;
            assert_eq!(r.code(), 400, "{t}.{k}: {}", said(&r));
            let ok = make(ts, &w.owner, "home", t, body_for(t, 1)).await;
            let r = ts.patch(&url("home", t, &ok), b(&w.owner), &json!({"expected_version": 1, k: v})).await;
            assert_eq!(r.code(), 400, "{t}.{k}: {}", said(&r));
            n += 2;
        }
        // An empty list, as the phone's models write, is nothing.
        let mut body = body_for(t, 1);
        body["heart_rate"] = json!({"avgBpm": 100, "samples": []});
        make(ts, &w.owner, "home", t, body).await;
    }
    assert_eq!(n, 18);
}
