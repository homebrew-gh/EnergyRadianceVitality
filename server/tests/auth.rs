//! [B6] Tokens can't become people, [B7] every route is classified, [B11] cookie writes need Origin
//! and JSON.

mod common;
use common::*;
use homebrew_server::routes::{Access, Scope};
use homebrew_server::testkit::{fill, route_class_sweep, ORIGIN};

/// The routes anyone may call (the crate's). Any other public route is a mistake.
const PUBLIC: &[&str] = &[
    "POST /api/v1/auth/nostr/challenge",
    "POST /api/v1/auth/nostr/verify",
    "POST /api/v1/auth/login",
    "POST /api/v1/auth/logout",
    "POST /api/v1/auth/password-reset",
    "POST /api/v1/auth/password-reset/confirm",
    "POST /api/v1/auth/email-verify/confirm",
    "POST /api/v1/auth/device/authorize",
    "POST /api/v1/auth/device/token",
    "POST /api/v1/invitations/accept",
    "GET /api/v1/health",
    "GET /api/v1/meta",
    "GET /api/v1/openapi.json",
];

/// The types whose detail has a route: (plural, whether `/series` too).
const DETAIL: &[(&str, bool)] = &[("workout-runs", true), ("weight-workouts", true), ("cardio-sessions", true), ("unified-sessions", true), ("body-days", false)];

fn totals(ts: &TestServer) -> Vec<(i64, i64)> {
    ts.sql(|c| TYPES.iter().map(|(t, _)| c.query_row(&format!("SELECT count(*), coalesce(sum(version), 0) FROM {}", table(t)), [], |r| Ok((r.get(0)?, r.get(1)?))).unwrap()).collect())
}

/// [B7]
#[tokio::test]
async fn inv_every_route_classified() {
    let w = world();
    let ts = &w.ts;
    let mut seen = std::collections::HashSet::new();
    for e in &ts.routes {
        let key = format!("{} {}", e.method, e.path);
        assert!(seen.insert(key.clone()), "[B7] {key} is registered twice");
        if matches!(e.access, Access::Public | Access::PublicCookieWrite) {
            assert!(PUBLIC.contains(&key.as_str()), "[B7] {key} is public but not on the public list");
        }
    }
    let class = |key: &str| ts.routes.iter().find(|e| format!("{} {}", e.method, e.path) == key).map(|e| e.access);
    let (read, write) = (Some(Access::Token(Scope::Read)), Some(Access::Token(Scope::Write)));
    for (t, pl) in TYPES {
        for (m, p, want) in [
            ("GET", "", read),
            ("POST", "", write),
            ("GET", "/{id}", read),
            ("PATCH", "/{id}", write),
            ("DELETE", "/{id}", write),
            ("POST", "/{id}/restore", write),
            ("POST", "/{id}/links", write),
            ("DELETE", "/{id}/links", write),
        ] {
            // The old unified records are never made or changed over the API.
            let want = if HISTORY.contains(t) && ((m, p) == ("POST", "") || m == "PATCH") { None } else { want };
            let key = format!("{m} /api/v1/households/{{slug}}/{pl}{p}");
            assert_eq!(class(&key), want, "[B7] {t}: {key}");
        }
        let d = DETAIL.iter().find(|(p, _)| p == pl);
        assert_eq!(class(&format!("GET /api/v1/households/{{slug}}/{pl}/{{id}}/files/{{file_id}}")), d.and(read), "[B7] {t} files");
        assert_eq!(class(&format!("GET /api/v1/households/{{slug}}/{pl}/{{id}}/series")), d.filter(|d| d.1).and(read), "[B7] {t} series");
    }
    // A person's acts: no token reaches them.
    for r in ["POST /api/v1/households/{slug}/sync/match", "GET /api/v1/households/{slug}/sync/counts", "POST /api/v1/households/{slug}/sync/held", "POST /api/v1/households/{slug}/sync/history", "POST /api/v1/households/{slug}/share"] {
        assert_eq!(class(r), Some(Access::Session), "[B7] {r}");
    }
    assert_eq!(class("GET /api/v1/link-targets"), Some(Access::Token(Scope::Peer)), "[B7] another app's key only");
    for (m, p) in [("GET", "/api/v1/nosuch"), ("POST", "/api/v1/households/home/nosuch"), ("DELETE", "/api/v1/households/home/goals"), ("PUT", "/api/v1/households/home/goals/x"), ("POST", "/api/v1/households/home/unified-sessions")] {
        let r = ts.send(m, p, b(&w.owner), Some(&json!({}))).await;
        assert!(r.code() == 404 || r.code() == 405, "[B7] {m} {p} answered {}", r.code());
    }
    // No credential, the wrong kind or a missing scope is refused before any handler, on every route.
    let n = route_class_sweep(ts, "home", &w.member, &w.admin).await;
    println!("[B7] {} routes, {n} checks", ts.routes.len());
    assert!(n >= 800, "[B19] the route-class sweep made only {n} checks");
    assert!(ts.routes.len() >= 32 * 8 + 60, "[B19] only {} routes", ts.routes.len());
}

