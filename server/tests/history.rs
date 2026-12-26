//! [H9] Ten made-up years: how fast long histories answer, and how much room they take.

mod common;
use common::*;
use homebrew_server::records::{self, ImportRow};
use std::sync::Arc;
use std::time::Instant;

const WORKOUTS: usize = 5000;
const ROUTES: usize = 1500;
const BEATS: usize = 3000;
/// One hour at one point a second.
const HOUR: usize = 3600;
const LIMIT_MS: u128 = 200;
/// A feed page isn't one of H9's three. The crate builds every type's page and sends one page of them
/// all (PROPOSALS E9), so it takes about 130 ms alone and has passed 200 beside other tests.
const FEED_LIMIT_MS: u128 = 400;

/// The files of workout `n`: the first 1,500 have a route and heart rate, the next 1,500 heart rate.
fn body(n: usize) -> (&'static str, Value) {
    let t = if (ROUTES..BEATS + 1000).contains(&n) { "weight_workout" } else { "cardio_session" };
    let mut v = body_for(t, 0);
    v["date"] = json!(format!("{}-{:02}-{:02}", 2015 + n % 10, n % 12 + 1, n % 28 + 1));
    if t == "weight_workout" {
        // Six exercises of four sets, as a real session has; one of them in every workout.
        let sets: Vec<Value> = (0..4).map(|i| json!({"reps": 5 + i, "weightKg": 60.0 + (n % 40) as f64 * 1.25, "rpe": 8.0})).collect();
        v["entries"] = (0..6).map(|e| json!({"exerciseId": if e == 0 { "every-time".into() } else { format!("lift-{}", (n + e) % 60) }, "sets": sets})).collect();
    }
    (t, v)
}

/// The slowest of five answers, in milliseconds, and the last answer.
async fn slowest(ts: &TestServer, who: &Person, path: &str) -> (u128, Resp) {
    let (mut worst, mut last) = (0, None);
    for _ in 0..5 {
        let t = Instant::now();
        let r = ts.get(path, b(who)).await;
        worst = worst.max(t.elapsed().as_millis());
        assert_eq!(r.code(), 200, "{path}: {}", r.code());
        last = Some(r);
    }
    (worst, last.unwrap())
}

