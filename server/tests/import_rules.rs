//! What the importer must get right (INVARIANTS H1 to H5), on made-up exports.

mod common;

use common::exports::*;
use common::importing::*;
use common::*;
use erv::import::Options;

const DAY: &str = "2024-05-01";

/// A bit of everything that has detail.
fn phone() -> PhoneExportBuilder {
    let mut p = PhoneExportBuilder::new();
    let (a, b) = (p.link("run-1", "i-1", 90), p.link("run-1", "i-2", 90));
    let mut e = lift("lift-1", 5);
    e["workoutLink"] = a;
    p.lift(DAY, e, 40);
    let mut e = cardio("run-a", 30);
    e["workoutLink"] = b;
    p.cardio(DAY, e, 70, 60);
    p.lift("2024-05-03", lift("lift-2", 8), 0);
    p.cardio("2024-05-04", cardio("run-b", 20), 0, 25);
    p.body(DAY, body(80.5, T), &[("ph-1", photo(1)), ("ph-2", photo(2))]);
    p.sauna(DAY, sauna("heat-1", 900, T));
    p.library(library("orbit", "Orbit Day", T));
    p.deleted_workout("old-one", T);
    p.setting("erv_prefs", "gym_membership", json!(true));
    p
}

#[tokio::test(flavor = "multi_thread")]
async fn import_counts_match_manifests() {
    let w = importer_world();
    let p = phone();
    let mut r = RelayExportBuilder::new();
    r.lift(DAY, T + 10, lift("lift-1", 5)).lift("2024-06-02", T + 10, lift("web-lift", 3));
    let rep = both(&w, &p, Some(&r)).await;
    // The builder's numbers, against the report's and against the database itself.
    for (name, (n, days)) in &p.counts {
        if name.ends_with("_markers") || ["body_photos", "body_weights"].contains(name) {
            continue;
        }
        let t = &rep["types"][name];
        assert_eq!(t["in_export"], json!(n), "[H1] {name}");
        assert_eq!(t["outcomes"].as_object().unwrap().values().map(|v| v.as_u64().unwrap()).sum::<u64>(), *n, "[H1] {name}");
        if !days.is_empty() {
            assert_eq!((&t["first_day"], &t["last_day"]), (&json!(days.first()), &json!(days.last())), "[H1] {name}");
        }
    }
    let of = |role: &str| w.ts.sql(|c| c.query_row("SELECT count(*), COALESCE(sum(item_count), 0) FROM record_files WHERE role = ?1 AND record_type <> 'workout_run'", [role], |r| Ok((r.get::<_, u64>(0)?, r.get::<_, u64>(1)?))).unwrap());
    assert_eq!(of("gps"), p.gps, "[H1]");
    assert_eq!(of("heart_rate"), p.hr, "[H1]");
    assert_eq!(of("photo").0, 2, "[H1]");
    assert_eq!(rep["totals"]["gps"], json!({"in_export": 1, "points_in_export": 70, "stored": 1, "points_stored": 70, "in_entries_not_written": 0}));
    assert_eq!((p.copies, w.ts.count("SELECT sum(item_count) FROM record_files WHERE record_type = 'workout_run'")), ((2, 180), 90), "[H1] the shared recording once");
    assert_eq!(rep["totals"]["whole_workout_heart_rate"]["shared_recording"], 1);
    assert_eq!(w.ts.count("SELECT count(*) FROM weight_workouts"), 3);
    // The parts know their run, and it knows its times.
    let (run, part) = (get(&w, "workout_run", "run-1").await.unwrap(), get(&w, "cardio_session", "run-a").await.unwrap());
    assert_eq!((&part["run_id"], &part["run_item_id"]), (&json!("run-1"), &json!("i-2")));
    assert_eq!((&run["workout_name"], &run["date"], &run["workout_id"]), (&json!("Orbit Day"), &json!(DAY), &json!("orbit")));
    assert_eq!((&run["started_utc"], &run["finished_utc"]), (&json!("2024-05-01T12:00:00.000Z"), &json!("2024-05-01T13:00:00.000Z")));
    assert_eq!(run["visibility"], "private");
}

