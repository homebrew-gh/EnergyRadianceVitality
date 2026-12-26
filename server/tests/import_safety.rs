//! The importer when things go wrong, and who may use it (INVARIANTS B3, B5, B11, B14, H6, H8).

mod common;

use common::exports::*;
use common::importing::*;
use common::process::*;
use common::*;
use erv::import::{run, Options};

const DAY: &str = "2024-05-01";
const WORD: &str = "zebrafish-under-glass";

fn small() -> PhoneExportBuilder {
    let mut p = PhoneExportBuilder::new();
    let l = p.link("run-1", "i-1", 12);
    let mut e = lift("lift-1", 5);
    e["workoutLink"] = l;
    p.lift(DAY, e, 10).cardio(DAY, cardio("run-a", 30), 15, 0).body(DAY, body(80.5, T), &[("ph-1", photo(1))]).library(library("orbit", "Orbit Day", T));
    p.deleted_workout("old", T).setting("erv_prefs", "gym_membership", json!(true));
    p
}
fn small_relay() -> RelayExportBuilder {
    let mut r = RelayExportBuilder::new();
    r.lift(DAY, T, lift("lift-1", 6)).lift("2024-06-02", T, lift("web-1", 3)).library(T, "leftover", true, library("left", "Left Over", T));
    r.storage.insert("erv-workout-drafts:npub1x".into(), json!(json!({"d-1": {"id": "d-1", "name": "Draft", "savedAtMs": T * 1000, "segments": []}}).to_string()));
    r
}

/// Send a file in parts of `size`, as the web app does.
async fn upload(ts: &TestServer, who: &Person, bytes: &[u8], size: usize) -> String {
    let base = format!("{API}/import/files");
    let r = ts.post(&base, b(who), &json!({})).await;
    assert_eq!(r.code(), 201, "{}", said(&r));
    let file = id(&r.json);
    for (n, part) in bytes.chunks(size).enumerate() {
        let r = ts.send_bytes("PUT", &format!("{base}/{file}?offset={}", n * size), b(who), Some(part), Some("application/octet-stream")).await;
        assert_eq!(r.code(), 200, "{}", said(&r));
    }
    file
}

#[tokio::test(flavor = "multi_thread")]
async fn upload_dry_run_then_import() {
    let w = importer_world();
    let ts = &w.ts;
    let (p, r) = (upload(ts, &w.owner, &small().zip(), 1000).await, upload(ts, &w.owner, &small_relay().zip(), 3000).await);
    // A part sent twice is harmless; a gap is refused.
    let part = format!("{API}/import/files/{p}");
    assert_eq!(ts.send_bytes("PUT", &format!("{part}?offset=0"), b(&w.owner), Some(&small().zip()[..500]), Some("application/octet-stream")).await.code(), 200);
    assert_eq!(ts.send_bytes("PUT", &format!("{part}?offset=99999999"), b(&w.owner), Some(b"x"), Some("application/octet-stream")).await.code(), 400);
    // Nobody else can add to it or import it.
    for who in [&w.member, &w.reader, &w.stranger, &w.admin] {
        assert_eq!(ts.send_bytes("PUT", &format!("{part}?offset=0"), b(who), Some(b"x"), Some("application/octet-stream")).await.code(), 404);
        assert_eq!(ts.post(&format!("{API}/import/runs"), b(who), &json!({"phone": p})).await.code(), 404);
    }
    let skip = ["import_runs", "auth_tokens"];
    let before = (dump(ts, &skip), tree(ts, "files"));
    let say = json!({"phone": p, "relay": r, "dry_run": true});
    let dry = ts.post(&format!("{API}/import/runs"), b(&w.owner), &say).await;
    assert_eq!((dry.code(), &dry.json["status"], &dry.json["dry_run"]), (200, &json!("ok"), &json!(true)), "{}", said(&dry));
    assert_eq!((dump(ts, &skip), tree(ts, "files")), before, "a dry run changed something");
    assert_eq!(tree(ts, "staging").len(), 2, "only the uploads are left: {:?}", tree(ts, "staging"));
    let real = ts.post(&format!("{API}/import/runs"), b(&w.owner), &json!({"phone": p, "relay": r})).await;
    assert_eq!(real.code(), 200, "{}", said(&real));
    for k in ["types", "relay_types", "rows", "lists", "totals", "other"] {
        assert_eq!(real.json[k], dry.json[k], "a dry run says what the real one does: {k}");
    }
    assert!(tree(ts, "staging").is_empty(), "[H8] {:?}", tree(ts, "staging"));
    // The report can be read again, by its owner.
    let runs = format!("{API}/import/runs");
    let list = ts.get(&runs, b(&w.owner)).await.json["runs"].clone();
    assert_eq!((list[0]["dry_run"].clone(), list[1]["dry_run"].clone()), (json!(false), json!(true)));
    let one = format!("{runs}/{}", real.json["run_id"].as_str().unwrap());
    assert_eq!(ts.get(&one, b(&w.owner)).await.json["report"], real.json);
    assert_eq!(ts.get(&one, b(&w.member)).await.code(), 404);
    assert_eq!(ts.get(&runs, b(&w.member)).await.json, json!({"runs": []}));
    // The draft is in the workout builder.
    let d = ts.get(&format!("{API}/drafts"), b(&w.owner)).await;
    assert!(d.json.to_string().contains("importer:erv"), "{}", d.json);
}

