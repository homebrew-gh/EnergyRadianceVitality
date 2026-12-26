//! The importer on the two files the real exporters made from made-up data (SCHEMA §8).
//! `SHOW=1 cargo test --test import_golden -- --nocapture` prints the report.

mod common;

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};

use common::importing::*;
use common::*;
use erv::import::phone::{detail_path, read, Phone};
use erv::import::{map, relay, Options};

fn golden() -> Files {
    let at = |n: &str| -> PathBuf { Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/golden").join(n) };
    Files { dir: tempfile::tempdir().unwrap(), phone: at("phone.zip"), relay: Some(at("relay.zip")) }
}

async fn imported() -> (World, Files, Value) {
    let w = importer_world();
    let f = golden();
    let rep = go(&w, &f, Options::default()).await.unwrap();
    if std::env::var("SHOW").is_ok() {
        println!("{}", erv::import::summary::text(&rep));
    }
    assert_eq!(rep["status"], "ok", "{rep:#}");
    (w, f, rep)
}

/// The outcome of every entry, by source and then type and app id.
fn outcomes(w: &World) -> HashMap<(String, String, String), String> {
    w.ts.sql(|c| {
        let mut st = c.prepare("SELECT source, record_type, app_id, outcome FROM import_items").unwrap();
        st.query_map([], |r| Ok(((r.get(0)?, r.get(1)?, r.get(2)?), r.get(3)?))).unwrap().map(Result::unwrap).collect()
    })
}

#[tokio::test(flavor = "multi_thread")]
async fn every_entry_has_an_outcome() {
    let (w, f, rep) = imported().await;
    let d = tempfile::tempdir().unwrap();
    let (p, r) = (read(&f.phone, d.path()).unwrap(), relay::read(f.relay.as_ref().unwrap(), d.path()).unwrap());
    let all = outcomes(&w);
    let known = ["written", "same_in_both", "other_copy_used", "deleted", "held_back", "in_catalog", "in_progress", "unreadable_kept", "dropped", "refused_unknown_type"];
    let mut n = 0;
    for (source, x) in [("phone", &p), ("relay", &r.from)] {
        for i in &x.items {
            let o = all.get(&(source.into(), i.rtype.into(), i.app_id.clone())).unwrap_or_else(|| panic!("[H5] {source} {} {}", i.rtype, i.app_id));
            assert!(known.contains(&o.as_str()), "{o}");
            // Written, or something in the other file was.
            let row = get(&w, i.rtype, &i.app_id).await.is_some();
            assert_eq!(row, matches!(o.as_str(), "written" | "same_in_both" | "other_copy_used"), "[H5] {source} {} {} is {o}", i.rtype, i.app_id);
            n += 1;
        }
        for k in &x.kept {
            assert!(all.contains_key(&(source.into(), String::new(), k.place.clone())), "[H5] {}", k.place);
            n += 1;
        }
    }
    assert!(n > 90, "[B19] only {n}");
    let drafts = w.ts.count("SELECT count(*) FROM drafts WHERE drafted_by = 'importer:erv'");
    assert_eq!((drafts, listed(&rep, "only_on_the_relays"), listed(&rep, "unknown_types")), (2, 2, 1));
    // Every type of the export is in the report, with its count.
    for (name, c) in p.manifest["counts"].as_object().unwrap() {
        let skip = ["saved_sensors", "blossom_files_listed", "body_photos", "body_weights"].contains(&name.as_str()) || name.ends_with("_markers");
        if c["count"] != 0 && !skip {
            assert_eq!(rep["types"][name]["in_export"], c["count"], "[H5] {name}");
        }
    }
    // And running it again changes nothing.
    let before = (dump(&w.ts, &["import_runs"]), tree(&w.ts, "files"));
    go(&w, &f, Options::default()).await.unwrap();
    assert_eq!((dump(&w.ts, &["import_runs"]), tree(&w.ts, "files")), before, "[H4]");
}

fn no_nulls(v: &Value) -> Value {
    match v {
        Value::Object(o) => Value::Object(o.iter().filter(|(_, v)| !v.is_null()).map(|(k, v)| (k.clone(), no_nulls(v))).collect()),
        Value::Array(a) => a.iter().map(no_nulls).collect(),
        Value::Number(n) => json!(n.as_f64()),
        v => v.clone(),
    }
}

/// Every phone entry, put together again from its row, what it kept and its files, is the entry the
/// phone exported.
#[tokio::test(flavor = "multi_thread")]
async fn import_round_trips() {
    let w = importer_world();
    let f = golden();
    go(&w, &Files { dir: f.dir, phone: f.phone.clone(), relay: None }, Options::default()).await.unwrap();
    let d = tempfile::tempdir().unwrap();
    let p: Phone = read(&f.phone, d.path()).unwrap();
    let app = erv::app();
    let all = outcomes(&w);
    let mut types = BTreeMap::new();
    for i in &p.items {
        if all[&("phone".into(), i.rtype.into(), i.app_id.clone())] == "in_catalog" {
            continue;
        }
        let rec = get(&w, i.rtype, &i.app_id).await.unwrap();
        let rt = app.record(i.rtype).unwrap();
        let fields = rec.as_object().unwrap().iter().filter(|(k, _)| rt.field(k).is_some()).map(|(k, v)| (k.clone(), v.clone())).collect();
        let kept = rec["extensions"].as_object().unwrap().clone();
        let mut back = map::rebuild(rt, &i.app_id, &fields, &kept);
        let own = back.shift_remove("workoutLinkOwn");
        // Ids the reader worked out itself aren't in the entry.
        let mut entry = i.entry.clone();
        if entry.get("id").is_none_or(|id| id == "" || id.is_null()) {
            back.shift_remove("id");
            entry.shift_remove("id");
        }
        // A column says nothing as "", [] or false.
        back.retain(|k, v| i.entry.contains_key(k) || ![json!(""), json!([]), json!(false)].contains(v));
        assert_eq!(no_nulls(&json!(back)), no_nulls(&json!(entry)), "[H5] {} {}", i.rtype, i.app_id);
        if let Some(l) = &i.link {
            let run = get(&w, "workout_run", rec["run_id"].as_str().unwrap()).await.unwrap();
            let mut link = json!({"sessionId": rec["run_id"], "segmentId": rec["run_segment_id"], "itemId": rec["run_item_id"], "workoutId": run["workout_id"], "displayRef": run["display_ref"]});
            link.as_object_mut().unwrap().extend(own.into_iter().flat_map(|o| o.as_object().cloned().unwrap()));
            assert_eq!(no_nulls(&link), no_nulls(&json!(l)), "[H5] {} {}", i.rtype, i.app_id);
        }
        // Detail byte for byte.
        let held: BTreeMap<(String, String), Option<String>> = w.ts.sql(|c| {
            let mut st = c.prepare("SELECT role, content_sha256, app_id FROM record_files WHERE record_id = ?1").unwrap();
            st.query_map([rec["id"].as_str().unwrap()], |r| Ok(((r.get(0)?, r.get(1)?), r.get(2)?))).unwrap().map(Result::unwrap).collect()
        });
        assert_eq!(held.len(), i.files.len(), "[H5] {} {}", i.rtype, i.app_id);
        for file in &i.files {
            let h = &held[&(file.role.to_string(), file.content_sha256.clone().unwrap())];
            let sha = file.sha256.as_deref().unwrap();
            let stored = std::fs::read(w.ts.dir.path().join("files").join(&sha[..2]).join(&sha[2..4]).join(sha)).unwrap();
            assert_eq!(stored, std::fs::read(detail_path(d.path(), sha)).unwrap(), "[H5]");
            assert_eq!(*h, file.app_id);
        }
        *types.entry(i.rtype).or_insert(0) += 1;
    }
    assert!(types.len() >= 30, "[B19] only {types:?}");
}
