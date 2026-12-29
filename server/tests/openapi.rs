//! `docs/openapi.json` lists every route with its credential, and fails when it and the server's
//! routes drift (B §6, SCHEMA §3). After changing routes, rewrite it with:
//! `ERV_WRITE_OPENAPI=1 cargo test --test openapi`.

mod common;
use common::*;
use homebrew_server::testkit::{openapi_doc, openapi_drift};

fn type_of(plural: &str) -> Option<&'static str> {
    TYPES.iter().find(|(_, p)| *p == plural).map(|(t, _)| *t)
}

/// A one-line summary for each route.
fn describe(m: &str, path: &str) -> String {
    let rest = path.trim_start_matches("/api/v1");
    let parts: Vec<&str> = rest.trim_start_matches('/').split('/').collect();
    if parts.first() == Some(&"households") && parts.len() >= 3 {
        if let Some(t) = type_of(parts[2]) {
            let t = t.replace('_', " ");
            return match (m, &parts[3..]) {
                ("GET", []) => format!("List {}, with the type's filters and paging", parts[2].replace('-', " ")),
                ("POST", []) => format!("Create a {t} (a repeated external_id returns the existing one)"),
                ("GET", ["{id}"]) => format!("Read a {t}"),
                ("PATCH", ["{id}"]) => format!("Edit a {t}; expected_version must match, else 409"),
                ("DELETE", ["{id}"]) => format!("Delete a {t}: soft by default, ?hard=true removes it for good (people only)"),
                ("POST", ["{id}", "restore"]) => format!("Restore a soft-deleted {t}"),
                ("POST", ["{id}", "links"]) => format!("Link a {t} to another record"),
                ("DELETE", ["{id}", "links"]) => format!("Remove a link from a {t}"),
                ("GET", ["{id}", "files", "{file_id}"]) => format!("One of a {t}'s files, to those who may open it"),
                ("GET", ["{id}", "series"]) => format!("A {t}'s route or heart rate as JSON (?role=gps or heart_rate), thinned to ?points (default 1000, at most 5000)"),
                _ => format!("{m} {path}"),
            };
        }
    }
    let known: &[(&str, &str, &str)] = &[
        ("GET", "/health", "Liveness"),
        ("GET", "/households", "The caller's households"),
        ("POST", "/households", "Create a household"),
        ("GET", "/households/{slug}/members", "A household's members and roles"),
        ("PATCH", "/households/{slug}/members/{user_id}", "Change a member's role (owner only)"),
        ("DELETE", "/households/{slug}/members/{user_id}", "Remove a member, or leave"),
        ("GET", "/households/{slug}/invitations", "Open invitations (owner only)"),
        ("POST", "/households/{slug}/invitations", "Invite someone (owner only)"),
        ("DELETE", "/households/{slug}/invitations/{id}", "Withdraw an invitation"),
        ("POST", "/invitations/accept", "Accept an invitation"),
        ("GET", "/households/{slug}/preferences", "The household's shared settings"),
        ("PUT", "/households/{slug}/preferences", "Replace the household's shared settings"),
        ("POST", "/auth/nostr/challenge", "A sign-in challenge for a Nostr key"),
        ("POST", "/auth/nostr/verify", "Sign in with a signed Nostr challenge"),
        ("POST", "/auth/login", "Sign in with a password"),
        ("POST", "/auth/logout", "Sign out"),
        ("POST", "/auth/password-reset", "Ask for a password reset email (always the same answer)"),
        ("POST", "/auth/password-reset/confirm", "Set a new password from a reset link"),
        ("POST", "/auth/email-verify/confirm", "Confirm an email address"),
        ("POST", "/auth/device/authorize", "Start pairing a device"),
        ("POST", "/auth/device/approve", "Approve a device pairing (signed in)"),
        ("POST", "/auth/device/token", "A paired device collects its token"),
        ("GET", "/auth/tokens", "The caller's API, MCP and peer tokens"),
        ("POST", "/auth/tokens", "Mint a token"),
        ("PATCH", "/auth/tokens/{id}", "Rename or narrow a token"),
        ("DELETE", "/auth/tokens/{id}", "Revoke a token"),
        ("GET", "/me/profile", "The caller's profile"),
        ("PATCH", "/me/profile", "Edit the caller's profile (credential changes need step-up)"),
        ("GET", "/me/nostr-keys", "The caller's Nostr keys"),
        ("POST", "/me/nostr-keys", "Add a Nostr key (step-up)"),
        ("DELETE", "/me/nostr-keys/{pubkey}", "Remove a Nostr key (step-up)"),
        ("GET", "/me/devices", "Trusted devices"),
        ("DELETE", "/me/devices/{id}", "Forget a trusted device"),
        ("GET", "/households/{slug}/search", "Search the records the caller can see"),
        ("GET", "/records/{ref}", "Read any record by its ref"),
        ("GET", "/households/{slug}/changes", "The change feed for sync, from a cursor (410 means resync)"),
        ("GET", "/households/{slug}/drafts", "The caller's drafts"),
        ("POST", "/households/{slug}/drafts", "Propose a create or an edit (agents only draft)"),
        ("PUT", "/households/{slug}/drafts/{id}", "Change a draft"),
        ("DELETE", "/households/{slug}/drafts/{id}", "Discard a draft"),
        ("POST", "/households/{slug}/drafts/{id}/done", "Approve a draft: a person applies it"),
        ("GET", "/cards/{ref}", "A record's card"),
        ("POST", "/cards", "Cards for many refs; hidden ones are left out"),
        ("GET", "/links", "A record's links and the records that link to it"),
        ("POST", "/backlinks", "Another suite app says one of its records links here"),
        ("GET", "/peer-cards", "Cards from the suite's other apps"),
        ("GET", "/me/peer-tokens", "Tokens for reaching the suite's other apps"),
        ("POST", "/me/peer-tokens", "Store a token for another suite app"),
        ("DELETE", "/me/peer-tokens/{id}", "Forget a peer token"),
        ("POST", "/households/{slug}/files", "Upload a file (?expect_sha256 to check its hash)"),
        ("GET", "/me/notifications/channels", "Notification channels"),
        ("POST", "/me/notifications/channels", "Add a notification channel"),
        ("PATCH", "/me/notifications/channels/{id}", "Change a channel's events or label"),
        ("DELETE", "/me/notifications/channels/{id}", "Remove a channel"),
        ("POST", "/me/notifications/channels/{id}/test", "Send a test notice"),
        ("POST", "/me/notifications/channels/{id}/verify", "Confirm a channel with its test code"),
        ("GET", "/notifications/nostr-sender", "The server's notification key"),
        ("GET", "/admin/credentials", "Server credentials (admin)"),
        ("POST", "/admin/credentials", "Add a server credential (admin)"),
        ("PUT", "/admin/credentials/{id}", "Replace a server credential (admin)"),
        ("DELETE", "/admin/credentials/{id}", "Remove a server credential (admin)"),
        ("POST", "/households/{slug}/sync/match", "Which of the caller's own app ids the server has, had deleted, or never saw (at most 500)"),
        ("GET", "/households/{slug}/sync/counts", "How many of the caller's own records of each type the server has"),
        ("POST", "/households/{slug}/sync/held", "Which of the caller's own recordings and photos are whole on the server's disk, read now (at most 100)"),
        ("POST", "/households/{slug}/sync/history", "Add an old unified workout or routine from the owner's phone. Sending it again changes nothing"),
        ("GET", "/link-targets", "The caller's equipment shown in CypherLog (?type=equipment, ?q), for CypherLog's key only"),
        ("POST", "/households/{slug}/import/files", "Start uploading an export"),
        ("PUT", "/households/{slug}/import/files/{id}", "Send the bytes of an export from ?offset on (at most 16 MiB a request)"),
        ("POST", "/households/{slug}/import/runs", "Import uploaded exports, or dry-run them; answers with the report"),
        ("GET", "/households/{slug}/import/runs", "The caller's own imports"),
        ("GET", "/households/{slug}/import/runs/{id}", "One of the caller's imports, with its report"),
        ("GET", "/households/{slug}/import/items", "Entries of the caller's imports with one ?outcome, with the copies that weren't used"),
        ("GET", "/households/{slug}/import/items/file", "Something unreadable that was too large for its row, by ?sha256"),
        ("POST", "/households/{slug}/import/items/accept", "Bring in entries that an import held back"),
        ("GET", "/agents", "The caller's agent keys, and whether each may see heart rate"),
        ("PATCH", "/agents/{id}", "Give one of the caller's agent keys heart rate, or take it away"),
        ("PUT", "/coach", "Choose who coaches the caller: the server's AI service, their own agent, or nobody"),
        ("GET", "/coach-guide", "How an agent writes a coach review: what to read, its shape, and how to save it"),
        ("GET", "/workout-guide", "How an agent creates or edits a workout draft: workflow, rules, schema, and examples"),
        ("GET", "/program-guide", "How an agent builds or edits a weekly program draft paired with workout drafts"),
        ("GET", "/households/{slug}/catalog", "Merged built-in and custom exercise, stretch, or cardio catalog with filters"),
        ("GET", "/households/{slug}/training-context", "Safe training profile, goals, equipment, workouts, programs, open requests, pending workout drafts, latest review, and recent lifts"),
        ("POST", "/households/{slug}/drafts/check-workout", "Validate a planned workout against the catalog, phone rules, equipment, and profile"),
        ("POST", "/households/{slug}/drafts/check-program", "Validate a weekly program against saved workouts, pending workout drafts, and profile"),
        ("GET", "/households/{slug}/coach-requests", "List the caller's queued coaching requests and draft feedback"),
        ("POST", "/households/{slug}/coach-requests", "Queue a coaching request or draft feedback for the caller's agent"),
        ("PATCH", "/households/{slug}/coach-requests/{id}", "Update a coaching request status (agents may only mark fulfilled)"),
        ("DELETE", "/households/{slug}/coach-requests/{id}", "Delete one of the caller's coaching requests"),
        ("GET", "/ai/settings", "The coach's settings; the key is never in them, and only an admin sees the address"),
        ("PUT", "/ai/settings", "Set the AI service, its key and models (admin); an empty api_key keeps the stored one"),
        ("POST", "/ai/test", "Try an AI service's address and key (admin)"),
        ("GET", "/ai/models", "The models of the AI service"),
        ("POST", "/ai/complete", "Ask the coach and wait for the whole answer"),
        ("POST", "/ai/stream", "Ask the coach; the answer comes as server-sent events: delta, then done or error"),
        ("POST", "/ai/cancel", "Stop the caller's own request to the coach"),
        ("GET", "/ai/status", "Whether the caller is waiting for the coach"),
        ("POST", "/households/{slug}/share", "Share or unshare many of the caller's own records at once"),
    ];
    if path == "/mcp" {
        return "MCP over HTTP (JSON-RPC), for MCP tokens only".into();
    }
    known.iter().find(|(km, kp, _)| *km == m && *kp == rest).map(|(_, _, s)| s.to_string()).unwrap_or_default()
}

