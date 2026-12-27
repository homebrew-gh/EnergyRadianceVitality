//! Reading the phone's export (SCHEMA §8.1, §8.6), on the file the real exporter made from made-up
//! data (`ServerGoldenExportTest` in the app).

mod common;

use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

use common::*;
use erv::import::phone::{detail_path, read, Phone};

fn golden() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/golden/phone.zip")
}

fn phone() -> (tempfile::TempDir, Phone) {
    let d = tempfile::tempdir().unwrap();
    let p = read(&golden(), d.path()).unwrap();
    (d, p)
}

#[test]
fn it_counts_what_the_phone_counted() {
    let (_d, p) = phone();
    let mut compared = 0;
    for (name, said) in p.manifest["counts"].as_object().unwrap() {
        // Taken as one list of settings, and a file that isn't in this export.
        if ["saved_sensors", "blossom_files_listed"].contains(&name.as_str()) {
            continue;
        }
        let n = p.counts.get(name).copied().unwrap_or(0);
        assert_eq!(Some(n), said["count"].as_u64(), "{name}");
        compared += (n > 0) as usize;
        if let (Some((a, b)), Some(first)) = (p.days.get(name), said["first_day"].as_str()) {
            assert_eq!((a.as_str(), b.as_str()), (first, said["last_day"].as_str().unwrap()), "{name}");
        }
    }
    assert!(compared >= 30, "only {compared}");
    let n = |k: &str| json!(p.counts.get(k).copied().unwrap_or(0));
    let m = &p.manifest;
    assert_eq!((&m["gps"]["tracks"], &m["gps"]["points"]), (&n("gps_tracks"), &n("gps_points")));
    let h = &m["heart_rate"];
    assert_eq!((&h["records_with_samples"], &h["samples"]), (&n("hr_records"), &n("hr_samples")));
    assert_eq!((&h["whole_workout_copies"], &h["whole_workout_samples"]), (&n("hr_whole_workout_copies"), &n("hr_whole_workout_samples")));
    assert!(p.counts["gps_points"] == 50 && p.counts["hr_samples"] == 75 && p.counts["hr_whole_workout_copies"] == 2);
}

#[test]
fn every_type_is_found_with_the_id_the_phone_uses() {
    let (d, p) = phone();
    let types: BTreeSet<&str> = p.items.iter().map(|i| i.rtype).collect();
    // A run is made from its parts, and nothing in this file changes a built-in stretch.
    let missing: Vec<&str> = TYPES.iter().map(|t| t.0).filter(|t| !types.contains(t)).collect();
    assert_eq!(missing, ["stretch", "workout_run"]);
    let ids: BTreeSet<(&str, &str)> = p.items.iter().map(|i| (i.rtype, i.app_id.as_str())).collect();
    assert_eq!(ids.len(), p.items.len(), "every id is its own");
    for want in [
        ("weight_workout", "lift-1"), ("body_day", "day-2024-05-01"), ("training_profile", "me"), ("coach_review", "week-2024-04-22"),
        ("program_mark", "lunar|block-1|0|2024-04-30"), ("reminder", "push-day"), ("supplement_log", "single-1"),
    ] {
        assert!(ids.contains(&want), "{want:?}");
    }
    assert_eq!(p.deleted.len(), 4, "{:?}", p.deleted);
    assert_eq!(p.preferences["active_program_id"], "lunar");
    assert_eq!(p.preferences["gym_membership"], true);
    assert!(!p.preferences.contains_key("theme_mode"));

    // Recordings are in files of their own, and in no entry.
    let files: Vec<_> = p.items.iter().flat_map(|i| &i.files).chain(p.run_heart_rates.iter().map(|r| &r.file)).collect();
    assert_eq!(files.iter().map(|f| f.role).filter(|r| *r == "photo").count(), 1);
    for f in &files {
        let sha = f.sha256.as_deref().unwrap();
        assert_eq!(common::sha(&std::fs::read(detail_path(d.path(), sha)).unwrap()), sha);
    }
    assert!(p.items.iter().all(|i| !json!(i.entry).to_string().contains("\"samples\"") && !i.entry.contains_key("gpsTrack")));
    assert_eq!(p.run_heart_rates.iter().map(|r| &r.file.content_sha256).collect::<BTreeSet<_>>().len(), 1, "both parts carried the same recording");
}

/// The same phone after its data moved to the app's database (`MovedExportTest` in the app). The old
/// stores are in the file as well, and change nothing.
#[test]
fn an_export_made_after_the_move_reads_the_same() {
    let (_a, before) = phone();
    let d = tempfile::tempdir().unwrap();
    let after = read(&golden().with_file_name("phone_moved.zip"), d.path()).unwrap();
    let list = |p: &Phone| -> BTreeSet<String> {
        p.items.iter().map(|i| format!("{} {} {} {:?}", i.rtype, i.app_id, json!(i.entry), i.files.iter().map(|f| (f.role, &f.sha256)).collect::<Vec<_>>())).collect()
    };
    assert_eq!(list(&before), list(&after));
    assert!(before.items.len() > 30);
    assert_eq!(before.counts, after.counts);
    assert_eq!(before.preferences, after.preferences);
    assert_eq!(before.deleted.len(), after.deleted.len());
    assert!(erv::import::zip::Zip::open(&golden().with_file_name("phone_moved.zip")).unwrap().names().any(|n| n.starts_with("before_update/stores/erv_cardio/")));
}

#[test]
fn a_changed_export_is_refused() {
    use common::zips::{How, ZipMaker};
    use erv::import::zip::Zip;
    use std::io::Read;
    let z = Zip::open(&golden()).unwrap();
    let parts: Vec<(String, Vec<u8>)> = z
        .names()
        .map(|n| {
            let mut b = vec![];
            z.read(n).unwrap().read_to_end(&mut b).unwrap();
            (n.to_string(), b)
        })
        .collect();
    let d = tempfile::tempdir().unwrap();
    let file = d.path().join("x.zip");
    let again = |parts: &[(String, Vec<u8>)]| {
        let mut m = ZipMaker::new(How::Deflate);
        parts.iter().for_each(|(n, b)| {
            m.add(n, b);
        });
        std::fs::write(&file, m.finish()).unwrap();
        read(&file, d.path()).err()
    };
    assert_eq!(again(&parts), None, "packed again, it is the same export");
    for i in 0..parts.len() - 1 {
        let mut p = parts.clone();
        *p[i].1.last_mut().unwrap() ^= 1;
        assert!(again(&p).is_some(), "{} was changed", parts[i].0);
        let mut p = parts.clone();
        p.remove(i);
        assert!(again(&p).is_some(), "{} is gone", parts[i].0);
    }
    let mut p = parts.clone();
    p.insert(0, ("app/extra".into(), b"x".to_vec()));
    assert!(again(&p).is_some(), "a part the manifest doesn't name");
}
