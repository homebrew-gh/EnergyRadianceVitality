//! [B16] ERV's migrations re-run safely after a crash between applying and recording.
//! Alone in its own test binary: it sets the crate's process-wide crash switch.

mod common;
use common::*;
use homebrew_server::testkit::TempDir;

fn schema(ts: &TestServer) -> Vec<String> {
    ts.sql(|c| {
        let mut st = c.prepare("SELECT type || ' ' || name || ' ' || coalesce(sql, '') FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name").unwrap();
        st.query_map([], |r| r.get(0)).unwrap().collect::<Result<_, _>>().unwrap()
    })
}

#[tokio::test]
async fn inv_migrations_rerunnable() {
    let clean = TestServer::new(erv::app());
    let want = schema(&clean);
    drop(clean);
    let own: Vec<&'static str> = erv::app().migrations.iter().map(|m| m.id).collect();
    let mut crashed = 0;
    for crash_at in &own {
        let dir = TempDir::new("migr");
        let mut cfg = homebrew_server::config::Config::for_app("erv");
        cfg.public_url = homebrew_server::testkit::PUBLIC_URL.into();
        *homebrew_server::db::FAIL_AFTER_APPLY.lock().unwrap() = Some(crash_at.to_string());
        let res = TestServer::start(erv::app(), cfg.clone(), dir, homebrew_server::clock::Clock::fake());
        *homebrew_server::db::FAIL_AFTER_APPLY.lock().unwrap() = None;
        let (err, dir) = match res {
            Err(e) => e,
            Ok(_) => panic!("[B16] the injected crash after {crash_at} didn't stop startup"),
        };
        assert!(err.contains(crash_at), "{err}");
        {
            let c = rusqlite::Connection::open(dir.path().join("erv.db")).unwrap();
            assert!(!c.prepare("SELECT 1 FROM schema_migrations WHERE id = ?1").unwrap().exists([crash_at]).unwrap(), "[B16] {crash_at} was recorded");
            // What the crashed migration makes.
            let makes = match *crash_at {
                "erv_0001" => "'exercises', 'cardio_sessions', 'coach_reviews', 'record_files', 'weight_workout_exercises', 'deleted_app_ids'",
                "erv_0002" => "'import_runs', 'import_items'",
                "erv_0003" => "'agent_access', 'coach_choices'",
                "erv_0004" => "'coach_requests'",
                other => panic!("[B16] say which tables {other} makes"),
            };
            let has: i64 = c.query_row(&format!("SELECT count(*) FROM sqlite_master WHERE name IN ({makes})"), [], |r| r.get(0)).unwrap();
            assert_eq!(has, 0, "[B16] {crash_at} left tables behind");
        }
        let ts = TestServer::start(erv::app(), cfg, dir, homebrew_server::clock::Clock::fake()).map_err(|e| e.0).expect("[B16] restart after the crash");
        assert_eq!(schema(&ts), want, "[B16] after recovering from a crash in {crash_at}");
        let p = ts.person("olive", false);
        ts.household("home", &p);
        assert_eq!(make_all(&ts, &p, "home", false, 1).await.len(), 32);
        crashed += 1;
    }
    assert!(crashed == own.len() && crashed >= 1, "[B19] not every ERV migration was crashed");
}