fn file() -> std::path::PathBuf {
    std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../docs/openapi.json")
}

#[tokio::test]
async fn openapi_matches_routes() {
    let w = world();
    let app = erv::app();
    let doc = openapi_doc(&app, &w.ts.routes, describe);
    if std::env::var("ERV_WRITE_OPENAPI").is_ok() {
        std::fs::write(file(), serde_json::to_string_pretty(&doc).unwrap() + "\n").unwrap();
    }
    let stored: Value = serde_json::from_str(&std::fs::read_to_string(file()).expect("docs/openapi.json is missing")).expect("docs/openapi.json isn't JSON");
    let drift = openapi_drift(&stored, &w.ts.routes);
    assert!(drift.is_empty(), "docs/openapi.json and the routes drift:\n{}", drift.join("\n"));
    // Every operation says what it does.
    let mut n = 0;
    for (p, ops) in stored["paths"].as_object().unwrap() {
        for (m, op) in ops.as_object().unwrap() {
            assert!(op["summary"].as_str().is_some_and(|s| !s.is_empty() && !s.starts_with(&m.to_uppercase())), "{m} {p} has no summary");
            n += 1;
        }
    }
    assert_eq!(n, w.ts.routes.len());
    // The drift check notices a missing route, an extra one, and a changed credential.
    let mut broken = stored.clone();
    broken["paths"].as_object_mut().unwrap().remove("/api/v1/households/{slug}/goals");
    broken["paths"]["/api/v1/nosuch"] = json!({"get": {"x-access": "public"}});
    broken["paths"]["/api/v1/households/{slug}/sync/match"]["post"]["x-access"] = json!("public");
    assert_eq!(openapi_drift(&broken, &w.ts.routes).len(), 2 + 2 + 1);
}