#[tokio::test(flavor = "multi_thread", worker_threads = 8)]
async fn ten_year_history_is_fast() {
    let w = Arc::new(world());
    let t = Instant::now();
    let mut tasks = vec![];
    // Written the way the importer does, 25 to a commit: one commit each would mostly time the disk.
    for part in 0..8 {
        let w = w.clone();
        tasks.push(tokio::spawn(async move {
            for from in (part * 25..WORKOUTS).step_by(8 * 25) {
                let mut rows = vec![];
                let mut blobs = vec![];
                for n in from..from + 25 {
                    let (t, mut v) = body(n);
                    let mut files = vec![];
                    for (role, content) in [("gps", (n < ROUTES).then(|| gps(HOUR, n as u64))), ("heart_rate", (n < BEATS).then(|| hr(HOUR, n as u64)))] {
                        if let Some(c) = content {
                            let z = gz(&c);
                            files.push(json!({"role": role, "sha256": sha(&z), "content_sha256": sha(&c)}));
                            // Already on disk, the store only has to write its row.
                            let p = blob(&w.ts, &sha(&z));
                            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
                            std::fs::write(p, &z).unwrap();
                            blobs.push(z);
                        }
                    }
                    v["files"] = json!(files);
                    rows.push(ImportRow {
                        rtype: t.into(),
                        id: homebrew_server::util::new_id(),
                        external_id: format!("client:made-{n}"),
                        created_utc: "2024-01-01T00:00:00Z".into(),
                        updated_utc: "2024-01-01T00:00:00Z".into(),
                        body: v.as_object().cloned().unwrap(),
                    });
                }
                let (st, c) = (w.ts.state.clone(), caller(&w.owner));
                let done = w.ts.state.db.write(move |tx| -> homebrew_server::ApiResult<usize> {
                    for z in &blobs {
                        homebrew_server::files::store(&st, tx, z)?;
                    }
                    Ok(records::import_rows(tx, &st, "erv", &c, "home", rows)?.len())
                });
                assert_eq!(done.await.unwrap_or_else(|_| panic!("import")), 25);
            }
        }));
    }
    for t in tasks {
        t.await.unwrap();
    }
    println!("[H9] made {WORKOUTS} workouts in {:.0} s", t.elapsed().as_secs_f64());
    let ts = &w.ts;
    let count = |sql: &str| ts.count(sql) as usize;
    let (rows, gps_n, hr_n) = (
        count("SELECT (SELECT count(*) FROM cardio_sessions) + (SELECT count(*) FROM weight_workouts)"),
        count("SELECT count(*) FROM record_files WHERE role = 'gps' AND item_count = 3600"),
        count("SELECT count(*) FROM record_files WHERE role = 'heart_rate' AND item_count = 3600"),
    );
    assert_eq!((rows, gps_n, hr_n), (WORKOUTS, ROUTES, BEATS), "[B19]");
    // Size.
    let bytes = |role: &str| count(&format!("SELECT sum(bytes) FROM record_files WHERE role = '{role}'"));
    ts.sql(|c| c.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(())).unwrap());
    let db = std::fs::metadata(ts.dir.path().join("erv.db")).unwrap().len();
    println!("[H9] an hour of GPS: {:.0} KB; an hour of heart rate: {:.1} KB; the database: {:.0} MB", bytes("gps") as f64 / ROUTES as f64 / 1e3, bytes("heart_rate") as f64 / BEATS as f64 / 1e3, db as f64 / 1e6);
    println!("[H9] ten years of detail: {:.0} MB", (bytes("gps") + bytes("heart_rate")) as f64 / 1e6);
    // Speed.
    let me = &w.owner;
    let mut slow = vec![];
    let mut timed = |what: &str, ms: u128| {
        println!("[H9] {what}: {ms} ms");
        if ms >= if what.starts_with("a feed page") { FEED_LIMIT_MS } else { LIMIT_MS } {
            slow.push(format!("{what}: {ms} ms"));
        }
    };
    for pl in ["cardio-sessions", "weight-workouts"] {
        let (ms, r) = slowest(ts, me, &format!("{API}/{pl}?limit=200")).await;
        assert_eq!(r.json[pl.replace('-', "_")].as_array().unwrap().len(), 200);
        timed(&format!("a page of 200 {pl} ({:.0} KB)", r.body.len() as f64 / 1e3), ms);
    }
    let (ms, r) = slowest(ts, me, &format!("{API}/changes?limit=200")).await;
    assert_eq!(r.json["changed"].as_array().unwrap().len(), 200);
    timed("a feed page of 200", ms);
    // An exercise's whole history, page after page.
    let mut worst = 0;
    let (mut pages, mut seen) = (0, 0);
    for _ in 0..3 {
        let (t, mut cursor) = (Instant::now(), String::new());
        (pages, seen) = (0, 0);
        loop {
            let r = ts.get(&format!("{API}/weight-workouts?exercise_id=lift-7&limit=200{cursor}"), b(me)).await;
            seen += r.json["weight_workouts"].as_array().unwrap().len();
            pages += 1;
            match r.json["next_cursor"].as_str() {
                Some(c) => cursor = format!("&cursor={c}"),
                None => break,
            }
        }
        worst = worst.max(t.elapsed().as_millis());
    }
    assert!(seen > 200, "[B19] only {seen}");
    timed(&format!("an exercise's whole history ({seen} workouts, {pages} pages)"), worst);
    // One workout with its full route.
    let one: String = ts.sql(|c| c.query_row("SELECT record_id || '|' || id FROM record_files WHERE role = 'gps' LIMIT 1", [], |r| r.get(0)).unwrap());
    let (rec, file) = one.split_once('|').unwrap();
    let one = url("home", "cardio_session", rec);
    let mut worst = 0;
    for _ in 0..5 {
        let t = Instant::now();
        assert_eq!(ts.get(&one, b(me)).await.code(), 200);
        assert_eq!(ts.get(&format!("{one}/files/{file}"), b(me)).await.code(), 200);
        worst = worst.max(t.elapsed().as_millis());
    }
    timed("one workout with its full route", worst);
    let (ms, r) = slowest(ts, me, &format!("{one}/series?role=gps&points=5000")).await;
    assert_eq!(r.json["items"].as_array().unwrap().len(), HOUR);
    timed("its full route as JSON for the web app", ms);
    // The phone matching 500 of its workouts.
    let ids: Vec<String> = (0..500).map(|n| format!("made-{n}")).collect();
    let mut worst = 0;
    for _ in 0..5 {
        let t = Instant::now();
        let r = ts.post(&format!("{API}/sync/match"), b(me), &json!({"type": "cardio_session", "app_ids": ids})).await;
        assert!(r.json["matches"].as_array().unwrap().iter().all(|m| m["state"] == json!("here")));
        worst = worst.max(t.elapsed().as_millis());
    }
    timed("matching 500 workouts", worst);
    assert!(slow.is_empty(), "[H9] too slow: {slow:?}");
}
