//! [M2] A phone export of 2 GB, ten years of training with photos, and its relay export, through the
//! real binary: it goes in, adds nothing the second time, and never takes 300 MB of memory.
//! Slow: `cargo test --features drills --test import_large -- --nocapture`.
#![cfg(feature = "drills")]

mod common;

use std::io::Write;
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

use common::exports::*;
use common::process::*;
use common::zips::{How, ZipMaker};
use common::*;

const YEARS_DAYS: usize = 3000;
const LIFTS: usize = 3500;
const RUNS: usize = 1500;
const PHOTOS: usize = 300;

/// A picture nobody can compress.
fn picture(seed: u64, bytes: usize) -> Vec<u8> {
    let mut out = photo(seed as usize);
    let mut s = seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1;
    while out.len() < bytes {
        s ^= s << 13;
        s ^= s >> 7;
        s ^= s << 17;
        out.extend(s.to_le_bytes());
    }
    out
}

/// The parts one at a time, and the manifest with numbers counted here. Returns the file's size.
fn large_phone(to: &std::path::Path) -> (u64, Value) {
    let mut file = std::io::BufWriter::new(std::fs::File::create(to).unwrap());
    let mut z = ZipMaker::new(How::Store);
    let mut entries = vec![];
    let mut add = |z: &mut ZipMaker, file: &mut std::io::BufWriter<std::fs::File>, name: String, b: &[u8]| {
        entries.push(json!({"path": name, "bytes": b.len(), "sha256": sha(b)}));
        z.add(&name, b);
        z.flush(file);
    };
    let beats: Vec<String> = (0..20).map(|s| String::from_utf8(hr(3600, s)).unwrap()).collect();
    let tail = |b: &str| b.trim_start_matches('{').to_string();
    let day_of = |n: usize, of: usize| common::day(n * YEARS_DAYS / of);
    // One store: `{"logs":[{"date":…,"<list>":[…]}]}`.
    let store = |of: usize, list: &str, one: &dyn Fn(usize) -> String| -> (Vec<u8>, String, String) {
        let mut s = String::from("{\"logs\":[");
        let mut days: std::collections::BTreeMap<String, Vec<usize>> = Default::default();
        (0..of).for_each(|n| days.entry(day_of(n, of)).or_default().push(n));
        for (i, (d, ns)) in days.iter().enumerate() {
            s += &format!("{}{{\"date\":\"{d}\",\"{list}\":[", if i > 0 { "," } else { "" });
            for (k, n) in ns.iter().enumerate() {
                s += if k > 0 { "," } else { "" };
                s += &one(*n);
            }
            s += "]}";
        }
        s += "]}";
        (s.into_bytes(), days.keys().next().unwrap().clone(), days.keys().last().unwrap().clone())
    };
    let open = |mut v: String| { v.pop(); v };
    let lifts = store(LIFTS, "workouts", &|n| {
        let e = open(lift(&format!("lift-{n}"), n as i64 % 12).to_string());
        if n % 7 < 3 { format!("{e},\"heartRate\":{{\"avgBpm\":{},{}}}", 100 + n % 50, tail(&beats[n % 20])) } else { format!("{e}}}") }
    });
    let hr_lifts = (0..LIFTS).filter(|n| n % 7 < 3).count();
    let runs = store(RUNS, "sessions", &|n| {
        let e = open(cardio(&format!("run-{n}"), 60).to_string());
        format!("{e},\"gpsTrack\":{},\"heartRate\":{{\"avgBpm\":{},{}}}", String::from_utf8(gps(3600, n as u64)).unwrap(), 100 + n % 50, tail(&beats[n % 20]))
    });
    let mut values = |z: &mut ZipMaker, file: &mut _, store: &str, key: &str, b: &[u8]| {
        let path = format!("stores/{store}/{key}.json");
        add(z, file, path.clone(), b);
        add(z, file, format!("stores/{store}/values.json"), json!({key: {"type": "string", "file": path}}).to_string().as_bytes());
    };
    values(&mut z, &mut file, "erv_weight_training", "weight_training_state", &lifts.0);
    values(&mut z, &mut file, "erv_cardio", "cardio_state", &runs.0);
    let body: Vec<Value> = (0..PHOTOS)
        .map(|n| json!({"date": day_of(n, PHOTOS), "weightKg": 80.0, "updatedAtEpochSeconds": T, "photos": [{"id": format!("ph-{n}"), "addedAtEpochSeconds": T}]}))
        .collect();
    values(&mut z, &mut file, "erv_body_tracker", "body_tracker_state", json!({"logs": body}).to_string().as_bytes());
    // Photos make up the rest of the 2 GB.
    let each = (2_050_000_000 - lifts.0.len() - runs.0.len()) / PHOTOS;
    assert!(each < 25_000_000);
    let mut items = vec![];
    for n in 0..PHOTOS {
        let b = picture(n as u64, each);
        let h = sha(&b);
        items.push(json!({"photo_id": format!("ph-{n}"), "file_name": "x.jpg", "path": format!("files/{h}"), "sha256": h, "bytes": b.len(), "in_a_log": true}));
        add(&mut z, &mut file, format!("files/{h}"), &b);
    }
    let count = |n: usize, a: &str, b: &str| json!({"count": n, "first_day": a, "last_day": b});
    let hrs = hr_lifts + RUNS;
    let m = json!({
        "format": 1, "kind": "erv-android-export", "exported_at": EXPORTED, "pubkey": null, "complete": true, "problems": [],
        "counts": {"weight_workouts": count(LIFTS, &lifts.1, &lifts.2), "cardio_sessions": count(RUNS, &runs.1, &runs.2), "body_tracker_days": count(PHOTOS, &day_of(0, PHOTOS), &day_of(PHOTOS - 1, PHOTOS)),
            "body_photos": {"count": PHOTOS}, "body_weights": {"count": PHOTOS}},
        "gps": {"tracks": RUNS, "points": RUNS * 3600}, "heart_rate": {"records_with_samples": hrs, "samples": hrs * 3600, "whole_workout_copies": 0, "whole_workout_samples": 0},
        "photos": {"exported": PHOTOS, "items": items}, "unreadable_copies": [], "entries": entries,
    });
    z.add("manifest.json", m.to_string().as_bytes());
    let end = z.finish();
    file.write_all(&end).unwrap();
    file.flush().unwrap();
    (std::fs::metadata(to).unwrap().len(), m)
}

