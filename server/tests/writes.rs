//! [B5] Validate before writing: every write path writes all of it or nothing, including when the
//! database fails after any one of its row writes.

mod common;
use common::*;

/// Tables a request's own transaction never writes: sign-in bookkeeping, done outside it.
const NOT_SNAPSHOT: &[&str] = &["auth_challenges", "auth_tokens", "device_pairings", "trusted_devices", "email_sends", "schema_migrations", "_inject"];

fn tables(ts: &TestServer) -> Vec<String> {
    let all: Vec<String> = ts.sql(|c| {
        let mut st = c.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").unwrap();
        st.query_map([], |r| r.get(0)).unwrap().collect::<Result<_, _>>().unwrap()
    });
    all.into_iter().filter(|t| !NOT_SNAPSHOT.contains(&t.as_str())).collect()
}

fn snapshot(ts: &TestServer, tables: &[String]) -> String {
    ts.sql(|c| {
        let mut out = String::new();
        for t in tables {
            let n = c.prepare_cached(&format!("SELECT * FROM {t}")).unwrap().column_count();
            let order = (1..=n).map(|k| k.to_string()).collect::<Vec<_>>().join(", ");
            let mut st = c.prepare_cached(&format!("SELECT * FROM {t} ORDER BY {order}")).unwrap();
            let cols = st.column_count();
            let mut rows = st.query([]).unwrap();
            while let Some(r) = rows.next().unwrap() {
                out.push_str(t);
                (0..cols).for_each(|k| out.push_str(&format!("|{:?}", r.get_ref(k).unwrap())));
                out.push('\n');
            }
        }
        out
    })
}

/// A trigger on every insert, update and delete of every snapshot table. While armed, each row write
/// counts `n` down, and the write that takes it to zero aborts the statement.
fn install_injection(ts: &TestServer, tables: &[String]) {
    ts.sql(|c| {
        c.execute_batch("CREATE TABLE _inject (armed INTEGER NOT NULL, n INTEGER NOT NULL); INSERT INTO _inject VALUES (0, 0);").unwrap();
        for t in tables {
            for op in ["INSERT", "UPDATE", "DELETE"] {
                c.execute_batch(&format!(
                    "CREATE TRIGGER inj_{t}_{op} AFTER {op} ON {t} WHEN (SELECT armed FROM _inject) = 1 BEGIN
                       UPDATE _inject SET n = n - 1;
                       SELECT RAISE(ABORT, 'injected failure') WHERE (SELECT n FROM _inject) <= 0;
                     END;"
                ))
                .unwrap();
            }
        }
    });
}

fn arm(ts: &TestServer, n: i64) {
    ts.sql(|c| c.execute("UPDATE _inject SET armed = 1, n = ?1", [n]).unwrap());
}