/// [B6]
#[tokio::test]
async fn inv_tokens_cant_become_people() {
    let w = world();
    let ts = &w.ts;
    let made = make_all(ts, &w.owner, "home", true, 1).await;
    let mint = |kind: &str, scopes: &[&str]| ts.mint(&w.owner, kind, scopes, &["*"], &["private", "household"]).1;
    let (api, mcp_tok, peer) = (mint("api", &["read", "draft", "write"]), mint("mcp", &["read", "draft"]), mint("peer_app", &["read", "peer"]));
    let mut n = 0;
    // No token reaches a session or admin route (accounts, tokens, members, sharing, sync).
    for e in ts.routes.iter().filter(|e| matches!(e.access, Access::Session | Access::Admin)) {
        let path = fill(&e.path, &[("slug", "home")]);
        let body = (e.method != "GET" && e.method != "DELETE").then(|| json!({}));
        for (who, tok) in [("api", &api), ("mcp", &mcp_tok), ("peer_app", &peer)] {
            let r = ts.send(e.method.as_str(), &path, Cred::Bearer(tok), body.as_ref()).await;
            assert!(r.code() == 401 || r.code() == 403, "[B6] a {who} token reached {} {}: {}", e.method, e.path, r.code());
            n += 1;
        }
    }
    // Agents only draft.
    let before = totals(ts);
    for (t, i) in made.iter().filter(|(t, _)| !HISTORY.contains(t)) {
        let one = url("home", t, i);
        for (m, p, body) in [
            ("POST", format!("{API}/{}", plural(t)), Some(body_for(t, 9))),
            ("PATCH", one.clone(), Some(json!({"expected_version": 1, "notes": "x"}))),
            ("DELETE", one.clone(), None),
            ("DELETE", format!("{one}?hard=true"), None),
            ("POST", format!("{one}/restore"), Some(json!({}))),
            ("POST", format!("{one}/links"), Some(json!({"ref": "cypherlog:item:1"}))),
        ] {
            for (who, tok) in [("mcp", &mcp_tok), ("peer_app", &peer)] {
                let r = ts.send(m, &p, Cred::Bearer(tok), body.as_ref()).await;
                assert_eq!(r.code(), 403, "[B6] a {who} token {m} {p}: {}", said(&r));
                n += 1;
            }
        }
        let r = ts.post(&format!("{API}/drafts"), Cred::Bearer(&mcp_tok), &json!({"record_type": t, "content": body_for(t, 10)})).await;
        assert_eq!(r.code(), 201, "[B6] mcp draft {t}: {}", said(&r));
        // A key sees only its own drafts, so another key's isn't there for it.
        for (tok, want) in [(&mcp_tok, 403), (&peer, 403), (&api, 404)] {
            let r = ts.post(&format!("{API}/drafts/{}/done", id(&r.json)), Cred::Bearer(tok), &json!({})).await;
            assert_eq!(r.code(), want, "[B6] a token approved a {t} draft: {}", said(&r));
        }
        n += 4;
    }
    // An agent can't reach a file through a draft either.
    let entry = photo_entry(ts, &w.owner, "home", 1).await;
    let r = ts.post(&format!("{API}/drafts"), Cred::Bearer(&mcp_tok), &json!({"record_type": "body_day", "content": {"date": "2031-01-01", "files": [entry]}})).await;
    if r.code() == 201 {
        let r = ts.post(&format!("{API}/drafts/{}/done", id(&r.json)), web(&w.owner), &json!({})).await;
        assert_eq!(r.code(), 400, "[H7] a photo came in through an agent's draft: {}", said(&r));
    }
    assert_eq!(totals(ts), before, "[B6] an agent token changed a record");
    let list = ts.post("/mcp", Cred::Bearer(&mcp_tok), &json!({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})).await;
    for t in list.json["result"]["tools"].as_array().unwrap() {
        let t = t["name"].as_str().unwrap();
        assert!(t == "create_draft" || !["create", "update", "edit", "set", "delete", "remove", "approve", "share"].iter().any(|v| t.starts_with(v)), "[B6] MCP offers a writing tool {t}");
    }
    // An api key with write can write: the refusals above are about the kind, not the setup.
    assert_eq!(ts.post(&format!("{API}/goals"), Cred::Bearer(&api), &body_for("goal", 3)).await.code(), 201);
    println!("[B6] {n} checks");
    assert!(n >= 30 * 16 + 50, "[B19] only {n} token checks ran");
}

