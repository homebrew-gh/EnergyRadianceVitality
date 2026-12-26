//! What a phone entry becomes, and back (SCHEMA §8.4, INVARIANTS H5).

mod common;

use common::*;
use erv::import::map::{rebuild, row};
use serde_json::Map;

/// A full entry of every type as the phone writes it, and the body it becomes. The web app's test
/// reads the same file (`entries.test.ts`).
fn cases() -> Vec<Value> {
    let p = concat!(env!("CARGO_MANIFEST_DIR"), "/../shared/test-cases/entries.json");
    serde_json::from_str::<Value>(&std::fs::read_to_string(p).unwrap()).unwrap()["cases"].as_array().unwrap().clone()
}

fn entries() -> Vec<(&'static str, Value)> {
    let name = |c: &Value| TYPES.iter().find(|t| c["type"] == t.0).expect("a known type").0;
    cases().iter().filter(|c| c["sample"] != true).map(|c| (name(c), c["entry"].clone())).collect()
}

/// The TypeScript table is held to these bodies too (H10).
#[test]
fn bodies_match_the_shared_file() {
    let app = erv::app();
    let all = cases();
    for c in &all {
        let rt = app.record(c["type"].as_str().unwrap()).unwrap();
        assert_eq!(Value::Object(row(rt, c["entry"].as_object().unwrap())), c["body"], "{}", c["type"]);
    }
    assert!(all.len() >= 34, "[B19] only {}", all.len());
}

/// The record's own fields, and everything it keeps beside them, as the server splits a body.
fn split(t: &str, body: Map<String, Value>) -> (Map<String, Value>, Map<String, Value>) {
    let app = erv::app();
    let rt = app.record(t).unwrap();
    body.into_iter().partition(|(k, _)| rt.field(k).is_some())
}

#[test]
fn every_type_comes_back_as_it_was() {
    let app = erv::app();
    let all = entries();
    let names = |it: Vec<&'static str>| it.into_iter().collect::<std::collections::BTreeSet<_>>();
    assert_eq!(names(all.iter().map(|e| e.0).collect()), names(TYPES.iter().map(|t| t.0).collect()), "one of each");
    for (t, mut entry) in all {
        // Unknown keys: a plain one, and ones whose names the record or the crate already uses.
        for k in ["futureKey", "version", "deleted", "visibility", "files", "share_detail", "owner_user_id"] {
            entry[k] = json!({"kept": [1, 2.5]});
        }
        let rt = app.record(t).unwrap();
        let entry = entry.as_object().unwrap().clone();
        let (fields, kept) = split(t, row(rt, &entry));
        let back = rebuild(rt, "x-1", &fields, &kept);
        for (k, v) in &entry {
            assert_eq!(back.get(k), Some(v), "{t}: {k}");
        }
        assert_eq!(back.len(), entry.len(), "{t}: {back:?}");
        assert!(!kept.contains_key("visibility") && !kept.contains_key("files") && !fields.contains_key("share_detail"), "{t}: a stray key took effect");
    }
}

/// The smallest entry the app would read becomes a record the server takes.
#[tokio::test(flavor = "multi_thread")]
async fn every_type_is_accepted_by_the_server() {
    let w = world();
    let app = erv::app();
    let mut took = 0;
    for (t, entry) in entries() {
        let mut body = row(app.record(t).unwrap(), entry.as_object().unwrap());
        body.insert("visibility".into(), json!("private"));
        let id = match t {
            "body_day" => "day-2024-05-01",
            "training_profile" => "me",
            "coach_review" => "week-2024-04-29",
            _ => "x-1",
        };
        if let Err(e) = import(&w.ts, &w.owner, "home", t, id, Value::Object(body)).await {
            panic!("{t}: {e}");
        }
        took += 1;
    }
    assert_eq!(took, 32);
}

#[test]
fn a_catalog_activity_and_missing_keys() {
    let app = erv::app();
    let r = |t: &str, v: Value| row(app.record(t).unwrap(), v.as_object().unwrap());
    let a = r("cardio_activity", json!({"id": "RUN", "displayName": "Running", "section": "steady"}));
    assert_eq!((&a["name"], &a["section"]), (&json!("Running"), &json!("steady")));
    let s = r("cardio_session", json!({"id": "a", "date": "2024-05-01", "activity": {"displayLabel": "Run"}, "durationMinutes": 1, "routineName": null}));
    assert_eq!((&s["modality"], &s["source"]), (&json!("OUTDOOR"), &json!("MANUAL")));
    assert!(!s.contains_key("routine_name"));
    // A time no calendar holds is kept as it was, not lost.
    let f = r("fast", json!({"id": "a", "startedAtEpochSeconds": i64::MAX}));
    assert_eq!(f["imported"]["startedAtEpochSeconds"], json!(i64::MAX));
}
