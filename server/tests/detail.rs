//! GPS, heart rate and photo files (SCHEMA §2.4, §2.6, §3.2; H2, H6, H7, H9).

mod common;
use common::*;

fn file<'a>(rec: &'a Value, role: &str) -> &'a Value {
    rec["files"].as_array().unwrap_or_else(|| panic!("no files in {rec}")).iter().find(|f| f["role"] == json!(role)).unwrap_or_else(|| panic!("no {role} in {rec}"))
}

#[tokio::test]
async fn detail_is_checked_counted_and_comes_back() {
    let w = world();
    let ts = &w.ts;
    let (i, v) = session_with_detail(ts, &w.owner, "home", 1, 3000).await;
    for (role, content) in [("gps", gps(3000, 1)), ("heart_rate", hr(3000, 1))] {
        let f = file(&v, role);
        assert_eq!((&f["status"], &f["item_count"], &f["content_sha256"]), (&json!("stored"), &json!(3000), &json!(sha(&content))), "{role}");
        assert_eq!((&f["first_utc"], &f["last_utc"]), (&json!("2024-05-01T12:00:00.000Z"), &json!("2024-05-01T12:49:59.000Z")), "{role}");
        let items = f["preview"].as_array().unwrap();
        assert!((150..=200).contains(&items.len()), "{role}: {} preview points", items.len());
        let r = ts.get(&format!("{}/files/{}", url("home", "cardio_session", &i), id(f)), b(&w.owner)).await;
        assert_eq!(r.code(), 200);
        let mut back = vec![];
        std::io::Read::read_to_end(&mut flate2::read::GzDecoder::new(&r.body[..]), &mut back).unwrap();
        assert!(back == content, "{role}: the stored recording differs from what was sent");
        assert_eq!(r.headers["cache-control"], "private, no-store");
    }
    // The preview's ends are the route's ends.
    let p = file(&v, "gps")["preview"].as_array().unwrap().clone();
    let full: Value = serde_json::from_slice(&gps(3000, 1)).unwrap();
    for (at, k) in [(&p[0], 0), (&p[p.len() - 1], 2999)] {
        assert!((at[0].as_f64().unwrap() - full["points"][k]["lat"].as_f64().unwrap()).abs() < 1e-5);
    }
}

