//! [B17] A backup restores, run against the real `erv` binary with every ERV type.
//! Slow: `cargo test --features drills --test drills`.
#![cfg(feature = "drills")]

mod common;
use common::process::*;
use common::*;
use std::collections::BTreeSet;

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn drill_restore() {
    let (tmp, tok, sess) = bootstrapped().await;
    let d = tmp.path().to_str().unwrap().to_string();
    let (child, h) = serve(&d).await;
    let mut made = 0;
    let mut detail_of = vec![];
    for n in 0..12 {
        for (t, pl) in TYPES.iter().filter(|(t, _)| !(HISTORY.contains(t) || n > 0 && ONE_EACH.contains(t))) {
            let mut body = body_for(t, n);
            if n % 3 == 0 && SHAREABLE.contains(t) {
                body["visibility"] = json!("household");
            }
            let stored = if *t == "cardio_session" {
                let c = gps(200, n as u64);
                let z = gz(&c);
                let (code, f) = h.upload(&format!("{API}/files"), &sess, &z).await.unwrap();
                assert_eq!(code, 201, "{f}");
                body["files"] = json!([{"role": "gps", "sha256": f["sha256"], "content_sha256": sha(&c)}]);
                Some((sha(&c), f["sha256"].as_str().unwrap().to_string(), z))
            } else {
                None
            };
            let (code, v) = h.req("POST", &format!("{API}/{pl}"), Some(&sess), Some(&body)).await.unwrap();
            assert_eq!(code, 201, "{t}: {v}");
            if let Some((c, s, z)) = stored {
                detail_of.push((id(&v), c, s, z));
            }
            if n % 4 == 1 {
                assert_eq!(h.req("DELETE", &format!("{API}/{pl}/{}", id(&v)), Some(&sess), None).await.unwrap().0, 204);
            }
            made += 1;
        }
    }
    let before = everything(&h, &sess).await;
    let (_, page) = h.req("GET", &format!("{API}/changes?limit=500"), Some(&tok), None).await.unwrap();
    let old_cursor = page["next_cursor"].as_str().unwrap().to_string();
    stop(child);
    let (ok, out) = cli(&["backup", "--data", &d], None);
    assert!(ok, "{out}");
    let backup = out.lines().find(|l| l.ends_with(".db")).expect("backup path").trim().to_string();
    // More writes after it: creates, an edit, a delete for good.
    let (child, h) = serve(&d).await;
    for n in 100..120 {
        assert_eq!(h.req("POST", &format!("{API}/weight-workouts"), Some(&tok), Some(&body_for("weight_workout", n))).await.unwrap().0, 201);
    }
    let gone = before["goals"].keys().next().unwrap();
    assert_eq!(h.req("DELETE", &format!("{API}/goals/{gone}?hard=true"), Some(&sess), None).await.unwrap().0, 204);
    stop(child);
    let (ok, out) = cli(&["restore", "--data", &d, "--from", &backup], None);
    assert!(ok, "{out}");
    check(&d);
    // One route was lost with the disk: `check` names its workout.
    let (rec, content, stored, bytes) = &detail_of[2];
    std::fs::remove_file(tmp.path().join("files").join(&stored[..2]).join(&stored[2..4]).join(stored)).unwrap();
    let (ok, out) = cli(&["check", "--data", &d], None);
    assert!(!ok && out.contains(&format!("cardio_session {rec}: its gps file is missing or damaged")), "[B17] {out}");
    let (child, h) = serve(&d).await;
    let after = everything(&h, &sess).await;
    for (pl, recs) in &before {
        assert_eq!(after[pl], *recs, "[B17] the restored {pl} differ from the backed-up ones");
    }
    let (code, v) = h.req("GET", &format!("{API}/changes?cursor={old_cursor}"), Some(&tok), None).await.unwrap();
    assert_eq!((code, v), (410, json!({"error": "resync"})), "[B17] an old cursor continued after a restore");
    // The phone asks, learns it isn't held, and sends it again.
    let held = |want: bool| {
        let (h, sess) = (&h, &sess);
        async move {
            let (_, v) = h.req("POST", &format!("{API}/sync/held"), Some(sess), Some(&json!({"files": [{"record_id": rec, "content_sha256": content}]}))).await.unwrap();
            assert_eq!(v["files"][0]["held"], json!(want), "[B17] {v}");
        }
    };
    held(false).await;
    assert!(h.upload(&format!("{API}/files"), &sess, bytes).await.unwrap().0 < 300);
    held(true).await;
    // A fresh sync matches the listing.
    let (mut synced, mut cursor) = (BTreeSet::new(), String::new());
    loop {
        let (code, page) = h.req("GET", &format!("{API}/changes?limit=500{cursor}"), Some(&sess), None).await.unwrap();
        assert_eq!(code, 200);
        synced.extend(page["changed"].as_array().unwrap().iter().filter(|c| c["deleted"] == json!(false)).map(|c| c["ref"].as_str().unwrap().to_string()));
        cursor = format!("&cursor={}", page["next_cursor"].as_str().unwrap());
        if !page["more"].as_bool().unwrap_or(false) {
            break;
        }
    }
    let listed: BTreeSet<String> = after.values().flat_map(|recs| recs.values().map(|r| r["ref"].as_str().unwrap().to_string())).collect();
    assert_eq!(synced, listed, "[B17] a fresh sync differs from the listing");
    stop(child);
    check(&d);
    println!("[B17] {made} records before the backup, {} live after it", listed.len());
    assert!(made >= 340, "[B19] only {made} records before the backup");
}

