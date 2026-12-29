//! [B1] Hidden is the same as missing, over every ERV route, record type and caller kind.

mod common;
use common::*;
use homebrew_server::testkit::{hidden_equals_missing_sweep, HiddenWorld};

async fn same(ts: &TestServer, cred: Cred<'_>, label: &str, m: &str, a: (&str, Option<&Value>), z: (&str, Option<&Value>)) -> usize {
    let x = ts.send(m, a.0, cred, a.1).await;
    let y = ts.send(m, z.0, cred, z.1).await;
    assert_eq!((x.code(), &x.body), (y.code(), &y.body), "[B1] {label}: {m} {} differs from a missing id", a.0);
    1
}

#[tokio::test(flavor = "multi_thread")]
async fn inv_hidden_equals_missing() {
    let w = world();
    let ts = &w.ts;
    // Hidden kind 3: soft-deleted records, shared where they can be.
    let deleted = make_all(ts, &w.owner, "home", true, 2).await;
    for (t, i) in &deleted {
        assert_eq!(ts.delete(&url("home", t, i), b(&w.owner)).await.code(), 204, "delete {t}");
    }
    // Hidden kind 1: another member's private records. Kind 2: another household's.
    let private = make_all(ts, &w.owner, "home", false, 1).await;
    let away = make_all(ts, &w.stranger, "away", true, 1).await;
    assert_eq!((deleted.len(), private.len(), away.len()), (32, 32, 32));
    let mut n = 0;
    for viewer in [&w.member, &w.reader] {
        for set in [&private, &deleted] {
            let hw = HiddenWorld {
                slug: "home".into(),
                other_slug: "away".into(),
                viewer: viewer.clone(),
                owner: w.owner.clone(),
                admin: w.admin.clone(),
                hidden: set.iter().map(|(t, i)| (*t, plural(t), i.clone(), of(&away, t))).collect(),
            };
            n += hidden_equals_missing_sweep(ts, &hw).await;
        }
    }
    // Hidden kind 4: the caller's own shared record through a key that sees only private ones.
    let extra = ts.person("extra", false);
    ts.join(&w.home, &extra, "contributor");
    let visible: Vec<_> = make_all(ts, &extra, "home", true, 3).await.into_iter().filter(|(t, _)| SHAREABLE.contains(t)).collect();
    assert_eq!(visible.len(), 14);
    let missing = homebrew_server::util::new_id();
    let (_, narrow) = ts.mint(&extra, "api", &["read", "draft", "write"], &["*"], &["private"]);
    let (_, peer) = ts.mint(&extra, "peer_app", &["read", "peer"], &["*"], &["private"]);
    for (t, i) in &visible {
        for (label, tok) in [("private-only key", &narrow), ("private-only peer key", &peer)] {
            for p in [format!("{API}/{}/ID", plural(t)), format!("/api/v1/cards/erv:{t}:ID"), format!("/api/v1/records/erv:{t}:ID"), format!("/api/v1/links?ref=erv:{t}:ID")] {
                n += same(ts, Cred::Bearer(tok), label, "GET", (&p.replace("ID", i), None), (&p.replace("ID", &missing), None)).await;
            }
        }
    }
    // ERV's own routes, for every hidden kind and caller. Each hidden record that can hold files has
    // one here, so there is something to give away.
    let photo = photo_entry(ts, &w.owner, "home", 1).await;
    let beat = detail(ts, &w.owner, "home", "heart_rate", &hr(40, 1)).await;
    let mut files = std::collections::HashMap::new();
    for (t, i) in &private {
        if erv::files::roles(t).is_empty() || HISTORY.contains(t) {
            continue;
        }
        let e = if *t == "body_day" { &photo } else { &beat };
        let r = ts.patch(&url("home", t, i), b(&w.owner), &json!({"expected_version": 1, "files": [e]})).await;
        assert_eq!(r.code(), 200, "{t}: {}", said(&r));
        files.insert(*t, id(&r.json["files"][0]));
    }
    assert_eq!(files.len(), 4);
    let callers: Vec<(&str, String)> = vec![
        ("member", w.member.session.clone()),
        ("reader", w.reader.session.clone()),
        ("admin", w.admin.session.clone()),
        ("member api", ts.mint(&w.member, "api", &["read", "draft", "write"], &["*"], &["private", "household"]).1),
        ("member mcp", ts.mint(&w.member, "mcp", &["read", "draft"], &["*"], &["private", "household"]).1),
        ("member peer", ts.mint(&w.member, "peer_app", &["read", "peer"], &["*"], &["private", "household"]).1),
    ];
    for (label, tok) in &callers {
        let cred = Cred::Bearer(tok);
        for (set, slug) in [(&private, "home"), (&away, "away"), (&deleted, "home")] {
            for (t, i) in set {
                let (one, none) = (url(slug, t, i), url(slug, t, &missing));
                if !erv::files::roles(t).is_empty() {
                    let f = files.get(t).unwrap_or(&missing);
                    n += same(ts, cred, label, "GET", (&format!("{one}/files/{f}"), None), (&format!("{none}/files/{missing}"), None)).await;
                    n += same(ts, cred, label, "GET", (&format!("{one}/series?role=heart_rate"), None), (&format!("{none}/series?role=heart_rate"), None)).await;
                }
                let share = |i: &str| json!({"visibility": "household", "ids": [i]});
                n += same(ts, cred, label, "POST", (&format!("{API}/share"), Some(&share(i))), (&format!("{API}/share"), Some(&share(&missing)))).await;
                // An edit that also names a hidden file, or asks to be shared.
                let body = json!({"expected_version": 1, "files": [], "visibility": "household"});
                n += same(ts, cred, label, "PATCH", (&one, Some(&body)), (&none, Some(&body))).await;
                // Naming it in a filter.
                for (pl, key) in [("weight-workouts", "run_id"), ("cardio-sessions", "routine_id"), ("workout-runs", "workout_id"), ("weight-workouts", "exercise_id"), ("standard-results", "standard_id")] {
                    let p = |i: &str| format!("/api/v1/households/{slug}/{pl}?{key}={i}");
                    n += same(ts, cred, label, "GET", (&p(i), None), (&p(&missing), None)).await;
                }
            }
        }
        for q in ["type=equipment&q=moon", "type=equipment"] {
            let r = ts.get(&format!("/api/v1/link-targets?{q}"), cred).await;
            assert!(r.code() == 403 || r.json == json!({"targets": []}), "[B1] {label}: {}", said(&r));
            n += 1;
        }
    }
    // MCP tools answer a hidden record exactly as a missing one.
    let mcp_tok = &callers[4].1;
    for set in [&private, &away, &deleted] {
        for (t, i) in set {
            for tool in ["get", "get_card", "list_links"] {
                let x = mcp(ts, mcp_tok, tool, json!({"ref": format!("erv:{t}:{i}")})).await;
                let y = mcp(ts, mcp_tok, tool, json!({"ref": format!("erv:{t}:{missing}")})).await;
                assert_eq!(x, y, "[B1] mcp {tool} on a hidden {t} differs from a missing one");
                n += 1;
            }
        }
    }
    println!("[B1] {n} comparisons");
    assert!(n >= 10_000, "[B19] the sweep made only {n} comparisons");
}