/// Each number of the manifest off by one, as if an entry, a point or a photo had been lost.
#[tokio::test(flavor = "multi_thread")]
async fn import_catches_planted_errors() {
    let w = importer_world();
    let p = phone();
    let skip = ["import_runs"];
    let before = (dump(&w.ts, &skip), tree(&w.ts, "files"), tree(&w.ts, "staging"));
    let more = |v: &mut Value| *v = json!(v.as_u64().unwrap() + 1);
    let mut n = 0;
    let mut paths: Vec<Vec<&str>> = vec![
        vec!["gps", "tracks"], vec!["gps", "points"], vec!["heart_rate", "records_with_samples"], vec!["heart_rate", "samples"],
        vec!["heart_rate", "whole_workout_copies"], vec!["heart_rate", "whole_workout_samples"],
    ];
    paths.extend(p.counts.keys().map(|k| vec!["counts", k, "count"]));
    for path in &paths {
        let z = p.zip_with(|m| more(path.iter().fold(m, |m, k| &mut m[*k])));
        let rep = go(&w, &files(&z, None), Options::default()).await.unwrap();
        assert_eq!((&rep["status"], &rep["why"]), (&json!("refused"), &json!("counts")), "[H1] {path:?}");
        assert_eq!(rep["counts_off"].as_array().unwrap().len(), 1, "[H1] {path:?}: {}", rep["counts_off"]);
        n += 1;
    }
    type Edit = (&'static str, fn(&mut Value));
    let edits: [Edit; 5] = [
        ("a day too early", |m| m["counts"]["weight_workouts"]["first_day"] = json!("2024-04-30")),
        ("a day too late", |m| m["counts"]["cardio_sessions"]["last_day"] = json!("2024-05-09")),
        ("a photo in a log that isn't", |m| m["photos"]["items"][0]["photo_id"] = json!("other")),
        ("a type nobody read", |m| m["counts"]["goals"] = json!({"count": 1})),
        ("one photo fewer in the logs", |m| m["photos"]["items"][0]["in_a_log"] = json!(false)),
    ];
    for (what, edit) in edits {
        let rep = go(&w, &files(&p.zip_with(edit), None), Options::default()).await.unwrap();
        assert_eq!(rep["why"], "counts", "[H1] {what}");
        n += 1;
    }
    assert_eq!((dump(&w.ts, &skip), tree(&w.ts, "files"), tree(&w.ts, "staging")), before, "[H1] a refused import left something");
    // Entries changed inside the file, with the manifest's hashes made to fit.
    let edits: [(&str, &str, &str); 4] = [
        ("a point", "erv_cardio/cardio_state", r#""altitudeMeters":"#),
        ("a sample", "erv_weight_training/weight_training_state", r#","bpm":"#),
        ("a set", "erv_weight_training/weight_training_state", r#""sets":["#),
        ("a day", "erv_weight_training/weight_training_state", r#"{"date":"2024-05-03""#),
    ];
    for (what, file, at) in edits {
        let mut parts = p.parts(|_| {});
        let (name, bytes) = parts.iter_mut().find(|(n, _)| *n == format!("stores/{file}.json")).unwrap();
        let text = String::from_utf8(bytes.clone()).unwrap();
        assert!(text.contains(at), "{what}: {at} isn't there");
        let changed = match what {
            "a point" => { let a = text.find("{\"lat\"").unwrap(); let b = a + text[a..].find("},").unwrap() + 2; format!("{}{}", &text[..a], &text[b..]) }
            "a sample" => { let a = text.find("{\"epochSeconds\"").unwrap(); let b = a + text[a..].find("},").unwrap() + 2; format!("{}{}", &text[..a], &text[b..]) }
            "a set" => text.replacen(r#""sets":["#, r#""sets":[7,"#, 1).replacen("7,", "", 1).replacen(r#","weightKg":61.23496995"#, "", 1),
            _ => text.replacen("2024-05-03", "2024-05-05", 1),
        };
        assert_ne!(changed, text);
        (*bytes, _) = (changed.into_bytes(), ());
        let (name, fixed) = (name.clone(), (bytes.len(), sha(bytes)));
        let m = parts.last_mut().unwrap();
        let mut v: Value = serde_json::from_slice(&m.1).unwrap();
        // A lost set is only visible in the entry's own hash.
        if what != "a set" {
            for e in v["entries"].as_array_mut().unwrap().iter_mut().filter(|e| e["path"] == json!(name)) {
                (e["bytes"], e["sha256"]) = (json!(fixed.0), json!(fixed.1));
            }
        }
        m.1 = v.to_string().into_bytes();
        let got = go(&w, &files(&pack(common::zips::How::Deflate, &parts), None), Options::default()).await;
        match got {
            Ok(rep) => assert_eq!(rep["why"], "counts", "[H1] {what}"),
            Err(e) => assert!(what == "a set", "[H1] {what}: {e}"),
        }
        n += 1;
    }
    assert_eq!((dump(&w.ts, &skip), tree(&w.ts, "files"), tree(&w.ts, "staging")), before, "[H1] a refused import left something");
    println!("[H1] {n} planted errors, all caught");
    both(&w, &p, None).await;
}

/// The check itself, inside the write: a database that holds one point more than the export.
#[cfg(feature = "drills")]
#[tokio::test(flavor = "multi_thread")]
async fn import_rolls_back_when_counts_differ() {
    // Another process-wide switch would disturb the tests beside this one, so it runs on its own.
    if std::env::var("ALONE").is_err() {
        let me = std::env::current_exe().unwrap();
        let ok = std::process::Command::new(me).args(["--exact", "import_rolls_back_when_counts_differ"]).env("ALONE", "1").status().unwrap();
        assert!(ok.success());
        return;
    }
    let w = importer_world();
    let before = (dump(&w.ts, &["import_runs"]), tree(&w.ts, "files"));
    erv::import::MISCOUNT.store(true, std::sync::atomic::Ordering::SeqCst);
    let rep = go(&w, &files(&phone().zip(), None), Options::default()).await.unwrap();
    assert_eq!((&rep["status"], &rep["why"]), (&json!("refused"), &json!("counts")), "[H1]");
    assert_eq!((dump(&w.ts, &["import_runs"]), tree(&w.ts, "files")), before, "[H1]");
    assert_eq!(w.ts.count("SELECT count(*) FROM import_runs WHERE status = 'refused'"), 1);
}

#[tokio::test(flavor = "multi_thread")]
async fn phone_detail_always_wins() {
    // The relay copy newer or older, and the same or not.
    for (at, reps) in [(T - 9000, 5), (T + 90_000, 5), (T - 9000, 9), (T + 90_000, 9)] {
        let w = importer_world();
        let p = phone();
        let mut r = RelayExportBuilder::new();
        r.lift(DAY, at, lift("lift-1", reps));
        let mut c = cardio("run-a", 30 + reps);
        c["gpsTrack"] = json!({"points": []});
        c["heartRate"] = json!({"avgBpm": 1, "samples": []});
        r.cardio(DAY, at, c);
        r.record("body_tracker/day", &format!("erv/body_tracker/{DAY}"), at, with_date(body(79.0, at)));
        let rep = both(&w, &p, Some(&r)).await;
        let run = get(&w, "cardio_session", "run-a").await.unwrap();
        let roles: Vec<(&str, i64)> = run["files"].as_array().unwrap().iter().map(|f| (f["role"].as_str().unwrap(), f["item_count"].as_i64().unwrap())).collect();
        assert!(roles.contains(&("gps", 70)) && roles.contains(&("heart_rate", 60)), "[H2] {roles:?}");
        assert_eq!((&run["duration_minutes"], &run["heart_rate"]["avgBpm"]), (&json!(30), &json!(120)), "[H2] sessions don't say when they changed, so the phone's is used");
        let day = get(&w, "body_day", &format!("day-{DAY}")).await.unwrap();
        // A body day does: the newer weight, and still the phone's photos.
        assert_eq!(day["weight_kg"], json!(if at > T { 79.0 } else { 80.5 }), "[H2] {rep:#}");
        assert_eq!(w.ts.count("SELECT count(*) FROM record_files WHERE role = 'photo'"), 2, "[H2]");
    }
    // The relay export alone is no import.
    let w = importer_world();
    let r = RelayExportBuilder::new().zip();
    assert!(go(&w, &files(&r, Some(&r)), Options::default()).await.is_err(), "[H2]");
}

fn with_date(mut v: Value) -> Value {
    v["date"] = json!(DAY);
    v
}

#[tokio::test(flavor = "multi_thread")]
async fn reduction_is_not_a_difference() {
    let w = importer_world();
    let mut r = RelayExportBuilder::new();
    let mut l = lift("lift-1", 5);
    l["heartRate"] = json!({"avgBpm": 120, "maxBpm": 150, "samples": [], "load": {"sampleCount": 40}});
    l["routineId"] = Value::Null;
    r.lift(DAY, T + 9999, l);
    let mut c = cardio("run-a", 30);
    c["gpsTrack"] = Value::Null;
    c["durationMinutes"] = json!(30.0);
    c["splits"] = json!([]);
    r.cardio(DAY, T + 9999, c);
    // Saved again with nothing changed but the time.
    r.library(T + 9999, "listed", true, library("orbit", "Orbit Day", T + 9999));
    let rep = both(&w, &phone(), Some(&r)).await;
    assert_eq!(rep["lists"]["differences"], json!([]), "[H2]");
    assert_eq!(rep["relay_types"]["weight_workouts"]["outcomes"], json!({"same_in_both": 1}));
}

#[tokio::test(flavor = "multi_thread")]
async fn real_differences_are_listed() {
    let w = importer_world();
    let mut r = RelayExportBuilder::new();
    r.lift(DAY, T + 9999, lift("lift-1", 6));
    r.library(T + 50, "listed", true, library("orbit", "Orbit Day, Longer", T + 50));
    let rep = both(&w, &phone(), Some(&r)).await;
    let d = rep["lists"]["differences"].as_array().unwrap();
    assert_eq!(d.len(), 2, "[H2] {d:?}");
    assert!(d.contains(&json!({"source": "relay", "place": "weight_workouts 1", "why": "entries"})), "{d:?}");
    assert!(d.contains(&json!({"source": "phone", "place": "workout_library 1", "why": "name, lastModifiedEpochSeconds"})), "{d:?}");
    assert_eq!(get(&w, "workout", "orbit").await.unwrap()["name"], "Orbit Day, Longer", "[H2] the one changed last");
    // Both copies can be seen side by side, and only by their owner.
    let q = format!("{API}/import/items?outcome=other_copy_used");
    let items = w.ts.get(&q, b(&w.owner)).await.json["items"].clone();
    let of = |t: &str| items.as_array().unwrap().iter().find(|i| i["record_type"] == t).unwrap().clone();
    assert_eq!(of("weight_workout")["other"]["entry"]["entries"][0]["sets"][0]["reps"], 6, "[H2]");
    assert_eq!(of("workout")["other"]["entry"]["name"], "Orbit Day");
    assert_eq!(of("workout")["record_id"], get(&w, "workout", "orbit").await.unwrap()["id"]);
    assert_eq!(w.ts.get(&q, b(&w.member)).await.json["items"], json!([]));
    // A copy with parts missing never wins, however new.
    let w = importer_world();
    let mut r = RelayExportBuilder::new();
    r.library(T + 50, "listed", false, library("orbit", "Half of it", T + 50));
    both(&w, &phone(), Some(&r)).await;
    assert_eq!(get(&w, "workout", "orbit").await.unwrap()["name"], "Orbit Day", "[H2]");
}

#[tokio::test(flavor = "multi_thread")]
async fn edit_cannot_drop_files() {
    let w = importer_world();
    both(&w, &phone(), None).await;
    let run = get(&w, "cardio_session", "run-a").await.unwrap();
    let r = w.ts.patch(&url("home", "cardio_session", &id(&run)), b(&w.owner), &json!({"expected_version": 1, "duration_minutes": 31})).await;
    assert_eq!(r.code(), 200, "{}", said(&r));
    assert_eq!(get(&w, "cardio_session", "run-a").await.unwrap()["files"], run["files"], "[H2]");
}

#[tokio::test(flavor = "multi_thread")]
async fn deleted_never_returns() {
    let w = importer_world();
    let mut p = phone();
    p.library(library("gone", "Gone", T));
    p.deleted_workout("gone", T + 5);
    p.raw.insert(("erv_fasting", "history_json_v1"), json!([{"id": "f-1", "status": "COMPLETED", "startedAtEpochSeconds": T}]).to_string());
    p.raw.insert(("erv_fasting", "deleted_sessions_json_v1"), json!({"f-1": T + 9, "f-2": T}).to_string());
    p.counts.insert("fasts", (1, [DAY.to_string()].into()));
    p.counts.insert("fast_delete_markers", (2, Default::default()));
    let mut r = RelayExportBuilder::new();
    r.library(T, "listed", true, library("gone", "Gone", T)).library(T, "deleted", true, library("gone-2", "Gone Too", T)).deleted_workout("gone-2", T + 1);
    r.library(T, "listed", true, library("old-one", "Deleted On The Phone", T - 5));
    r.lift("2024-06-05", T, lift("struck", 5)).deleted(T + 3);
    r.emptied("weight/day", "erv/weight/2024-06-06/session/emptied", T);
    r.record("fasting/day", "erv/fasting/2024-05-01", T, json!({"date": DAY, "sessions": [{"id": "f-2", "status": "COMPLETED", "startedAtEpochSeconds": T - 3600, "lastModifiedEpochSeconds": T - 1}]}));
    // A signed deletion speaks for the relay's copy, never for a workout the phone still has.
    r.lift("2024-05-03", T, lift("lift-2", 8)).deleted(T + 3);
    let rep = both(&w, &p, Some(&r)).await;
    let gone = [("workout", "gone"), ("workout", "gone-2"), ("workout", "old-one"), ("weight_workout", "struck"), ("fast", "f-1"), ("fast", "f-2")];
    for (t, id) in gone {
        assert!(get(&w, t, id).await.is_none(), "[H3] {id}");
        assert_eq!(w.ts.count(&format!("SELECT count(*) FROM deleted_app_ids WHERE record_type = '{t}' AND app_id = '{id}'")), 1, "[H3] {id}");
        let m = w.ts.post(&format!("{API}/sync/match"), b(&w.owner), &json!({"type": t, "app_ids": [id]})).await;
        assert_eq!(m.json["matches"][0]["state"], "deleted", "[H3] {id}: {}", m.json);
    }
    assert!(get(&w, "weight_workout", "lift-2").await.is_some(), "[H3]");
    assert_eq!(listed(&rep, "deleted"), 8, "[H3] {:#}", rep["lists"]["deleted"]);
    // Their content is kept.
    assert!(w.ts.count("SELECT count(*) FROM import_items WHERE outcome = 'deleted' AND kept_json LIKE '%Gone%'") >= 2);
    // A later export without the markers doesn't bring them back, and nor does the other order.
    let mut again = phone();
    again.library(library("gone", "Gone", T));
    let mut r2 = RelayExportBuilder::new();
    r2.lift("2024-06-05", T, lift("struck", 5)).library(T, "listed", true, library("gone-2", "Gone Too", T));
    both(&w, &again, Some(&r2)).await;
    for (t, id) in gone {
        assert!(get(&w, t, id).await.is_none(), "[H3] {id} came back");
    }
    // What Sam deletes here stays deleted too.
    let lift = get(&w, "weight_workout", "lift-1").await.unwrap();
    assert_eq!(w.ts.delete(&url("home", "weight_workout", &id(&lift)), b(&w.owner)).await.code(), 204);
    both(&w, &phone(), None).await;
    let mut changed = phone();
    changed.setting("erv_prefs", "heart_rate_max_bpm_v1", json!(188));
    both(&w, &changed, None).await;
    assert!(get(&w, "weight_workout", "lift-1").await.is_none(), "[H3]");
}

#[tokio::test(flavor = "multi_thread")]
async fn edited_after_delete_is_kept() {
    let w = importer_world();
    let mut p = phone();
    p.library(library("back", "Back Again", T + 10)).deleted_workout("back", T + 5);
    both(&w, &p, None).await;
    assert!(get(&w, "workout", "back").await.is_some(), "[H3]");
    // The same in a later export: deleted in the first, edited since.
    let w = importer_world();
    let mut p = phone();
    p.library(library("back", "Back", T)).deleted_workout("back", T + 5);
    both(&w, &p, None).await;
    assert!(get(&w, "workout", "back").await.is_none());
    let mut p = phone();
    p.library(library("back", "Back Again", T + 10)).deleted_workout("back", T + 5);
    both(&w, &p, None).await;
    assert!(get(&w, "workout", "back").await.is_some(), "[H3]");
}

#[tokio::test(flavor = "multi_thread")]
async fn relay_only_is_written_and_listed() {
    let w = importer_world();
    let mut r = RelayExportBuilder::new();
    r.lift("2024-06-02", T, lift("web-1", 3)).sauna("2024-06-03", T, sauna("web-2", 60, T));
    let rep = both(&w, &phone(), Some(&r)).await;
    let l = rep["lists"]["only_on_the_relays"].as_array().unwrap();
    assert_eq!(l.len(), 2, "[H3] {l:?}");
    let web = get(&w, "weight_workout", "web-1").await.unwrap();
    assert_eq!((&web["date"], &web["created_by"], &web["visibility"], &web["version"]), (&json!("2024-06-02"), &json!("importer:erv"), &json!("private"), &json!(1)), "[H3]");
    assert!(get(&w, "heat_cold_session", "web-2").await.is_some());
    // Sam deletes one. No later run brings it back.
    assert_eq!(w.ts.delete(&url("home", "weight_workout", &id(&web)), b(&w.owner)).await.code(), 204);
    both(&w, &phone(), Some(&r)).await;
    r.lift("2024-06-04", T, lift("web-3", 3));
    both(&w, &phone(), Some(&r)).await;
    assert!(get(&w, "weight_workout", "web-1").await.is_none(), "[H3]");
    assert!(get(&w, "weight_workout", "web-3").await.is_some());
}

#[tokio::test(flavor = "multi_thread")]
async fn leftover_is_held_back() {
    let w = importer_world();
    let mut r = RelayExportBuilder::new();
    r.library(T, "leftover", true, library("left", "Left Over", T)).library(T, "listed", true, library("kept", "Kept", T));
    let rep = both(&w, &phone(), Some(&r)).await;
    assert!(get(&w, "workout", "left").await.is_none(), "[H3]");
    assert_eq!(rep["lists"]["held_back"], json!([{"source": "relay", "place": "workout_library 1", "why": "leftover"}]), "[H3]");
    let q = format!("{API}/import/items?outcome=held_back");
    let item = w.ts.get(&q, b(&w.owner)).await.json["items"][0].clone();
    assert_eq!((&item["app_id"], &item["kept"]["entry"]["name"]), (&json!("left"), &json!("Left Over")));
    // Only its owner can accept it, once.
    let say = json!({"record_type": "workout", "app_id": "left"});
    let p = format!("{API}/import/items/accept");
    assert_eq!(w.ts.post(&p, b(&w.member), &say).await.code(), 404);
    assert_eq!(w.ts.post(&p, b(&w.owner), &say).await.json, json!({"accepted": 1}));
    assert_eq!(get(&w, "workout", "left").await.unwrap()["name"], "Left Over", "[H3]");
    assert_eq!(w.ts.post(&p, b(&w.owner), &say).await.code(), 404);
    let before = dump(&w.ts, &["import_runs", "auth_tokens"]);
    both(&w, &phone(), Some(&r)).await;
    assert_eq!(dump(&w.ts, &["import_runs", "auth_tokens"]), before, "[H4]");
}

fn busy_relay() -> RelayExportBuilder {
    let mut r = RelayExportBuilder::new();
    r.lift(DAY, T, lift("lift-1", 6)).lift("2024-06-02", T, lift("web-1", 3)).library(T, "leftover", true, library("left", "Left Over", T));
    r.library(T + 50, "listed", true, library("orbit", "Orbit Day, Longer", T + 50));
    r.lift("2024-06-05", T, lift("struck", 5)).deleted(T + 3);
    r.record("brand-new", "erv/brand-new", T, json!({"what": "nobody knows"}));
    r.storage.insert("erv-workout-drafts:npub1x".into(), json!(json!({"d-1": {"id": "d-1", "name": "Draft", "savedAtMs": T * 1000, "segments": []}}).to_string()));
    r
}

#[tokio::test(flavor = "multi_thread")]
async fn import_twice_changes_nothing() {
    let w = importer_world();
    let (p, r) = (phone(), busy_relay());
    let first = both(&w, &p, Some(&r)).await;
    // Edited and deleted in between.
    let (a, d) = (get(&w, "weight_workout", "lift-2").await.unwrap(), get(&w, "body_day", &format!("day-{DAY}")).await.unwrap());
    assert_eq!(w.ts.patch(&url("home", "weight_workout", &id(&a)), b(&w.owner), &json!({"expected_version": 1, "duration_seconds": 5})).await.code(), 200);
    assert_eq!(w.ts.delete(&url("home", "body_day", &id(&d)), b(&w.owner)).await.code(), 204);
    w.ts.sql(|c| c.execute("UPDATE user_preferences SET prefs_json = json_set(prefs_json, '$.gym_membership', json('false'))", []).unwrap());
    let state = |w: &World| (dump(&w.ts, &["import_runs", "auth_tokens"]), tree(&w.ts, "files"), tree(&w.ts, "staging"));
    let before = state(&w);
    for _ in 0..2 {
        let rep = both(&w, &p, Some(&r)).await;
        assert_eq!(state(&w), before, "[H4]");
        assert!(rep["rows"].as_object().unwrap().values().all(|n| n == 0), "[H4] {}", rep["rows"]);
        assert_eq!(rep["lists"]["changed_since_import"], json!([]));
        assert_eq!(rep["lists"]["held_back"], first["lists"]["held_back"]);
    }
    // One file, then both, is the same as both at once.
    let w = importer_world();
    both(&w, &p, None).await;
    both(&w, &p, Some(&r)).await;
    assert_eq!(get(&w, "workout", "orbit").await.unwrap()["name"], "Orbit Day", "an import never overwrites");
    let before = state(&w);
    both(&w, &p, Some(&r)).await;
    assert_eq!(state(&w), before, "[H4]");
}

#[tokio::test(flavor = "multi_thread")]
async fn newer_export_overwrites_nothing() {
    let w = importer_world();
    both(&w, &phone(), Some(&busy_relay())).await;
    let old = get(&w, "weight_workout", "lift-2").await.unwrap();
    let mut p = PhoneExportBuilder::new();
    p.lift("2024-05-03", lift("lift-2", 80), 12).lift("2024-05-09", lift("lift-3", 1), 11);
    // It has now fetched what was only on the relays, and recorded a route for it.
    p.lift("2024-06-02", lift("web-1", 3), 9);
    let rep = both(&w, &p, None).await;
    assert_eq!(get(&w, "weight_workout", "lift-2").await.unwrap(), old, "[H4]");
    assert_eq!(rep["rows"]["weight_workout"], 1, "[H4]");
    assert_eq!(listed(&rep, "changed_since_import"), 2, "[H4] {}", rep["lists"]);
    assert_eq!(rep["totals"]["heart_rate"], json!({"in_export": 3, "points_in_export": 32, "stored": 1, "points_stored": 11, "in_entries_not_written": 2}));
    // It says so every time, until the phone sends them itself.
    assert_eq!(listed(&both(&w, &p, None).await, "changed_since_import"), 2);
}

#[tokio::test(flavor = "multi_thread")]
async fn phone_finds_its_imported_records() {
    let w = importer_world();
    let p = phone();
    both(&w, &p, None).await;
    let day = format!("day-{DAY}");
    for (t, ids) in [("weight_workout", vec!["lift-1", "lift-2"]), ("cardio_session", vec!["run-a", "run-b"]), ("body_day", vec![day.as_str()]), ("heat_cold_session", vec!["heat-1"]), ("workout", vec!["orbit"]), ("workout_run", vec!["run-1"])] {
        let r = w.ts.post(&format!("{API}/sync/match"), b(&w.owner), &json!({"type": t, "app_ids": ids})).await;
        for m in r.json["matches"].as_array().unwrap() {
            assert_eq!((&m["state"], &m["edited"]), (&json!("here"), &json!(false)), "[H4] {t} {m}");
        }
        assert_eq!(r.json["matches"].as_array().unwrap().len(), ids.len());
    }
    // And the server says it holds the detail.
    let run = get(&w, "cardio_session", "run-a").await.unwrap();
    let held: Vec<Value> = run["files"].as_array().unwrap().iter().map(|f| json!({"record_id": run["id"], "content_sha256": f["content_sha256"]})).collect();
    let r = w.ts.post(&format!("{API}/sync/held"), b(&w.owner), &json!({"files": held})).await;
    assert!(r.json["files"].as_array().unwrap().iter().all(|f| f["held"] == true), "[H4] {}", r.json);
}

#[tokio::test(flavor = "multi_thread")]
async fn unreadable_is_kept() {
    let w = importer_world();
    let mut p = phone();
    let huge = format!("{{broken {}", "z".repeat(1_100_000));
    p.unreadable.push(("erv_stretching", "__unreadable_1", "{\"logs\": [oh no".into()));
    p.unreadable.push(("erv_stretching", "__unreadable_2", huge.clone()));
    let mut r = RelayExportBuilder::new();
    r.record("brand-new", "erv/brand-new", T, json!({"what": "nobody knows", "n": 1.5}));
    let rep = both(&w, &p, Some(&r)).await;
    assert_eq!((listed(&rep, "unreadable"), listed(&rep, "unknown_types")), (2, 1), "[H5]");
    let items = |o: &str| { let q = format!("{API}/import/items?outcome={o}"); let w = &w; async move { w.ts.get(&q, b(&w.owner)).await.json["items"].clone() } };
    let kept = items("unreadable_kept").await;
    assert_eq!(kept[0]["kept"], json!("{\"logs\": [oh no"), "[H5]");
    // A large one is a file, which stays through every clean-up and can be fetched by its owner alone.
    let sha = kept[1]["kept_sha256"].as_str().unwrap();
    assert_eq!(sha, common::sha(huge.as_bytes()));
    erv::import::cleanup(&w.ts.state);
    let q = format!("{API}/import/items/file?sha256={sha}");
    let got = w.ts.get(&q, b(&w.owner)).await;
    assert_eq!((got.code(), got.body.len()), (200, huge.len()), "[H5]");
    assert_eq!(w.ts.get(&q, b(&w.member)).await.code(), 404);
    assert_eq!(items("refused_unknown_type").await[0]["kept"], json!({"what": "nobody knows", "n": 1.5}), "[H5]");
}

/// Something a rule here refuses is held back with its content, and the rest goes in.
#[tokio::test(flavor = "multi_thread")]
async fn one_bad_entry_stops_nothing() {
    let w = importer_world();
    let mut p = phone();
    p.library(library("long", &"x".repeat(5000), T));
    p.lift("not a day", lift("when", 1), 7);
    // The same picture added twice to a day.
    p.body("2024-05-02", body(81.0, T), &[("ph-a", photo(9)), ("ph-b", photo(9))]);
    let rep = both(&w, &p, None).await;
    assert_eq!(listed(&rep, "held_back"), 2, "{:#}", rep["lists"]["held_back"]);
    assert_eq!(rep["totals"]["heart_rate"]["in_entries_not_written"], 1);
    assert!(get(&w, "body_day", "day-2024-05-02").await.is_some());
    assert!(get(&w, "weight_workout", "lift-1").await.is_some());
    let kept = w.ts.get(&format!("{API}/import/items?outcome=held_back"), b(&w.owner)).await.json["items"].clone();
    assert!(kept.as_array().unwrap().iter().any(|i| i["kept"]["entry"]["id"] == "when"), "{kept}");
}

/// The app keeps the newest weekly review twice: as the latest one, and in its list of weeks.
#[tokio::test(flavor = "multi_thread")]
async fn a_review_kept_twice_is_one_review() {
    let review = |at: i64, headline: &str| json!({"ervCoachReviewVersion": 1, "generatedAtEpochSeconds": at, "kind": "weekly", "weekStart": "2024-04-29", "review": {"headline": headline}});
    let of = |latest: Value, week: Value| {
        let mut p = phone();
        p.raw.insert(("erv_prefs", "coach_review_json_v1"), latest.to_string());
        p.raw.insert(("erv_prefs", "coach_weekly_archive_json_v1"), json!({"updates": [week]}).to_string());
        p.counts.entry("coach_review_latest").or_default().0 = 1;
        p.counts.entry("coach_weekly_reviews").or_default().0 = 1;
        p
    };
    let w = importer_world();
    let p = of(review(T, "Up"), review(T, "Up"));
    for (n, again) in ["written", "already_present"].into_iter().enumerate() {
        let rep = both(&w, &p, None).await;
        assert_eq!(listed(&rep, "held_back"), 0, "{:#}", rep["lists"]["held_back"]);
        assert_eq!(rep["types"]["coach_review_latest"]["outcomes"], json!({again: 1}), "run {n}");
        assert_eq!(rep["types"]["coach_weekly_reviews"]["outcomes"], json!({"same_in_both": 1}), "run {n}");
    }
    // Two that differ: one is written, the other is kept with a reason a person can read.
    let w = importer_world();
    let rep = both(&w, &of(review(T + 9, "Newer"), review(T, "Older")), None).await;
    assert_eq!(rep["lists"]["held_back"], json!([{"source": "phone", "place": "coach_weekly_reviews 1", "why": "another entry has the same id"}]));
    assert_eq!(get(&w, "coach_review", "week-2024-04-29").await.unwrap()["review"]["headline"], "Newer");
}

/// The phone leaves out a value that is the app's default; the relay copy spells it out.
#[tokio::test(flavor = "multi_thread")]
async fn a_default_spelled_out_is_not_a_difference() {
    let w = importer_world();
    let mut p = phone();
    let gear = |id: &str| json!({"id": id, "name": "Moon Bands"});
    p.raw.insert(("erv_prefs", "owned_equipment_json_v1"), json!([gear("g-1"), gear("g-2")]).to_string());
    p.counts.entry("equipment").or_default().0 = 2;
    let mut r = RelayExportBuilder::new();
    let (mut same, mut other) = (gear("g-1"), gear("g-2"));
    same["catalogKind"] = json!("MANUAL");
    other["catalogKind"] = json!("BARBELL");
    r.record("equipment", "erv/equipment", T, json!({"equipment": [same, other]}));
    let rep = both(&w, &p, Some(&r)).await;
    assert_eq!(rep["lists"]["differences"], json!([{"source": "relay", "place": "equipment 2", "why": "catalogKind"}]), "[H2]");
}
