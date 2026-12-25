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