#[tokio::test]
async fn a_wrong_recording_is_refused() {
    let w = world();
    let ts = &w.ts;
    let good = gps(50, 1);
    let entry = detail(ts, &w.owner, "home", "gps", &good).await;
    let raw = upload(ts, &w.owner, "home", &good).await;
    let not_json = detail(ts, &w.owner, "home", "gps", b"not json").await;
    let no_points = detail(ts, &w.owner, "home", "gps", br#"{"source":"phone_gps"}"#).await;
    let bad_point = detail(ts, &w.owner, "home", "gps", br#"{"points":[{"lat":"x","lon":1}]}"#).await;
    let two = {
        let mut z = gz(&good);
        z.extend(gz(b"more"));
        json!({"role": "gps", "sha256": upload(ts, &w.owner, "home", &z).await, "content_sha256": sha(&good)})
    };
    let theirs = detail(ts, &w.member, "home", "gps", &gps(60, 9)).await;
    let mut wrong_hash = entry.clone();
    wrong_hash["content_sha256"] = json!(sha(b"other"));
    let mut wrong_count = entry.clone();
    wrong_count["item_count"] = json!(49);
    let mut no_content = entry.clone();
    no_content.as_object_mut().unwrap().remove("content_sha256");
    let mut as_hr = entry.clone();
    as_hr["role"] = json!("heart_rate");
    let mut as_photo = entry.clone();
    as_photo["role"] = json!("photo");
    let missing = json!({"role": "gps", "app_id": "x", "status": "missing"});
    let unknown = json!({"role": "gps", "sha256": sha(b"never uploaded"), "content_sha256": sha(b"x")});
    let mut answers = std::collections::BTreeSet::new();
    let cases = [
        ("not gzip", json!({"role": "gps", "sha256": raw, "content_sha256": sha(&good)})),
        ("not json", not_json),
        ("no points", no_points),
        ("a bad point", bad_point),
        ("two parts", two),
        ("someone else's upload", theirs),
        ("wrong hash", wrong_hash),
        ("wrong count", wrong_count),
        ("no content hash", no_content),
        ("a route as heart rate", as_hr),
        ("a route as a photo", as_photo),
        ("a missing route", missing),
        ("never uploaded", unknown),
    ];
    for (what, f) in &cases {
        let mut body = body_for("cardio_session", 1);
        body["files"] = json!([f]);
        let r = ts.post(&format!("{API}/cardio-sessions"), b(&w.owner), &body).await;
        assert_eq!(r.code(), 400, "{what}: {}", said(&r));
        if ["someone else's upload", "never uploaded"].contains(what) {
            answers.insert(said(&r));
        }
    }
    assert_eq!(answers.len(), 1, "[B1] another person's upload is told apart from no upload: {answers:?}");
    // A type without that kind of detail.
    for t in ["weight_workout", "stretch_session", "goal", "body_day"] {
        let mut body = body_for(t, 1);
        body["files"] = json!([entry]);
        assert_eq!(ts.post(&format!("{API}/{}", plural(t)), b(&w.owner), &body).await.code(), 400, "{t}");
    }
    assert_eq!(ts.count("SELECT count(*) FROM record_files") + ts.count("SELECT count(*) FROM cardio_sessions"), 0);
    // And right, it works.
    let mut body = body_for("cardio_session", 1);
    body["files"] = json!([entry]);
    ts.create(b(&w.owner), "home", "cardio-sessions", body).await;
}

/// A small file that unpacks to more than the limit is refused without unpacking all of it.
#[tokio::test]
async fn an_oversized_recording_is_refused() {
    let w = world();
    let mut content = br#"{"points":["#.to_vec();
    content.resize(erv::files::MAX_DETAIL + 10, b' ');
    content.extend(b"]}");
    let entry = detail(&w.ts, &w.owner, "home", "gps", &content).await;
    let mut body = body_for("cardio_session", 1);
    body["files"] = json!([entry]);
    let r = w.ts.post(&format!("{API}/cardio-sessions"), b(&w.owner), &body).await;
    assert_eq!(r.code(), 400, "{}", said(&r));
}

/// [H2]
#[tokio::test]
async fn edit_cannot_drop_files() {
    let w = world();
    let ts = &w.ts;
    let (i, v) = session_with_detail(ts, &w.owner, "home", 1, 100).await;
    let one = url("home", "cardio_session", &i);
    let mut version = 1;
    let echo = v["files"].clone();
    for (what, body) in [
        ("leaves them out", json!({"duration_minutes": 61})),
        ("an empty list", json!({"files": []})),
        ("null", json!({"files": null})),
        ("the list as it was answered", json!({"files": echo})),
        ("one of them", json!({"files": [echo[0]]})),
    ] {
        let mut body = body;
        body["expected_version"] = json!(version);
        let r = ts.patch(&one, b(&w.owner), &body).await;
        assert_eq!(r.code(), 200, "{what}: {}", said(&r));
        assert_eq!(r.json["files"], echo, "[H2] {what}");
        version += 1;
    }
    // Same recording, packed differently: nothing is added.
    let mut e = flate2::write::GzEncoder::new(vec![], flate2::Compression::none());
    std::io::Write::write_all(&mut e, &gps(100, 1)).unwrap();
    let other = upload(ts, &w.owner, "home", &e.finish().unwrap()).await;
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": version, "files": [{"role": "gps", "sha256": other, "content_sha256": sha(&gps(100, 1))}]})).await;
    assert_eq!((r.code(), &r.json["files"]), (200, &echo));
    version += 1;
    // Another is added after them; removing takes its id, and only one of this record's.
    let more = detail(ts, &w.owner, "home", "gps", &gps(40, 7)).await;
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": version, "files": [more]})).await;
    assert_eq!(r.json["files"].as_array().unwrap().len(), 3, "{}", said(&r));
    version += 1;
    let (_, other) = session_with_detail(ts, &w.owner, "home", 2, 10).await;
    for bad in [json!([id(&other["files"][0])]), json!([homebrew_server::util::new_id()]), json!("x"), json!([1])] {
        assert_eq!(ts.patch(&one, b(&w.owner), &json!({"expected_version": version, "remove_files": bad})).await.code(), 400, "{bad}");
    }
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": version, "remove_files": [id(&echo[0])]})).await;
    assert_eq!((r.code(), r.json["files"].as_array().unwrap().len()), (200, 2), "{}", said(&r));
    assert!(r.json["files"].as_array().unwrap().iter().all(|f| f["id"] != echo[0]["id"]));
    // Removing is a change others see: a new version and change number.
    assert_eq!(r.json["version"], json!(version + 1));
    assert_eq!(ts.get(&format!("{one}/files/{}", id(&echo[0])), b(&w.owner)).await.code(), 404);
}

#[tokio::test]
async fn series_is_thinned() {
    let w = world();
    let ts = &w.ts;
    let (i, _) = session_with_detail(ts, &w.owner, "home", 1, 8000).await;
    let one = format!("{}/series", url("home", "cardio_session", &i));
    let full: Value = serde_json::from_slice(&gps(8000, 1)).unwrap();
    for (q, want) in [("role=gps", 1000), ("role=gps&points=5000", 5000), ("role=gps&points=2", 2), ("role=heart_rate&points=300", 300)] {
        for cred in [b(&w.owner), web(&w.owner)] {
            let r = ts.get(&format!("{one}?{q}"), cred).await;
            assert_eq!(r.code(), 200, "{q}: {}", said(&r));
            let items = r.json["items"].as_array().unwrap();
            assert_eq!((items.len(), &r.json["item_count"]), (want, &json!(8000)), "{q}");
            if q.starts_with("role=gps") {
                // First and last are kept, and each is one of the real points, unchanged.
                assert_eq!((&items[0], &items[want - 1]), (&full["points"][0], &full["points"][7999]));
                assert!(items.windows(2).all(|p| p[0]["epochSeconds"].as_i64() < p[1]["epochSeconds"].as_i64()));
            }
        }
    }
    for q in ["", "role=photo", "role=x", "role=gps&points=5001", "role=gps&points=1", "role=gps&points=x"] {
        assert_eq!(ts.get(&format!("{one}?{q}"), b(&w.owner)).await.code(), 400, "{q}");
    }
    // A short one comes whole; a workout without one has none.
    let (short, _) = session_with_detail(ts, &w.owner, "home", 2, 10).await;
    let r = ts.get(&format!("{}/series?role=gps", url("home", "cardio_session", &short)), b(&w.owner)).await;
    assert_eq!(r.json["items"].as_array().unwrap().len(), 10);
    let bare = make(ts, &w.owner, "home", "cardio_session", body_for("cardio_session", 3)).await;
    assert_eq!(ts.get(&format!("{}/series?role=gps", url("home", "cardio_session", &bare)), b(&w.owner)).await.code(), 404);
}

/// [H6]
#[tokio::test]
async fn shared_session_hides_detail() {
    let w = world();
    let ts = &w.ts;
    let mut n = 0;
    for t in ["cardio_session", "weight_workout", "workout_run"] {
        let mut body = body_for(t, 1);
        body["visibility"] = json!("household");
        body["placeName"] = json!("Point Nemo");
        body["files"] = json!([detail(ts, &w.owner, "home", "heart_rate", &hr(60, 3)).await]);
        if t == "cardio_session" {
            body["files"].as_array_mut().unwrap().push(detail(ts, &w.owner, "home", "gps", &gps(60, 3)).await);
            body["route_image_url"] = json!("https://pictures.example/point-nemo.png");
        }
        let v = ts.create(b(&w.owner), "home", plural(t), body).await;
        let one = url("home", t, &id(&v));
        let (_, member_api) = ts.mint(&w.member, "api", &["read"], &["*"], &["private", "household"]);
        for share in [false, true, false] {
            let now = ts.get(&one, b(&w.owner)).await.json;
            if now["share_detail"] != json!(share) {
                let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": now["version"], "share_detail": share})).await;
                assert_eq!(r.code(), 200, "{}", said(&r));
            }
            for (who, cred) in [("member", b(&w.member)), ("member's browser", web(&w.member)), ("reader", b(&w.reader)), ("member's key", Cred::Bearer(&member_api))] {
                // Everywhere the record is shown.
                let list = ts.get(&format!("{API}/{}", plural(t)), cred).await;
                let feed = ts.get(&format!("{API}/changes"), cred).await;
                let by_ref = ts.get(&format!("/api/v1/records/{}", v["ref"].as_str().unwrap()), cred).await;
                let search = ts.get(&format!("{API}/search?q=nemo"), cred).await;
                assert_eq!(search.json["results"], json!([]), "[H6] {who} finds a place");
                for (from, r) in [("get", ts.get(&one, cred).await), ("list", list), ("feed", feed), ("ref", by_ref)] {
                    assert_eq!(r.code(), 200, "{who} {from}: {}", said(&r));
                    let text = String::from_utf8_lossy(&r.body).to_string();
                    assert!(text.contains(&id(&v)), "{who} {from} doesn't show the shared {t}");
                    if share {
                        assert!(text.contains("preview") && text.contains("Nemo"), "[H6] {t} {who} {from}: included but not shown");
                    } else {
                        for secret in ["preview", "content_sha256", "nemo", "Nemo", "-120."] {
                            assert!(!text.contains(secret), "[H6] {t} {who} {from} shows {secret}");
                        }
                    }
                    n += 1;
                }
                for f in v["files"].as_array().unwrap() {
                    let want = if share { 200 } else { 404 };
                    let a = ts.get(&format!("{one}/files/{}", id(f)), cred).await;
                    let s = ts.get(&format!("{one}/series?role={}", f["role"].as_str().unwrap()), cred).await;
                    assert_eq!((a.code(), s.code()), (want, want), "[H6] {t} {who}, share {share}");
                    if !share {
                        let none = ts.get(&format!("{one}/files/{}", homebrew_server::util::new_id()), cred).await;
                        assert_eq!(a.body, none.body, "[B1] a hidden file is told apart from none");
                    }
                    n += 2;
                }
                // Its totals are shown either way.
                let got = ts.get(&one, cred).await.json;
                assert_eq!(got["heart_rate"], v["heart_rate"], "{t}");
            }
        }
    }
    assert!(n >= 3 * 3 * 4 * 6, "[B19] only {n} checks");
}

/// [H7]
#[tokio::test]
async fn photos_only_to_the_owners_phone() {
    let w = world();
    let ts = &w.ts;
    let mut body = body_for("body_day", 1);
    let entry = photo_entry(ts, &w.owner, "home", 1).await;
    body["files"] = json!([entry]);
    let v = ts.create(b(&w.owner), "home", "body-days", body).await;
    let (i, f) = (id(&v), id(&v["files"][0]));
    let one = url("home", "body_day", &i);
    let ok = ts.get(&format!("{one}/files/{f}"), b(&w.owner)).await;
    assert_eq!((ok.code(), &ok.body[..], ok.headers["content-type"].to_str().unwrap()), (200, &photo(1)[..], "image/jpeg"));
    let mint = |p: &Person, kind: &str, scopes: &[&str]| ts.mint(p, kind, scopes, &["*"], &["private", "household"]).1;
    let (api, mcp_tok, peer, theirs) =
        (mint(&w.owner, "api", &["read", "draft", "write"]), mint(&w.owner, "mcp", &["read", "draft"]), mint(&w.owner, "peer_app", &["read", "peer"]), mint(&w.member, "api", &["read"]));
    let none = homebrew_server::util::new_id();
    let mut n = 0;
    for (who, cred) in [
        ("owner's browser", web(&w.owner)),
        ("owner's signed request", Cred::Nip98(&w.owner.keys)),
        ("owner's api key", Cred::Bearer(&api)),
        ("owner's mcp key", Cred::Bearer(&mcp_tok)),
        ("owner's peer key", Cred::Bearer(&peer)),
        ("member", b(&w.member)),
        ("member's key", Cred::Bearer(&theirs)),
        ("admin", b(&w.admin)),
    ] {
        let a = ts.get(&format!("{one}/files/{f}"), cred).await;
        let z = ts.get(&format!("{one}/files/{none}"), cred).await;
        assert_eq!((a.code(), &a.body), (z.code(), &z.body), "[H7] {who} can tell the photo from none");
        assert!([403, 404].contains(&a.code()), "[H7] {who}: {}", a.code());
        assert_eq!(ts.get(&format!("{one}/series?role=photo"), cred).await.code() / 100, 4, "[H7] {who}");
        n += 1;
    }
    assert_eq!(n, 8);
    // Only the phone attaches or removes one.
    let e2 = photo_entry(ts, &w.owner, "home", 2).await;
    for cred in [web(&w.owner), Cred::Bearer(&api)] {
        assert_eq!(ts.patch(&one, cred, &json!({"expected_version": 1, "files": [e2]})).await.code(), 400, "[H7]");
        let a = ts.patch(&one, cred, &json!({"expected_version": 1, "remove_files": [f]})).await;
        let z = ts.patch(&one, cred, &json!({"expected_version": 1, "remove_files": [none]})).await;
        assert_eq!((a.code(), &a.body), (400, &z.body), "[H7]");
    }
    // An edit from the browser leaves them there.
    assert_eq!(ts.patch(&one, web(&w.owner), &json!({"expected_version": 1, "note": "evening"})).await.code(), 200);
    assert_eq!(ts.get(&format!("{one}/files/{f}"), b(&w.owner)).await.code(), 200);
}

/// [H7]
#[tokio::test]
async fn web_app_never_sees_photo_ids() {
    let w = world();
    let ts = &w.ts;
    let mut body = body_for("body_day", 1);
    let entry = photo_entry(ts, &w.owner, "home", 1).await;
    body["files"] = json!([entry, {"role": "photo", "app_id": "photo-lost", "status": "missing"}]);
    let v = ts.create(b(&w.owner), "home", "body-days", body).await;
    assert_eq!(v["files"].as_array().unwrap().len(), 2, "the phone sees both");
    let r#ref = v["ref"].as_str().unwrap();
    let marks = [id(&v["files"][0]), id(&v["files"][1]), entry["sha256"].as_str().unwrap().to_string(), "photo-1".into(), "photo-lost".into()];
    let (_, api) = ts.mint(&w.owner, "api", &["read", "draft", "write"], &["*"], &["private", "household"]);
    let (_, mcp_tok) = ts.mint(&w.owner, "mcp", &["read", "draft"], &["*"], &["private", "household"]);
    let mut n = 0;
    for (who, cred) in [("browser", web(&w.owner)), ("signed request", Cred::Nip98(&w.owner.keys)), ("api key", Cred::Bearer(&api)), ("mcp key", Cred::Bearer(&mcp_tok))] {
        for p in [
            url("home", "body_day", &id(&v)),
            format!("{API}/body-days"),
            format!("{API}/changes"),
            format!("/api/v1/records/{ref}"),
            format!("/api/v1/cards/{ref}"),
            format!("{API}/search?q=morning"),
            format!("{API}/drafts"),
        ] {
            let r = ts.get(&p, cred).await;
            assert_eq!(r.code(), 200, "{who} {p}: {}", said(&r));
            let text = String::from_utf8_lossy(&r.body);
            assert!(marks.iter().all(|m| !text.contains(m.as_str())), "[H7] {who} {p} names a photo");
            if p.contains("body-days") {
                assert!(text.contains(r#""photos_on_phone":2"#) && !text.contains(r#""files""#), "[H7] {who} {p}: {text}");
            }
            n += 1;
        }
    }
    for (tool, args) in [("get", json!({"ref": r#ref})), ("recent_changes", json!({"household": "home"})), ("list_records", json!({"household": "home", "type": "body_day"}))] {
        let (err, text) = mcp(ts, &mcp_tok, tool, args).await;
        assert!(!err && marks.iter().all(|m| !text.contains(m.as_str())), "[H7] mcp {tool}");
        n += 1;
    }
    // Its own answer to an edit, too.
    let r = ts.patch(&url("home", "body_day", &id(&v)), web(&w.owner), &json!({"expected_version": 1, "note": "x"})).await;
    assert_eq!((r.code(), &r.json["photos_on_phone"], r.json.get("files")), (200, &json!(2), None));
    assert_eq!(n, 4 * 7 + 3);
}

/// A photo the phone couldn't read is listed, and filled in when it can (SCHEMA §2.6).
#[tokio::test]
async fn a_missing_photo_is_filled_in() {
    let w = world();
    let ts = &w.ts;
    let mut body = body_for("body_day", 1);
    body["files"] = json!([{"role": "photo", "app_id": "photo-1", "status": "missing"}]);
    let v = ts.create(b(&w.owner), "home", "body-days", body).await;
    assert_eq!((&v["files"][0]["status"], &v["files"][0]["sha256"]), (&json!("missing"), &Value::Null));
    let one = url("home", "body_day", &id(&v));
    let slot = id(&v["files"][0]);
    assert_eq!(ts.get(&format!("{one}/files/{slot}"), b(&w.owner)).await.code(), 404);
    // Saying again that it is missing changes nothing.
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": 1, "files": [{"role": "photo", "app_id": "photo-1", "status": "missing"}]})).await;
    assert_eq!(r.json["files"], v["files"], "{}", said(&r));
    let entry = photo_entry(ts, &w.owner, "home", 1).await;
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": 2, "files": [entry]})).await;
    let files = r.json["files"].as_array().unwrap();
    assert_eq!((files.len(), id(&files[0]), &files[0]["status"]), (1, slot.clone(), &json!("stored")), "{}", said(&r));
    assert_eq!(&ts.get(&format!("{one}/files/{slot}"), b(&w.owner)).await.body[..], &photo(1)[..]);
    // And a phone that says "missing" later doesn't undo it.
    let r = ts.patch(&one, b(&w.owner), &json!({"expected_version": 3, "files": [{"role": "photo", "app_id": "photo-1", "status": "missing"}]})).await;
    assert_eq!(r.json["files"][0]["status"], json!("stored"));
}

/// [H9]
#[tokio::test]
async fn lists_never_open_detail() {
    let w = world();
    let ts = &w.ts;
    let mut ids = vec![];
    for n in 0..5 {
        ids.push(session_with_detail(ts, &w.owner, "home", n, 500).await.0);
    }
    let paths = [
        format!("{API}/cardio-sessions"),
        url("home", "cardio_session", &ids[0]),
        format!("{API}/changes"),
        format!("{API}/search?q=run"),
        format!("/api/v1/cards/erv:cardio_session:{}", ids[0]),
    ];
    let mut before = vec![];
    for p in &paths {
        before.push(ts.get(p, b(&w.owner)).await.body);
    }
    // With every detail file gone, all of them answer exactly as before.
    std::fs::remove_dir_all(ts.dir.path().join("files")).unwrap();
    for (p, want) in paths.iter().zip(&before) {
        let r = ts.get(p, b(&w.owner)).await;
        let (mut now, mut was) = (r.json.clone(), serde_json::from_slice::<Value>(want).unwrap());
        for v in [&mut now, &mut was] {
            // The feed's bookmark differs each time it is given out.
            v.as_object_mut().unwrap().remove("next_cursor");
        }
        assert!(r.code() == 200 && now == was, "[H9] {p} needs a detail file");
    }
    // The nightly copy too.
    homebrew_server::backup::backup_now(&ts.state, "2026-01-01").unwrap();
    assert_eq!(ts.get(&format!("{}/series?role=gps", url("home", "cardio_session", &ids[0])), b(&w.owner)).await.code(), 404);
}

/// Hard-deleting a record lets go of its files, and cleanup then removes the bytes.
#[tokio::test]
async fn hard_delete_lets_go_of_files() {
    let w = world();
    let ts = &w.ts;
    let (i, _) = session_with_detail(ts, &w.owner, "home", 1, 50).await;
    let stored = stored_sha(ts, &i, "gps");
    ts.advance(3 * 86_400);
    ts.enqueue("cleanup", json!({}));
    ts.run_jobs().await;
    assert!(blob(ts, &stored).exists(), "cleanup removed a file a record names");
    assert_eq!(ts.delete(&format!("{}?hard=true", url("home", "cardio_session", &i)), b(&w.owner)).await.code(), 204);
    assert_eq!(ts.count("SELECT count(*) FROM record_files"), 0);
    ts.enqueue("cleanup", json!({}));
    ts.run_jobs().await;
    assert!(!blob(ts, &stored).exists(), "the bytes of a deleted record stay");
}