/// Run a command; what it said, how long it took, and the most memory it held.
fn watched(args: &[&str]) -> (String, Duration, u64) {
    let t0 = Instant::now();
    let mut c = Command::new(BIN).args(args).stdout(Stdio::piped()).spawn().unwrap();
    let pid = c.id();
    let mut out = c.stdout.take().unwrap();
    let text = std::thread::spawn(move || { let mut s = String::new(); std::io::Read::read_to_string(&mut out, &mut s).unwrap(); s });
    let mut most = 0;
    loop {
        if let Ok(s) = std::fs::read_to_string(format!("/proc/{pid}/status")) {
            let kb = s.lines().find_map(|l| l.strip_prefix("VmHWM:")).and_then(|l| l.trim().trim_end_matches(" kB").parse::<u64>().ok());
            most = most.max(kb.unwrap_or(0));
        }
        if let Some(s) = c.try_wait().unwrap() {
            assert!(s.success(), "{}", text.join().unwrap());
            return (text.join().unwrap(), t0.elapsed(), most / 1024);
        }
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn drill_two_gigabytes() {
    let (tmp, ..) = bootstrapped().await;
    let d = tmp.path().to_str().unwrap();
    let dir = tempfile::tempdir().unwrap();
    let (phone, relay) = (dir.path().join("phone.zip"), dir.path().join("relay.zip"));
    let t0 = Instant::now();
    let (size, _) = large_phone(&phone);
    let mut r = RelayExportBuilder::new();
    for n in 0..LIFTS {
        r.lift(&common::day(n * YEARS_DAYS / LIFTS), T, lift(&format!("lift-{n}"), n as i64 % 12 + (n % 500 == 0) as i64));
    }
    for n in 0..RUNS {
        r.cardio(&common::day(n * YEARS_DAYS / RUNS), T, cardio(&format!("run-{n}"), 60));
    }
    r.lift("2024-06-01", T, lift("web-1", 5));
    std::fs::write(&relay, r.zip()).unwrap();
    println!("made {} MB of phone export and {} MB of relay export in {:.1?}", size / 1_000_000, relay.metadata().unwrap().len() / 1_000_000, t0.elapsed());
    assert!(size >= 2_000_000_000, "[B19]");
    let c = rusqlite::Connection::open(tmp.path().join("erv.db")).unwrap();
    c.execute("INSERT INTO user_nostr_keys (pubkey, user_id, label, added_utc) SELECT ?1, id, 'test', '2024-01-01T00:00:00.000Z' FROM users", [r.pubkey()]).unwrap();
    drop(c);
    let args = ["import", "--data", d, "--household", "home", "--user", "olive", "--phone", phone.to_str().unwrap(), "--relay", relay.to_str().unwrap(), "--json"];
    let (out, took, most) = watched(&args);
    let rep: Value = serde_json::from_str(&out[out.find('{').unwrap()..]).unwrap();
    println!("[M2] imported in {took:.1?}, at most {most} MB of memory");
    assert_eq!((&rep["totals"]["gps"]["points_stored"], &rep["totals"]["photos"]["stored"]), (&json!(RUNS * 3600), &json!(PHOTOS)), "{}", rep["totals"]);
    assert_eq!((rep["lists"]["differences"].as_array().unwrap().len(), rep["lists"]["only_on_the_relays"].as_array().unwrap().len()), (LIFTS / 500, 1));
    assert!(most < 300, "[M2] {most} MB");
    let (out, took, most) = watched(&args);
    let rep: Value = serde_json::from_str(&out[out.find('{').unwrap()..]).unwrap();
    println!("[H4] again in {took:.1?}, at most {most} MB of memory");
    assert!(rep["rows"].as_object().unwrap().values().all(|n| n == 0), "[H4] {}", rep["rows"]);
    assert!(most < 300, "[M2] {most} MB");
}
