//! Reading the relay export (SCHEMA §8.1), on the file the real exporter made from made-up data.

mod common;

use std::io::Read;
use std::path::{Path, PathBuf};

use common::exports::pack;
use common::zips::How;
use erv::import::relay::{read, Relay};
use erv::import::zip::Zip;

fn golden() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/golden/relay.zip")
}

#[test]
fn it_reads_everything_the_exporter_wrote() {
    let d = tempfile::tempdir().unwrap();
    let r: Relay = read(&golden(), d.path()).unwrap();
    let has = |t: &str, id: &str| r.from.items.iter().any(|i| i.rtype == t && i.app_id == id);
    for (t, id) in [("weight_workout", "lift-1"), ("weight_workout", "web-lift"), ("weight_workout", "erased-lift"), ("cardio_session", "cardio-1"), ("workout", "orbit-day"), ("workout", "forgotten"), ("equipment", "rings"), ("training_profile", "me"), ("body_day", "day-2024-05-01")] {
        assert!(has(t, id), "{t} {id}");
    }
    let note = |id: &str| r.from.items.iter().find(|i| i.app_id == id).unwrap().note;
    assert_eq!((note("forgotten"), note("orbit-day")), (Some("leftover"), None));
    assert!(r.gone.contains_key(&("weight_workout", "erased-lift".into())), "{:?}", r.gone);
    let mut drafts: Vec<_> = r.drafts.iter().map(|d| (d.app_id.as_str(), d.content["name"].as_str().unwrap(), d.saved)).collect();
    drafts.sort();
    assert_eq!(drafts, [("draft-1", "Never Published", Some(1_714_600_000)), ("orbit-day", "Orbit Day, Longer", Some(1_714_600_000))]);
    assert_eq!((r.files.len(), r.from.complete), (1, true));
    assert_eq!(r.types.values().sum::<u64>(), r.from.manifest["counts"]["records"].as_u64().unwrap());
}

#[test]
fn a_changed_export_is_refused() {
    let z = Zip::open(&golden()).unwrap();
    let parts: Vec<(String, Vec<u8>)> = z.names().map(|n| { let mut b = vec![]; z.read(n).unwrap().read_to_end(&mut b).unwrap(); (n.to_string(), b) }).collect();
    let d = tempfile::tempdir().unwrap();
    let file = d.path().join("x.zip");
    let again = |parts: &[(String, Vec<u8>)]| {
        std::fs::write(&file, pack(How::Store, parts)).unwrap();
        read(&file, d.path()).err()
    };
    assert_eq!(again(&parts), None, "packed again, it is the same export");
    let edit = |name: &str, from: &str, to: &str| {
        let mut p = parts.clone();
        let part = p.iter_mut().find(|p| p.0 == name).unwrap();
        let text = String::from_utf8(part.1.clone()).unwrap();
        assert!(text.contains(from), "{from}");
        part.1 = text.replacen(from, to, 1).into_bytes();
        again(&p)
    };
    // Whitespace differs between the parts, so each is looked for as it is written.
    for (what, name, from, to) in [
        ("a signed text", "raw.jsonl", "\"content\":\"A", "\"content\":\"B"),
        ("a signed time", "raw.jsonl", "\"created_at\":1714600000", "\"created_at\":1714600001"),
        ("a signed address", "raw.jsonl", "erv/body_tracker/2024-05-01", "erv/body_tracker/2024-05-02"),
        ("a record's address", "records.json", "erv/body_tracker/2024-05-01", "erv/body_tracker/2024-05-02"),
        ("a record's time", "records.json", "\"created_at\": 1714600000", "\"created_at\": 1714600001"),
        ("a record's status", "records.json", "\"status\": \"live\"", "\"status\": \"tombstoned\""),
        ("a count", "manifest.json", "\"live\": 1", "\"live\": 2"),
        ("the kind of export", "manifest.json", "erv-relay-export", "erv-other-export"),
        ("whose it is", "manifest.json", "\"pubkey\": \"1b", "\"pubkey\": \"2b"),
    ] {
        let had = String::from_utf8_lossy(&parts.iter().find(|p| p.0 == name).unwrap().1).contains(from);
        let (from, to) = if had { (from.to_string(), to.to_string()) } else { (from.replace(": ", ":"), to.replace(": ", ":")) };
        assert!(edit(name, &from, &to).is_some(), "{what}");
    }
    for i in (0..parts.len()).filter(|i| parts[*i].0 != "browser.json") {
        let mut p = parts.clone();
        p.remove(i);
        assert!(again(&p).is_some(), "{} is gone", parts[i].0);
    }
    let mut p = parts.clone();
    p.iter_mut().find(|p| p.0.starts_with("files/")).unwrap().1.push(1);
    assert!(again(&p).is_some(), "a file that isn't what its name says");
}