/// [B11]
#[tokio::test]
async fn inv_cookie_writes_need_origin() {
    let w = world();
    let ts = &w.ts;
    let made = make_all(ts, &w.owner, "home", true, 1).await;
    let ck = format!("{}={}", ts.state.cfg.session_cookie(), w.owner.session);
    let before = totals(ts);
    let json_type = ("content-type", "application/json");
    let bad: [(&str, Vec<(&str, &str)>); 5] = [
        ("no Origin", vec![json_type]),
        ("a foreign Origin", vec![json_type, ("origin", "https://evil.example")]),
        ("Origin null", vec![json_type, ("origin", "null")]),
        ("text/plain", vec![("content-type", "text/plain"), ("origin", ORIGIN)]),
        ("a form", vec![("content-type", "application/x-www-form-urlencoded"), ("origin", ORIGIN)]),
    ];
    let mut routes: Vec<(&str, String, Value)> = vec![];
    for (t, i) in &made {
        let one = url("home", t, i);
        if !HISTORY.contains(t) {
            routes.push(("POST", format!("{API}/{}", plural(t)), body_for(t, 5)));
            routes.push(("PATCH", one.clone(), json!({"expected_version": 1, "notes": "x"})));
        }
        routes.push(("DELETE", one.clone(), json!({})));
        routes.push(("POST", format!("{one}/restore"), json!({})));
        routes.push(("POST", format!("{one}/links"), json!({"ref": "cypherlog:item:1"})));
        routes.push(("DELETE", format!("{one}/links?ref=cypherlog:item:1"), json!({})));
    }
    routes.push(("POST", format!("{API}/share"), json!({"visibility": "private", "types": ["workout"]})));
    routes.push(("POST", format!("{API}/sync/match"), json!({"type": "goal", "app_ids": []})));
    routes.push(("POST", format!("{API}/sync/held"), json!({"files": []})));
    routes.push(("POST", format!("{API}/sync/history"), json!({"type": "unified_routine", "record": {}})));
    for p in ["import/files", "import/runs", "import/items/accept"] {
        routes.push(("POST", format!("{API}/{p}"), json!({})));
    }
    let mut n = 0;
    for (m, p, body) in &routes {
        let bytes = body.to_string();
        for (what, hs) in &bad {
            let mut headers = vec![("cookie", ck.as_str())];
            headers.extend(hs);
            let r = ts.send_with(m, p, &headers, Some(bytes.as_bytes())).await;
            assert_eq!(r.code(), 403, "[B11] a cookie {m} {p} with {what} answered {}", r.code());
            n += 1;
        }
    }
    for (what, origin) in [("no Origin", None), ("a foreign Origin", Some("https://evil.example")), ("Origin null", Some("null"))] {
        let mut headers = vec![("cookie", ck.as_str()), ("content-type", "application/octet-stream")];
        headers.extend(origin.map(|o| ("origin", o)));
        for (m, p) in [("POST", "files"), ("PUT", "import/files/01890000-0000-7000-8000-000000000000?offset=0")] {
            let r = ts.send_with(m, &format!("{API}/{p}"), &headers, Some(b"bytes")).await;
            assert_eq!(r.code(), 403, "[B11] a cookie {m} {p} with {what} answered {}", r.code());
            n += 1;
        }
    }
    assert_eq!(ts.count("SELECT count(*) FROM files"), 0, "[B11] a refused upload stored a file");
    assert_eq!(totals(ts), before, "[B11] a refused cookie write changed a record");
    let r = ts.send_with("POST", &format!("{API}/goals"), &[("cookie", &ck), json_type, ("origin", ORIGIN)], Some(body_for("goal", 2).to_string().as_bytes())).await;
    assert_eq!(r.code(), 201);
    println!("[B11] {n} cookie writes refused");
    assert!(n >= 188 * 5, "[B19] only {n} cookie writes were tried");
}