/// A phone export whose entries are all this round's own, with detail and photos.
fn round_export(round: usize) -> (Vec<u8>, usize) {
    use common::exports::*;
    let mut p = PhoneExportBuilder::new();
    p.pubkey = None;
    let n = 5;
    for i in 0..n {
        let day = common::day(round * 7 + i);
        p.lift(&day, lift(&format!("r{round}-lift-{i}"), i as i64), 40 + i);
        p.cardio(&day, cardio(&format!("r{round}-run-{i}"), 30), 300 + i, 60);
    }
    let day = common::day(3000 + round);
    p.body(&day, body(80.0, T), &[(&format!("r{round}-photo"), photo(10_000 + round))]);
    (p.zip(), n)
}

/// [B18] Kill -9 while the server writes records, takes uploads and imports. Afterwards the database is
/// whole, every answered write is there, no row names a file that isn't, no file is left without a
/// row, and an import is there completely or not at all.
#[tokio::test(flavor = "multi_thread", worker_threads = 8)]
async fn drill_kill_loop() {
    const KILLS: usize = 200;
    const LANES: usize = 5;
    // Separate servers on separate folders, side by side.
    let lanes: Vec<_> = (0..LANES).map(|lane| tokio::spawn(kill_lane(lane, KILLS / LANES))).collect();
    let mut sum = [0usize; 5];
    for l in lanes {
        for (a, b) in sum.iter_mut().zip(l.await.unwrap()) {
            *a += b;
        }
    }
    let [kills, acked, whole, none, during] = sum;
    println!("[B18] {kills} kills, {acked} answered writes all there, {whole} imports there completely and {none} not at all, {during} killed during an import");
    assert!(kills >= 200 && acked > 200, "[B19] {sum:?}");
    assert!(whole >= 20 && none >= 20 && during >= 20, "[B19] the kills missed the imports: {sum:?}");
}