/// Disarm; how many row writes were counted while armed.
fn disarm(ts: &TestServer, from: i64) -> i64 {
    ts.sql(|c| {
        let n: i64 = c.query_row("SELECT n FROM _inject", [], |r| r.get(0)).unwrap();
        c.execute("UPDATE _inject SET armed = 0, n = 0", []).unwrap();
        from - n
    })
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Op {
    Create(&'static str),
    Edit(&'static str),
    SoftDelete(&'static str),
    Restore(&'static str),
    HardDelete(&'static str),
    Approve(&'static str),
    LinkAdd(&'static str),
    LinkRemove(&'static str),
    FillMissing,
    Share,
    Upload,
}

struct Req {
    m: &'static str,
    path: String,
    body: Option<Value>,
    bytes: Option<Vec<u8>>,
}

/// One new file for a type that holds them.
async fn new_files(ts: &TestServer, who: &Person, t: &str, n: usize) -> Value {
    match erv::files::roles(t).first() {
        None => json!([]),
        Some(&"photo") => json!([photo_entry(ts, who, "home", n).await]),
        Some(role) => json!([detail(ts, who, "home", role, &if *role == "gps" { gps(5, n as u64) } else { hr(5 + n, n as u64) }).await]),
    }
}

/// Make the state an operation needs and return its request. Runs disarmed.
async fn prepare(ts: &TestServer, w: &World, op: Op, n: usize) -> Req {
    let who = &w.owner;
    // A type with one record per person has room again.
    for t in ONE_EACH {
        ts.sql(|c| c.execute(&format!("DELETE FROM {}", table(t)), []).unwrap());
    }
    let goal = make(ts, who, "home", "goal", body_for("goal", n)).await;
    let one = |t: &'static str, own: Value| async move {
        let mut body = body_for(t, n);
        for (k, v) in own.as_object().unwrap() {
            body[k] = v.clone();
        }
        url("home", t, &make(ts, who, "home", t, body).await)
    };
    let link = json!({"ref": format!("erv:goal:{goal}"), "relation": "related"});
    let req = |m, path, body| Req { m, path, body, bytes: None };
    match op {
        Op::Create(t) => {
            let mut body = body_for(t, n + 1000);
            body["files"] = new_files(ts, who, t, n).await;
            body["extra_kept"] = json!("unknown field");
            body["links"] = json!([{"ref": link["ref"]}]);
            req("POST", format!("{API}/{}", plural(t)), Some(body))
        }
        Op::Edit(t) => {
            let old = new_files(ts, who, t, n + 5000).await;
            let p = one(t, json!({"files": old})).await;
            let had = ts.get(&p, b(who)).await.json["files"].as_array().map(|f| f.iter().map(id).collect::<Vec<_>>()).unwrap_or_default();
            let mut body = json!({"expected_version": 1, "extra_kept": "edited", "links": [{"ref": link["ref"]}], "files": new_files(ts, who, t, n).await, "remove_files": had});
            if t == "weight_workout" {
                body["entries"] = json!([{"exerciseId": "other", "sets": []}]);
            }
            req("PATCH", p, Some(body))
        }
        Op::SoftDelete(t) => req("DELETE", one(t, json!({})).await, None),
        Op::Restore(t) => {
            let p = one(t, json!({})).await;
            assert_eq!(ts.delete(&p, b(who)).await.code(), 204, "prepare restore {t}");
            req("POST", format!("{p}/restore"), Some(json!({})))
        }
        Op::HardDelete(t) => {
            let files = if HISTORY.contains(&t) { json!([]) } else { new_files(ts, who, t, n).await };
            req("DELETE", format!("{}?hard=true", one(t, json!({"files": files})).await), None)
        }
        Op::Approve(t) => {
            let r = ts.post(&format!("{API}/drafts"), b(who), &json!({"record_type": t, "content": body_for(t, n + 2000)})).await;
            assert_eq!(r.code(), 201, "prepare draft {t}: {}", said(&r));
            req("POST", format!("{API}/drafts/{}/done", id(&r.json)), Some(json!({})))
        }
        Op::LinkAdd(t) => req("POST", format!("{}/links", one(t, json!({})).await), Some(link)),
        Op::LinkRemove(t) => {
            let p = one(t, json!({})).await;
            let r = ts.post(&format!("{p}/links"), b(who), &link).await;
            assert!(r.code() < 300, "prepare link {t}: {}", said(&r));
            req("DELETE", format!("{p}/links?ref=erv:goal:{goal}&relation=related"), None)
        }
        Op::FillMissing => {
            let p = one("body_day", json!({"files": [{"role": "photo", "app_id": format!("photo-{n}"), "status": "missing"}]})).await;
            req("PATCH", p, Some(json!({"expected_version": 1, "files": [photo_entry(ts, who, "home", n).await]})))
        }
        Op::Share => {
            let mut ids = vec![];
            for t in ["workout", "equipment", "cardio_session"] {
                ids.push(make(ts, who, "home", t, body_for(t, n)).await);
            }
            req("POST", format!("{API}/share"), Some(json!({"visibility": "household", "ids": ids})))
        }
        Op::Upload => Req { m: "POST", path: format!("{API}/files"), body: None, bytes: Some(gz(&gps(5, n as u64 + 77_000))) },
    }
}

async fn send(ts: &TestServer, w: &World, r: &Req) -> Resp {
    match &r.bytes {
        Some(bytes) => ts.send_bytes(r.m, &r.path, b(&w.owner), Some(bytes), Some("application/octet-stream")).await,
        None => ts.send(r.m, &r.path, b(&w.owner), r.body.as_ref()).await,
    }
}

fn ops() -> Vec<Op> {
    let mut v = vec![Op::FillMissing, Op::Share, Op::Upload];
    for (t, _) in TYPES {
        v.extend([Op::SoftDelete(t), Op::Restore(t), Op::HardDelete(t), Op::LinkAdd(t), Op::LinkRemove(t)]);
        if !HISTORY.contains(t) {
            v.extend([Op::Create(t), Op::Edit(t), Op::Approve(t)]);
        }
    }
    v
}

/// [B5] Every write route that can change an ERV record is one of the paths above.
#[tokio::test]
async fn inv_failure_injection_covers_every_write_path() {
    let w = world();
    let all = ops();
    let (mut covered, mut missing) = (0, vec![]);
    for e in w.ts.routes.iter().filter(|e| e.method != "GET") {
        let Some(rest) = e.path.strip_prefix("/api/v1/households/{slug}/") else { continue };
        let parts: Vec<&str> = rest.split('/').collect();
        let t = TYPES.iter().find(|(_, pl)| *pl == parts[0]).map(|(t, _)| *t);
        let has = |o: Op| all.contains(&o);
        let hit = match (e.method.as_str(), t, &parts[1..]) {
            ("POST", Some(t), []) => has(Op::Create(t)),
            ("PATCH", Some(t), ["{id}"]) => has(Op::Edit(t)),
            ("DELETE", Some(t), ["{id}"]) => has(Op::SoftDelete(t)) && has(Op::HardDelete(t)),
            ("POST", Some(t), ["{id}", "restore"]) => has(Op::Restore(t)),
            ("POST", Some(t), ["{id}", "links"]) => has(Op::LinkAdd(t)),
            ("DELETE", Some(t), ["{id}", "links"]) => has(Op::LinkRemove(t)),
            ("POST", None, ["{id}", "done"]) if parts[0] == "drafts" => true,
            ("POST", None, []) if parts[0] == "share" => has(Op::Share),
            ("POST", None, []) if parts[0] == "files" => has(Op::Upload),
            _ => false,
        };
        // The importer has its own, for the run and for accepting: import_safety, inv_failed_import_leaves_nothing.
        // Not records: a draft until it is approved, coach-requests (single-row personal request queue), and the household itself. `/sync` only reads.
        if hit {
            covered += 1;
        } else if t.is_some() || !["drafts", "coach-requests", "members", "invitations", "preferences", "sync", "import"].contains(&parts[0]) {
            missing.push(format!("{} {}", e.method, e.path));
        }
    }
    assert!(missing.is_empty(), "[B5] write routes the failure injection doesn't drive: {missing:?}");
    assert_eq!(covered, 32 * 6 - 2 * 2 + 3, "[B19]");
}

/// [B5]
#[tokio::test(flavor = "multi_thread")]
async fn inv_failed_write_leaves_nothing() {
    // Each worker has its own server, so they run side by side.
    let all = ops();
    let paths = all.len();
    let mut tasks = vec![];
    for part in 0..6 {
        let mine: Vec<Op> = all.iter().copied().skip(part).step_by(6).collect();
        tasks.push(tokio::spawn(async move {
            let w = world();
            let ts = &w.ts;
            let tabs = tables(ts);
            install_injection(ts, &tabs);
            let (mut injected, mut n) = (0, 0);
            for op in mine {
                n += 1;
                let req = prepare(ts, &w, op, n).await;
                arm(ts, i64::MAX / 2);
                let ok = send(ts, &w, &req).await;
                let k_max = disarm(ts, i64::MAX / 2);
                assert!(ok.code() < 300, "[B5] {op:?} failed without injection: {}", said(&ok));
                assert!(k_max >= 1, "[B19] {op:?} made no row writes");
                for k in 1..=k_max {
                    n += 1;
                    let req = prepare(ts, &w, op, n).await;
                    let before = snapshot(ts, &tabs);
                    arm(ts, k);
                    let r = send(ts, &w, &req).await;
                    disarm(ts, k);
                    assert!(r.code() >= 400, "[B5] {op:?} succeeded ({}) although row write {k} of {k_max} failed", r.code());
                    let text = said(&r);
                    assert!(!text.contains("injected") && !text.contains("SQL"), "[B5] {op:?} leaked the database error: {text}");
                    assert!(snapshot(ts, &tabs) == before, "[B5] {op:?}: failing row write {k} of {k_max} left a partial write");
                    injected += 1;
                }
            }
            injected
        }));
    }
    let mut injected = 0;
    for t in tasks {
        injected += t.await.unwrap();
    }
    println!("[B5] {injected} failures injected over {paths} write paths");
    assert!(injected >= paths * 3, "[B19] only {injected} failures were injected");
}