/// [B6] No key of any kind reaches an import route.
#[tokio::test(flavor = "multi_thread")]
async fn no_token_can_import() {
    let w = importer_world();
    let (key, _) = w.ts.mint(&w.owner, "api", &["read", "draft", "write"], &[], &["private", "household"]);
    for (m, p) in [("POST", "import/files"), ("POST", "import/runs"), ("GET", "import/runs"), ("GET", "import/items?outcome=deleted"), ("POST", "import/items/accept")] {
        let body = json!({});
        let r = w.ts.send(m, &format!("{API}/{p}"), Cred::Bearer(&key), (m == "POST").then_some(&body)).await;
        assert!(r.code() == 403 || r.code() == 404 || r.code() == 401, "[B6] {m} {p}: {}", said(&r));
    }
}

/// [B3] Two members with the same app ids each get their own, and learn nothing of each other.
#[tokio::test(flavor = "multi_thread")]
async fn two_members_import_the_same_ids() {
    let w = importer_world();
    both(&w, &small(), None).await;
    let mut p = small();
    p.pubkey = None;
    let f = files(&p.zip(), None);
    let rep = run(&w.ts.state, &caller(&w.member), "home", &f.phone, None, Options::default()).await.unwrap();
    assert_eq!((&rep["status"], &rep["phone"]["key_known"], &rep["lists"]["changed_since_import"]), (&json!("ok"), &json!(false), &json!([])), "[B3]");
    for t in ["weight_workouts", "cardio_sessions", "body_days", "workouts", "workout_runs"] {
        assert_eq!(w.ts.count(&format!("SELECT count(DISTINCT owner_user_id) FROM {t}")), 2, "[B3] {t}");
        assert_eq!(w.ts.count(&format!("SELECT count(*) FROM {t} WHERE visibility <> 'private'")), 0, "[H6] {t}");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn refusals_write_nothing() {
    let w = importer_world();
    let (p, r) = (small(), small_relay());
    let before = (dump(&w.ts, &["import_runs"]), tree(&w.ts, "files"), tree(&w.ts, "staging"));
    let mut wrong = small();
    wrong.pubkey = Some("cd".repeat(32));
    let mut stranger = small_relay();
    stranger.keys = nostr::Keys::parse(&"02".repeat(32)).unwrap();
    let edited = |f: fn(String) -> String| {
        let mut parts = small_relay().parts();
        let i = parts.iter().position(|p| p.0 == "records.json").unwrap();
        parts[i].1 = f(String::from_utf8(parts[i].1.clone()).unwrap()).into_bytes();
        pack(common::zips::How::Store, &parts)
    };
    let cut = |z: Vec<u8>| z[..z.len() - 40].to_vec();
    type Case = (&'static str, Vec<u8>, Option<Vec<u8>>);
    let cases: Vec<Case> = vec![
        ("another person's phone", wrong.zip(), None),
        ("another person's relays", p.zip(), Some(stranger.zip())),
        ("a phone file cut short", cut(p.zip()), None),
        ("a relay file cut short", p.zip(), Some(cut(r.zip()))),
        ("the two swapped", r.zip(), Some(p.zip())),
        ("a record moved to another address", p.zip(), Some(edited(|s| s.replacen("erv/weight/2024-06-02/session/web-1", "erv/weight/2024-06-03/session/web-1", 1)))),
        ("a record with another time", p.zip(), Some(edited(|s| s.replacen("\"created_at\":1714564800", "\"created_at\":1714564801", 1)))),
        ("a record that says it is live and isn't", p.zip(), Some(edited(|s| s.replacen("\"status\":\"live\"", "\"status\":\"alive\"", 1)))),
    ];
    for (what, a, b) in cases {
        let got = go(&w, &files(&a, b.as_deref()), Options::default()).await;
        assert!(got.is_err(), "{what}");
    }
    // Incomplete files are named, and taken only when told to.
    let mut short = small();
    short.complete = Some(vec!["body photo x: missing".into()]);
    let mut short_relay = small_relay();
    short_relay.complete = false;
    for (a, b, accept) in [(short.zip(), r.zip(), "relay"), (p.zip(), short_relay.zip(), "phone")] {
        let rep = go(&w, &files(&a, Some(&b)), Options { dry: false, accept_incomplete: vec![accept.into()] }).await.unwrap();
        assert_eq!((&rep["status"], &rep["why"]), (&json!("refused"), &json!("incomplete")));
    }
    assert_eq!((dump(&w.ts, &["import_runs"]), tree(&w.ts, "files"), tree(&w.ts, "staging")), before, "a refusal left something");
    let all = Options { dry: false, accept_incomplete: vec!["phone".into(), "relay".into()] };
    let rep = go(&w, &files(&short.zip(), Some(&short_relay.zip())), all).await.unwrap();
    assert_eq!((&rep["status"], &rep["phone"]["problems"]), (&json!("ok"), &json!(["body photo x: missing"])));
}

/// [B5] A database that fails at any one write leaves nothing: no row, no file, no folder.
#[tokio::test(flavor = "multi_thread")]
async fn inv_failed_import_leaves_nothing() {
    let w = importer_world();
    let ts = &w.ts;
    let mut more = small();
    for n in 0..6 {
        more.lift("2024-05-07", lift(&format!("more-{n}"), n), n as usize);
    }
    let f = files(&more.zip(), Some(&small_relay().zip()));
    ts.sql(|c| {
        c.execute_batch("CREATE TABLE _inject (armed INTEGER NOT NULL, n INTEGER NOT NULL); INSERT INTO _inject VALUES (0, 0);").unwrap();
        let names: Vec<String> = c.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND sql NOT LIKE '%VIRTUAL%' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '%fts%' AND name NOT IN ('_inject', 'auth_tokens', 'schema_migrations')").unwrap().query_map([], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        for t in names {
            for op in ["INSERT", "UPDATE", "DELETE"] {
                c.execute_batch(&format!("CREATE TRIGGER inj_{t}_{op} AFTER {op} ON {t} WHEN (SELECT armed FROM _inject) = 1 BEGIN UPDATE _inject SET n = n - 1; SELECT RAISE(ABORT, 'injected failure') WHERE (SELECT n FROM _inject) = 0; END;")).unwrap();
            }
        }
    });
    let state = || (dump(ts, &["_inject", "auth_tokens"]), tree(ts, "files"), tree(ts, "staging"));
    let arm = |n: i64| ts.sql(|c| c.execute("UPDATE _inject SET armed = (?1 > 0), n = ?1", [n]).unwrap());
    let before = state();
    let mut k = 0;
    loop {
        k += 1;
        arm(k);
        let r = go(&w, &f, Options::default()).await;
        arm(0);
        if r.is_ok() {
            break;
        }
        assert_eq!(state(), before, "[B5] failing write {k} left something");
    }
    // The same for accepting what it held back.
    let before = state();
    let mut a = 0;
    loop {
        a += 1;
        arm(a);
        let r = ts.post(&format!("{API}/import/items/accept"), b(&w.owner), &json!({"record_type": "workout"})).await;
        arm(0);
        if r.code() == 200 {
            break;
        }
        assert!(r.code() >= 409 && state() == before, "[B5] failing write {a}: {}", said(&r));
    }
    println!("[B5] {} failures injected into an import, {} into accepting", k - 1, a - 1);
    assert!(k > 40 && a > 3, "[B19] only {k} and {a}");
}

/// [B1] Another person's import, upload and kept entries answer as if they weren't there.
#[tokio::test(flavor = "multi_thread")]
async fn others_imports_look_missing() {
    let w = importer_world();
    let ts = &w.ts;
    let rep = both(&w, &small(), Some(&small_relay())).await;
    let file = upload(ts, &w.owner, b"some bytes", 100).await;
    let none = homebrew_server::util::new_id();
    let mut n = 0;
    for who in [&w.member, &w.reader, &w.stranger, &w.admin] {
        for (m, theirs, missing) in [
            ("GET", format!("{API}/import/runs/{}", rep["run_id"].as_str().unwrap()), format!("{API}/import/runs/{none}")),
            ("PUT", format!("{API}/import/files/{file}?offset=0"), format!("{API}/import/files/{none}?offset=0")),
        ] {
            let ask = |p: String| async move { ts.send_bytes(m, &p, b(who), (m == "PUT").then_some(b"x"), (m == "PUT").then_some("application/octet-stream")).await };
            let (x, y) = (ask(theirs).await, ask(missing).await);
            assert_eq!((x.code(), &x.body), (404, &y.body), "[B1] {m}");
            assert_eq!(y.code(), 404);
            n += 1;
        }
        let runs = json!({"phone": file});
        let (x, y) = (ts.post(&format!("{API}/import/runs"), b(who), &runs).await, ts.post(&format!("{API}/import/runs"), b(who), &json!({"phone": none})).await);
        assert_eq!((x.code(), &x.body), (404, &y.body), "[B1]");
        let accept = |id: &str| json!({"record_type": "workout", "app_id": id});
        let (x, y) = (ts.post(&format!("{API}/import/items/accept"), b(who), &accept("left")).await, ts.post(&format!("{API}/import/items/accept"), b(who), &accept("nothing")).await);
        assert_eq!((x.code(), &x.body), (404, &y.body), "[B1]");
    }
    assert_eq!(n, 8);
}

/// [H8] What a crash leaves is gone before the server answers again.
#[tokio::test(flavor = "multi_thread")]
async fn import_staging_is_cleaned() {
    let w = importer_world();
    both(&w, &small(), Some(&small_relay())).await;
    let kept: String = w.ts.sql(|c| c.query_row("SELECT sha256 FROM files LIMIT 1", [], |r| r.get(0)).unwrap());
    let lost = sha(b"lost");
    let root = w.ts.dir.path().to_path_buf();
    let at = |h: &str| root.join("files").join(&h[..2]).join(&h[2..4]).join(h);
    std::fs::create_dir_all(at(&lost).parent().unwrap()).unwrap();
    std::fs::write(at(&lost), b"lost").unwrap();
    let run = root.join("staging/import-dead");
    std::fs::create_dir(&run).unwrap();
    std::fs::write(run.join("journal"), format!("{kept}\n{lost}\n../../../etc/passwd\n")).unwrap();
    std::fs::write(run.join(format!("detail-{lost}")), b"x").unwrap();
    std::fs::write(root.join("staging/upload-1"), b"x").unwrap();
    // An upload from two days ago, and one from today.
    let (old, new) = (root.join("staging/part-a-1"), root.join("staging/part-a-2"));
    std::fs::write(&old, b"x").unwrap();
    std::fs::write(&new, b"x").unwrap();
    std::fs::File::options().write(true).open(&old).unwrap().set_modified(std::time::SystemTime::now() - std::time::Duration::from_secs(2 * 86400)).unwrap();
    let ts = w.ts.restart(erv::app()).map_err(|e| e.0).unwrap();
    assert_eq!(tree(&ts, "staging"), [new.display().to_string()], "[H8]");
    assert!(at(&kept).exists() && !at(&lost).exists(), "[H8] a crashed run's own files go, the rest stay");
}

/// [B14] Addresses in the files are data. The import runs in the real binary, and a listener that
/// every address points at hears nothing.
#[tokio::test(flavor = "multi_thread")]
async fn inv_import_makes_no_requests() {
    for f in ["mod", "map", "phone", "relay", "routes", "settle", "summary", "walk", "zip"] {
        let src = std::fs::read_to_string(format!("{}/src/import/{f}.rs", env!("CARGO_MANIFEST_DIR"))).unwrap();
        for word in ["outbound", "reqwest", "TcpStream", "UdpSocket", "lookup_host", "Command"] {
            assert!(!src.replace("AppCommand", "").contains(word), "[B14] {f}.rs uses {word}");
        }
    }
    let ear = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    ear.set_nonblocking(true).unwrap();
    let to = format!("http://{}/x", ear.local_addr().unwrap());
    let mut p = small();
    p.pubkey = None;
    let mut c = cardio("mapped", 5);
    c["routeImageUrl"] = json!(to);
    p.cardio(DAY, c, 0, 0).setting("erv_prefs", "local_profile_picture_url_v1", json!(to));
    let (tmp, ..) = bootstrapped().await;
    let f = files(&p.zip(), None);
    let jobs = || -> Vec<String> {
        let c = rusqlite::Connection::open(tmp.path().join("erv.db")).unwrap();
        let mut st = c.prepare("SELECT kind FROM jobs ORDER BY kind").unwrap();
        let v = st.query_map([], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        v
    };
    let before = jobs();
    let args = ["import", "--data", tmp.path().to_str().unwrap(), "--household", "home", "--user", "olive", "--phone", f.phone.to_str().unwrap()];
    let (ok, out) = cli(&[&args[..], &["--dry-run=yes"]].concat(), None);
    assert!(ok && out.contains("Nothing was written") && out.contains("GPS routes: 1 with 15 points in the export, 1 with 15 points stored"), "{out}");
    let (ok, out) = cli(&args, None);
    assert!(ok, "{out}");
    let c = rusqlite::Connection::open(tmp.path().join("erv.db")).unwrap();
    assert_eq!(c.query_row("SELECT count(*) FROM cardio_sessions WHERE route_image_url = ?1", [&to], |r| r.get::<_, i64>(0)).unwrap(), 1);
    assert_eq!(jobs(), before, "[B14] an import queued a job");
    assert!(ear.accept().is_err(), "[B14] the import made a request");
    check(tmp.path().to_str().unwrap());
    let (ok, out) = cli(&[&args[..5], &["--user", "nobody", "--phone", "x"]].concat(), None);
    assert!(!ok, "{out}");
}

/// [H8] The report, the runs and the log name entries by place, and never say what is in one.
#[tokio::test(flavor = "multi_thread")]
async fn import_says_nothing_of_the_content() {
    let (tmp, _, sess) = bootstrapped().await;
    let d = tmp.path().to_str().unwrap().to_string();
    let logs = TempDir::new("logs");
    let log = logs.path().join("log.txt");
    let (child, h) = serve_logging(&d, "info,erv=trace,homebrew_server=trace,tower_http=trace", std::fs::File::create(&log).unwrap()).await;
    let mut p = PhoneExportBuilder::new();
    p.pubkey = None;
    let mut e = lift("lift-1", 5);
    e["notes"] = json!(WORD);
    e["oddKey"] = json!(WORD);
    p.lift(DAY, e, 10).lift(WORD, lift("bad", 5), 3).library(library("long", &WORD.repeat(300), T)).body(DAY, body(76543.25, T), &[("ph-1", photo(1))]);
    p.unreadable.push(("erv_stretching", "__unreadable_1", format!("{{{WORD}")));
    let mut said = vec![];
    for (bytes, phone) in [(p.zip(), true), (p.zip()[..900].to_vec(), false), (p.zip_with(|m| m["gps"]["points"] = json!(3)), true)] {
        let base = format!("{API}/import");
        let file = id(&h.req("POST", &format!("{base}/files"), Some(&sess), Some(&json!({}))).await.unwrap().1);
        assert_eq!(h.put(&format!("{base}/files/{file}?offset=0"), &sess, &bytes).await.unwrap().0, 200);
        let (code, rep) = h.req("POST", &format!("{base}/runs"), Some(&sess), Some(&json!({"phone": file}))).await.unwrap();
        assert_eq!(code, if phone { 200 } else { 400 }, "{rep}");
        said.push(rep.to_string());
        if phone {
            said.push(erv::import::summary::text(&rep));
        }
    }
    said.push(h.req("GET", &format!("{API}/import/runs"), Some(&sess), None).await.unwrap().1.to_string());
    let (_, l) = h.req("GET", &format!("{API}/import/runs"), Some(&sess), None).await.unwrap();
    assert_eq!(l["runs"].as_array().unwrap().len(), 2);
    stop(child);
    said.push(std::fs::read_to_string(&log).unwrap());
    for s in &said {
        for m in [WORD, "76543", "\"bpm\"", "moon-press", &sha(&photo(1))] {
            assert!(!s.contains(m), "[H8] {m} is in {}", s.lines().find(|l| l.contains(m)).unwrap_or("").chars().take(600).collect::<String>());
        }
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn one_import_at_a_time() {
    let w = importer_world();
    let f = files(&small().zip(), Some(&small_relay().zip()));
    let many = (0..6).map(|_| go(&w, &f, Options::default()));
    let got = futures(many.collect()).await;
    assert!(got.iter().any(|r| r.is_ok()));
    assert!(got.iter().all(|r| match r { Ok(v) => v["status"] == "ok", Err(e) => matches!(e, homebrew_server::ApiError::Conflict) }));
    assert_eq!(w.ts.count("SELECT count(*) FROM weight_workouts"), 2);
}

async fn futures<T>(mut fs: Vec<impl std::future::Future<Output = T>>) -> Vec<T> {
    // All of them at once, without a crate for it.
    let mut pinned: Vec<_> = fs.drain(..).map(Box::pin).collect();
    let mut out: Vec<Option<T>> = pinned.iter().map(|_| None).collect();
    std::future::poll_fn(|cx| {
        for (f, o) in pinned.iter_mut().zip(&mut out) {
            if o.is_none() {
                if let std::task::Poll::Ready(v) = f.as_mut().poll(cx) {
                    *o = Some(v);
                }
            }
        }
        if out.iter().all(Option::is_some) { std::task::Poll::Ready(()) } else { std::task::Poll::Pending }
    })
    .await;
    out.into_iter().flatten().collect()
}