async fn kill_lane(lane: usize, kills: usize) -> [usize; 5] {
    let (tmp, tok, sess) = bootstrapped().await;
    let d = tmp.path().to_str().unwrap().to_string();
    let mut acked: Vec<String> = vec![];
    let (mut whole, mut none, mut during) = (0, 0, 0);
    let mut seed = 0x9E37_79B9u64.wrapping_mul(lane as u64 + 1);
    for round in 0..kills {
        let (child, h) = serve(&d).await;
        let round = lane * 1000 + round;
        let (zip, n) = round_export(round);
        let file = id(&h.req("POST", &format!("{API}/import/files"), Some(&sess), Some(&json!({}))).await.unwrap().1);
        assert_eq!(h.put(&format!("{API}/import/files/{file}?offset=0"), &sess, &zip).await.unwrap().0, 200);
        seed ^= seed << 13;
        seed ^= seed >> 7;
        seed ^= seed << 17;
        let wait = std::time::Duration::from_millis(2 + seed % 260);
        let start = json!({"phone": file});
        let runs = format!("{API}/import/runs");
        let import = async {
            let done = h.req("POST", &runs, Some(&sess), Some(&start)).await;
            if let Ok((code, rep)) = &done {
                assert!(*code == 200 && rep["status"] == "ok", "{rep}");
            }
            done.is_ok()
        };
        let made = std::sync::Mutex::new(vec![]);
        let writes = async {
            // An answer is a success; only the server's death ends this.
            let ok = |r: Result<(u16, Value), String>| match r {
                Ok((201, v)) => Some(v),
                Ok((0, _)) | Err(_) => None,
                Ok((code, v)) => panic!("{code} {v}"),
            };
            for k in 0.. {
                let r = h.req("POST", &format!("{API}/weight-workouts"), Some(&tok), Some(&body_for("weight_workout", k))).await;
                let Some(v) = ok(r) else { break };
                made.lock().unwrap().push(id(&v));
                let r = h.upload(&format!("{API}/files"), &sess, &gz(&gps(50, (round * 100 + k) as u64))).await;
                let Some(f) = ok(r) else { break };
                let body = json!({"date": "2024-05-01", "activity": {"displayLabel": "Run"}, "modality": "OUTDOOR", "source": "MANUAL", "duration_minutes": 1, "logged_utc": "2024-05-01T12:00:00Z", "files": [{"role": "gps", "sha256": f["sha256"], "content_sha256": sha(&gps(50, (round * 100 + k) as u64))}]});
                let r = h.req("POST", &format!("{API}/cardio-sessions"), Some(&sess), Some(&body)).await;
                let Some(v) = ok(r) else { break };
                made.lock().unwrap().push(id(&v));
            }
        };
        let answered = std::sync::atomic::AtomicBool::new(false);
        let both = async {
            tokio::join!(async { answered.store(import.await, std::sync::atomic::Ordering::SeqCst) }, writes);
        };
        // Whatever they are doing after `wait`, the server dies.
        let killer = async {
            tokio::time::sleep(wait).await;
            stop(child);
        };
        tokio::join!(both, killer);
        let answered = answered.into_inner();
        during += !answered as usize;
        acked.extend(made.into_inner().unwrap());

        // Opening the folder again is the clean-up; then look at it from outside.
        let (child, _) = serve(&d).await;
        stop(child);
        let c = rusqlite::Connection::open(tmp.path().join("erv.db")).unwrap();
        assert_eq!(c.query_row("PRAGMA integrity_check", [], |r| r.get::<_, String>(0)).unwrap(), "ok", "[B18]");
        let count = |sql: &str| c.query_row(sql, [], |r| r.get::<_, usize>(0)).unwrap();
        let got = count(&format!("SELECT (SELECT count(*) FROM weight_workouts WHERE external_id LIKE 'client:r{round}-%') + (SELECT count(*) FROM cardio_sessions WHERE external_id LIKE 'client:r{round}-%') + (SELECT count(*) FROM body_days WHERE date = '{}')", day(3000 + round)));
        assert!(got == 0 && !answered || got == 2 * n + 1, "[B18] half an import: {got}");
        if got == 0 { none += 1 } else { whole += 1 }
        for id in &acked {
            assert_eq!(count(&format!("SELECT (SELECT count(*) FROM weight_workouts WHERE id = '{id}') + (SELECT count(*) FROM cardio_sessions WHERE id = '{id}')")), 1, "[B18] an answered write is gone");
        }
        // Files and rows name each other.
        let mut on_disk = BTreeSet::new();
        for a in std::fs::read_dir(tmp.path().join("files")).unwrap().flatten() {
            for b in std::fs::read_dir(a.path()).unwrap().flatten() {
                on_disk.extend(std::fs::read_dir(b.path()).unwrap().flatten().map(|f| f.file_name().into_string().unwrap()));
            }
        }
        let mut st = c.prepare("SELECT sha256 FROM files").unwrap();
        let rows: BTreeSet<String> = st.query_map([], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        assert!(rows.is_subset(&on_disk), "[B18] a row names a file that isn't there");
        let staging: Vec<String> = std::fs::read_dir(tmp.path().join("staging")).unwrap().flatten().map(|f| f.file_name().into_string().unwrap()).filter(|f| !f.starts_with("part-")).collect();
        assert!(staging.is_empty(), "[H8] left in staging: {staging:?}");
        // Files with no row: an upload killed between its file and its row may leave one; an import never does.
        let extra: Vec<&String> = on_disk.difference(&rows).collect();
        assert!(extra.len() <= round % 1000 + 1, "[B18] {} files with no row after {} kills", extra.len(), round % 1000 + 1);
    }
    check(&d);
    [kills, acked.len(), whole, none, during]
}