/// Routes the sweep doesn't drive, each with why it can never touch an ERV record.
const EXCLUDED: &[(&str, &str)] = &[
    ("/api/v1/households/{slug}/members/{user_id}", "household membership, crate auth suite"),
    ("/api/v1/households/{slug}/invitations/{id}", "invitations, crate auth suite"),
    ("/api/v1/households/{slug}/drafts/{id}", "drafts, crate sweep (a draft is not a record until approved)"),
    ("/api/v1/households/{slug}/drafts/{id}/done", "drafts, crate sweep"),
    ("/api/v1/households/{slug}/coach-requests/{id}", "the caller's own coach requests: authoring, coach_requests_and_enriched_training_context"),
    ("/api/v1/households/{slug}/import/files/{id}", "the caller's own uploads: import_safety, others_imports_look_missing"),
    ("/api/v1/households/{slug}/import/runs/{id}", "the caller's own imports: import_safety, others_imports_look_missing"),
    ("/api/v1/auth/tokens/{id}", "the caller's own tokens"),
    ("/api/v1/agents/{id}", "the caller's own agents: agents, an_agent_cannot_give_itself_heart_rate"),
    ("/api/v1/me/devices/{id}", "the caller's own trusted devices"),
    ("/api/v1/me/nostr-keys/{pubkey}", "the caller's own keys"),
    ("/api/v1/me/notifications/channels/{id}", "the caller's own channels"),
    ("/api/v1/me/notifications/channels/{id}/test", "the caller's own channels"),
    ("/api/v1/me/notifications/channels/{id}/verify", "the caller's own channels"),
    ("/api/v1/me/peer-tokens/{id}", "the caller's own peer tokens"),
    ("/api/v1/admin/credentials/{id}", "server credentials, admin only"),
];

#[tokio::test]
async fn inv_sweep_covers_every_route_and_type() {
    let w = world();
    let mut uncovered = vec![];
    let mut driven = 0;
    for e in &w.ts.routes {
        let p = e.path.as_str();
        if p.matches('{').count() == p.matches("{slug}").count() {
            continue;
        }
        if TYPES.iter().any(|(_, pl)| p.contains(&format!("/{pl}/{{id}}"))) || p.contains("{ref}") {
            driven += 1;
        } else if !EXCLUDED.iter().any(|(x, _)| *x == p) {
            uncovered.push(format!("{} {p}", e.method));
        }
    }
    assert!(uncovered.is_empty(), "[B1] routes with an id that the sweep neither drives nor excludes: {uncovered:?}");
    // Read, edit, delete, restore and two for links on each type but the edit of two; files for five,
    // series for four; and the two routes that take a ref.
    assert!(driven >= 32 * 6 - 2 + 5 + 4 + 2, "[B19] the sweep drives only {driven} routes");
    for (x, why) in EXCLUDED {
        assert!(w.ts.routes.iter().any(|e| e.path == *x), "stale exclusion {x} ({why})");
    }
}
