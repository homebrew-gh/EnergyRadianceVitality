//! `erv check`: names a record whose file is missing or damaged, and rebuilds the exercise index.

mod common;
use common::*;

fn run(ts: &TestServer) -> Vec<String> {
    let app = erv::app();
    ts.sql(|c| app.checks.iter().flat_map(|f| f(&ts.state, c).unwrap()).collect())
}

#[tokio::test]
async fn check_names_missing_detail_and_mends_the_index() {
    let w = world();
    let ts = &w.ts;
    make_all(ts, &w.owner, "home", false, 1).await;
    let (i, _) = session_with_detail(ts, &w.owner, "home", 1, 100).await;
    let mut body = body_for("body_day", 9);
    body["files"] = json!([photo_entry(ts, &w.owner, "home", 1).await, {"role": "photo", "app_id": "lost", "status": "missing"}]);
    let d = id(&ts.create(b(&w.owner), "home", "body-days", body).await);
    assert_eq!(run(ts), Vec::<String>::new());
    let (g, p) = (stored_sha(ts, &i, "gps"), ts.sql(|c| c.query_row("SELECT sha256 FROM record_files WHERE role = 'photo' AND status = 'stored'", [], |r| r.get::<_, String>(0)).unwrap()));
    std::fs::remove_file(blob(ts, &g)).unwrap();
    std::fs::write(blob(ts, &p), b"damaged").unwrap();
    let said = run(ts);
    assert_eq!(said, [format!("body_day {d}: its photo file is missing or damaged"), format!("cardio_session {i}: its gps file is missing or damaged")]);
    assert!(!said.concat().contains(&g) && !said.concat().contains(&p), "a file's hash is printed");
    // The index: one row too many, one missing.
    ts.sql(|c| {
        c.execute("DELETE FROM weight_workout_exercises WHERE exercise_id = 'star-row'", []).unwrap();
        c.execute("INSERT INTO weight_workout_exercises SELECT workout_id, 'never-done', date FROM weight_workout_exercises LIMIT 1", []).unwrap();
    });
    assert_eq!(run(ts)[2], "exercise index: 2 rows were wrong and have been rebuilt");
    assert_eq!(run(ts).len(), 2, "still wrong after it was rebuilt");
    assert_eq!(ts.count("SELECT count(*) FROM weight_workout_exercises WHERE exercise_id = 'star-row'"), 1);
}
