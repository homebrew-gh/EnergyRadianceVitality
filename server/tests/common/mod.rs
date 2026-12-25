//! Shared test setup: a household with every role, one record of every type, and made-up recordings.
//! Everything here is invented: coordinates are on open ocean.
#![allow(dead_code)]

pub mod exports;
pub mod importing;
pub mod process;
pub mod zips;

use std::collections::HashMap;
use std::io::Write;

pub use homebrew_server::testkit::{Cred, Person, Resp, TestServer};
pub use serde_json::{json, Value};

use homebrew_server::auth::{Caller, CallerKind};
use homebrew_server::records::{self, Created, ImportRow};
use homebrew_server::ApiResult;

pub const API: &str = "/api/v1/households/home";

pub struct World {
    pub ts: TestServer,
    /// Household `home`: olive (owner), max (contributor), rita (reader).
    pub home: String,
    /// Household `away`: sam (owner).
    pub away: String,
    pub owner: Person,
    pub member: Person,
    pub reader: Person,
    pub stranger: Person,
    pub admin: Person,
}

pub fn world() -> World {
    let ts = TestServer::new(erv::app());
    let owner = ts.person("olive", false);
    let member = ts.person("max", false);
    let reader = ts.person("rita", false);
    let stranger = ts.person("sam", false);
    let admin = ts.person("ada", true);
    let home = ts.household("home", &owner);
    ts.join(&home, &member, "contributor");
    ts.join(&home, &reader, "reader");
    let away = ts.household("away", &stranger);
    World { ts, home, away, owner, member, reader, stranger, admin }
}

/// The phone: a person's session as a bearer token.
pub fn b(p: &Person) -> Cred<'_> {
    Cred::Bearer(&p.session)
}
/// The web app: the same session in the browser's cookie.
pub fn web(p: &Person) -> Cred<'_> {
    Cred::Cookie(&p.session)
}

pub fn id(v: &Value) -> String {
    v["id"].as_str().unwrap_or_else(|| panic!("no id in {v}")).to_string()
}

pub fn said(r: &Resp) -> String {
    format!("{} {}", r.code(), String::from_utf8_lossy(&r.body))
}

/// Every record type: (type, plural), in SCHEMA §2's order.
pub const TYPES: &[(&str, &str)] = &[
    ("exercise", "exercises"),
    ("stretch", "stretches"),
    ("cardio_activity", "cardio-activities"),
    ("workout", "workouts"),
    ("program", "programs"),
    ("program_mark", "program-marks"),
    ("weight_routine", "weight-routines"),
    ("cardio_routine", "cardio-routines"),
    ("cardio_quick_launch", "cardio-quick-launches"),
    ("stretch_routine", "stretch-routines"),
    ("workout_run", "workout-runs"),
    ("weight_workout", "weight-workouts"),
    ("cardio_session", "cardio-sessions"),
    ("stretch_session", "stretch-sessions"),
    ("unified_session", "unified-sessions"),
    ("unified_routine", "unified-routines"),
    ("heat_cold_session", "heat-cold-sessions"),
    ("light_device", "light-devices"),
    ("light_routine", "light-routines"),
    ("light_session", "light-sessions"),
    ("supplement", "supplements"),
    ("supplement_routine", "supplement-routines"),
    ("supplement_log", "supplement-logs"),
    ("fast", "fasts"),
    ("body_day", "body-days"),
    ("reminder", "reminders"),
    ("goal", "goals"),
    ("equipment", "equipment"),
    ("training_profile", "training-profiles"),
    ("standard", "standards"),
    ("standard_result", "standard-results"),
    ("coach_review", "coach-reviews"),
];

/// The types a person may share (SCHEMA §1.6), listed here on their own so a change in the server
/// shows up.
pub const SHAREABLE: &[&str] = &[
    "exercise", "stretch", "cardio_activity", "workout", "program", "weight_routine", "cardio_routine", "cardio_quick_launch", "stretch_routine",
    "workout_run", "weight_workout", "cardio_session", "stretch_session", "equipment",
];
/// Only the importer writes these.
pub const HISTORY: &[&str] = &["unified_session", "unified_routine"];
/// At most one live record per person.
pub const ONE_EACH: &[&str] = &["training_profile"];

pub fn plural(t: &str) -> &'static str {
    TYPES.iter().find(|(n, _)| *n == t).map(|(_, p)| *p).unwrap_or_else(|| panic!("type {t}"))
}
pub fn table(t: &str) -> &'static str {
    erv::app().record(t).unwrap().table
}
pub fn url(slug: &str, t: &str, id: &str) -> String {
    format!("/api/v1/households/{slug}/{}/{id}", plural(t))
}

/// A day that differs for each `n`.
pub fn day(n: usize) -> String {
    format!("{}-{:02}-{:02}", 2020 + n / 336 % 9, n / 28 % 12 + 1, n % 28 + 1)
}

/// A made-up body for one record of type `t`; `n` keeps names and days apart.
pub fn body_for(t: &str, n: usize) -> Value {
    let date = day(n);
    let at = format!("{date}T12:00:00.000Z");
    let end = format!("{date}T13:00:00.000Z");
    let run = json!({"displayLabel": "Run", "builtin": "RUN"});
    match t {
        "exercise" => json!({"name": format!("Moon Press {n}"), "muscle_group": "chest", "push_or_pull": "push", "equipment": "barbell"}),
        "stretch" => json!({"name": format!("Comet Reach {n}"), "category": "hips", "default_hold_seconds": 45, "procedure": "Reach.\nHold.", "target_body_parts": ["hips"], "muscle_groups": ["glutes"]}),
        "cardio_activity" => json!({"name": format!("Dune Hopping {n}"), "optional_met": 6.5, "section": "steady"}),
        "workout" => json!({"name": format!("Orbit Day {n}"), "description": "two parts", "tags": ["legs"], "segments": [{"id": "seg-1", "kind": "straight_sets", "items": [{"type": "weight", "id": "i-1", "exerciseId": "moon-press", "prescription": {"setCount": 3, "targetWeightKg": 61.23496995}}]}]}),
        "program" => json!({"name": format!("Lunar Block {n}"), "weekly_schedule": [{"dayOfWeek": 1, "blocks": [{"id": "b1", "kind": "weight"}]}]}),
        "program_mark" => json!({"date": date, "program_id": "prog-1", "block_id": "b1", "item": "done", "done": true}),
        "weight_routine" => json!({"name": format!("Push {n}"), "exercise_ids": ["moon-press"], "notes": "slowly"}),
        "cardio_routine" => json!({"name": format!("Easy Miles {n}"), "activity": run, "modality": "OUTDOOR", "target_duration_minutes": 30, "repeat_days": ["MONDAY"]}),
        "cardio_quick_launch" => json!({"name": format!("Quick Run {n}"), "activity": run, "modality": "OUTDOOR", "timer_mode": "COUNT_UP", "default_ruck_load_kg": 9.07}),
        "stretch_routine" => json!({"name": format!("Evening {n}"), "stretch_ids": ["comet-reach"], "hold_seconds_by_stretch": {"comet-reach": 60}, "gap_seconds": 5}),
        "workout_run" => json!({"date": date, "workout_id": "orbit-day", "workout_name": format!("Orbit Day {n}"), "display_ref": "W-1", "started_utc": at, "finished_utc": end, "heart_rate": {"avgBpm": 120}}),
        "weight_workout" => json!({"date": date, "source": "LIVE", "started_utc": at, "finished_utc": end, "duration_seconds": 3600, "routine_id": "push", "routine_name": format!("Push {n}"),
            "entries": [{"exerciseId": "moon-press", "sets": [{"reps": 5, "weightKg": 61.23496995, "rpe": 8.5}]}, {"exerciseId": "star-row", "sets": [{"reps": 8, "weightKg": 40.1}]}], "heart_rate": {"avgBpm": 118, "maxBpm": 151}}),
        "cardio_session" => json!({"date": date, "activity": run, "modality": "OUTDOOR", "source": "DURATION_TIMER", "started_utc": at, "ended_utc": end, "logged_utc": end, "duration_minutes": 60,
            "distance_meters": 9876.54321, "elevation_gain_meters": 12.5, "heart_rate": {"avgBpm": 140, "load": {"zoneSeconds": [1, 2, 3, 4, 5]}}, "splits": [{"orderIndex": 0, "elapsedSeconds": 300}]}),
        "stretch_session" => json!({"date": date, "logged_utc": at, "total_minutes": 12, "routine_name": format!("Evening {n}"), "stretch_ids": ["comet-reach"]}),
        "unified_session" => json!({"date": date, "routine_id": "u-r", "routine_name": format!("Old Mix {n}"), "display_ref": "U-1", "started_utc": at, "session": {"id": "u-1", "blocks": []}}),
        "unified_routine" => json!({"name": format!("Old Mix {n}"), "routine": {"id": "u-r", "blocks": []}}),
        "heat_cold_session" => json!({"date": date, "mode": "SAUNA", "duration_seconds": 900, "temp_value": 175.0, "temp_unit": "FAHRENHEIT", "logged_utc": at}),
        "light_device" => json!({"name": format!("Red Panel {n}"), "device_type": "RED_NIR"}),
        "light_routine" => json!({"name": format!("Morning Light {n}"), "time_of_day": "MORNING", "duration_minutes": 10}),
        "light_session" => json!({"date": date, "minutes": 10, "device_name": "Red Panel", "logged_utc": at}),
        "supplement" => json!({"name": format!("Stardust {n}"), "brand": "Acme", "dosage_plan": {"amount": 5.0, "unit": "G"}, "info": {"source": "dsld"}}),
        "supplement_routine" => json!({"name": format!("Breakfast {n}"), "time_of_day": "MORNING", "steps": [{"supplementId": "stardust"}]}),
        "supplement_log" => json!({"date": date, "kind": "routine", "routine_name": "Breakfast", "taken_utc": at, "intakes": [{"supplementId": "stardust", "supplementName": "Stardust"}]}),
        "fast" => json!({"kind": "EXTENDED", "status": "COMPLETED", "started_utc": at, "target_end_utc": end, "ended_utc": end, "target_days": 1, "mood": "GOOD", "notes": "fine"}),
        "body_day" => json!({"date": date, "weight_kg": 80.739448, "measurements_cm": {"WAIST": 81.28}, "note": "morning"}),
        "reminder" => json!({"routine_id": "push", "routine_name": format!("Push {n}"), "enabled": true, "hour": 7, "minute": 30, "frequency": "DAILY"}),
        "goal" => json!({"title": format!("Lift Weekly {n}"), "metric_type": "strength_workouts", "target": 3}),
        "equipment" => json!({"name": format!("Moon Bar {n}"), "catalog_kind": "BARBELL", "modalities": ["WEIGHT_TRAINING"], "details": {"barbell": {"barType": "OLYMPIC_MENS"}}}),
        "training_profile" => json!({"profile": {"profileVersion": 2, "primaryGoal": "strength", "heartRateMaxBpm": 188}}),
        "standard" => json!({"name": format!("Moon Standard {n}"), "events": [{"id": "e1", "name": "Moon Press"}]}),
        "standard_result" => json!({"date": date, "standard_id": "moon", "event_id": "e1", "value": 100.25}),
        "coach_review" => json!({"kind": "review", "period_label": "Last month", "period_start": date, "period_end": date, "generated_utc": at, "review": {"headline": "Steady"}}),
        _ => panic!("type {t}"),
    }
}

/// `p` as the importer sees them: a person who is signed in.
pub fn caller(p: &Person) -> Caller {
    Caller {
        user_id: p.id.clone(),
        username: p.username.clone(),
        is_admin: false,
        kind: CallerKind::Session,
        token_id: None,
        scopes: vec![],
        households: None,
        vis_private: true,
        vis_household: true,
        pubkey: None,
        nip98_payload: false,
        trusted_device_id: None,
        via_cookie: false,
    }
}

/// Write one record the way the importer does.
pub async fn import(ts: &TestServer, who: &Person, slug: &str, t: &str, app_id: &str, body: Value) -> ApiResult<String> {
    let (st, c, slug) = (ts.state.clone(), caller(who), slug.to_string());
    let row = ImportRow {
        rtype: t.into(),
        id: homebrew_server::util::new_id(),
        external_id: format!("client:{app_id}"),
        created_utc: "2024-01-01T00:00:00Z".into(),
        updated_utc: "2024-01-01T00:00:00Z".into(),
        body: body.as_object().cloned().unwrap(),
    };
    ts.state
        .db
        .write(move |tx| {
            let out = records::import_rows(tx, &st, "erv", &c, &slug, vec![row])?;
            Ok(match out.into_iter().next().unwrap() {
                Created::New(r) | Created::Existing(r) => r.id,
            })
        })
        .await
}

/// Make one record of type `t`, by whichever way that type is made.
pub async fn make(ts: &TestServer, who: &Person, slug: &str, t: &str, body: Value) -> String {
    if HISTORY.contains(&t) {
        return import(ts, who, slug, t, &homebrew_server::util::new_id(), body).await.unwrap_or_else(|_| panic!("import {t}"));
    }
    id(&ts.create(b(who), slug, plural(t), body).await)
}

/// One record of every type, made by `who`. Types that can be shared are, when `shared` says so.
pub async fn make_all(ts: &TestServer, who: &Person, slug: &str, shared: bool, n: usize) -> Vec<(&'static str, String)> {
    let mut out = vec![];
    for (t, _) in TYPES {
        if ONE_EACH.contains(t) && ts.count(&format!("SELECT count(*) FROM {} WHERE owner_user_id = '{}' AND deleted_utc IS NULL", table(t), who.id)) > 0 {
            continue;
        }
        let mut body = body_for(t, n);
        if shared && SHAREABLE.contains(t) {
            body["visibility"] = json!("household");
        }
        out.push((*t, make(ts, who, slug, t, body).await));
    }
    out
}

pub fn of(made: &[(&'static str, String)], t: &str) -> String {
    made.iter().find(|(n, _)| *n == t).unwrap_or_else(|| panic!("no {t}")).1.clone()
}

/// Call an MCP tool over `/mcp`; returns `(is_error, text)`.
pub async fn mcp(ts: &TestServer, token: &str, tool: &str, args: Value) -> (bool, String) {
    let call = json!({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": args}});
    let r = ts.post("/mcp", Cred::Bearer(token), &call).await;
    assert_eq!(r.code(), 200, "mcp {tool}: {}", said(&r));
    let res = &r.json["result"];
    (res["isError"].as_bool().unwrap_or(false), res["content"][0]["text"].as_str().unwrap_or("").to_string())
}

// ---- Recordings ----

pub fn sha(bytes: &[u8]) -> String {
    homebrew_server::util::sha256_hex(bytes)
}

pub fn gz(bytes: &[u8]) -> Vec<u8> {
    let mut e = flate2::write::GzEncoder::new(vec![], flate2::Compression::default());
    e.write_all(bytes).unwrap();
    e.finish().unwrap()
}

/// 2024-05-01T12:00:00Z.
pub const T0: i64 = 1_714_564_800;

/// A walk on open ocean, one point a second, with the noise a real GPS has. Android gives a place to
/// seven decimals and a height to a tenth or so.
pub fn gps(points: usize, seed: u64) -> Vec<u8> {
    let mut s = seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1;
    let mut noise = move || {
        s ^= s << 13;
        s ^= s >> 7;
        s ^= s << 17;
        (s % 20_001) as f64 / 10_000.0 - 1.0
    };
    let (mut lat, mut lon, mut alt) = (-30.5 - (seed % 100) as f64 / 100.0, -120.25 + (seed % 77) as f64 / 100.0, 10.0);
    let mut out = String::from(r#"{"points":["#);
    for i in 0..points {
        lat += 2.0e-5 + noise() * 4.0e-6;
        lon += 1.0e-5 + noise() * 4.0e-6;
        alt += noise() * 0.3;
        if i > 0 {
            out.push(',');
        }
        out.push_str(&format!(r#"{{"lat":{lat:.7},"lon":{lon:.7},"epochSeconds":{},"altitudeMeters":{:.1}}}"#, T0 + i as i64, alt));
    }
    out.push_str(r#"],"source":"phone_gps","recordedAtVersion":1}"#);
    out.into_bytes()
}

/// Heart rate, one sample a second.
pub fn hr(samples: usize, seed: u64) -> Vec<u8> {
    let mut s = seed.wrapping_mul(0x2545_F491_4F6C_DD1D) | 1;
    let mut bpm = 110i64;
    let mut out = String::from(r#"{"samples":["#);
    for i in 0..samples {
        s ^= s << 13;
        s ^= s >> 7;
        s ^= s << 17;
        bpm = (bpm + (s % 3) as i64 - 1).clamp(60, 185);
        if i > 0 {
            out.push(',');
        }
        out.push_str(&format!(r#"{{"epochSeconds":{},"bpm":{bpm}}}"#, T0 + i as i64));
    }
    out.push_str("]}");
    out.into_bytes()
}

/// A tiny made-up JPEG: right first bytes, then filler.
pub fn photo(n: usize) -> Vec<u8> {
    let mut v = vec![0xFF, 0xD8, 0xFF, 0xE0];
    v.extend(format!("generated image {n}").into_bytes());
    v
}

/// Upload bytes as `who`; their SHA-256.
pub async fn upload(ts: &TestServer, who: &Person, slug: &str, bytes: &[u8]) -> String {
    let r = ts.send_bytes("POST", &format!("/api/v1/households/{slug}/files"), b(who), Some(bytes), Some("application/octet-stream")).await;
    assert!(r.code() == 201 || r.code() == 200, "upload: {}", said(&r));
    r.json["sha256"].as_str().unwrap().to_string()
}

/// Upload a recording and return the entry a record names it by.
pub async fn detail(ts: &TestServer, who: &Person, slug: &str, role: &str, content: &[u8]) -> Value {
    let stored = upload(ts, who, slug, &gz(content)).await;
    json!({"role": role, "sha256": stored, "content_sha256": sha(content)})
}

pub async fn photo_entry(ts: &TestServer, who: &Person, slug: &str, n: usize) -> Value {
    let stored = upload(ts, who, slug, &photo(n)).await;
    json!({"role": "photo", "sha256": stored, "app_id": format!("photo-{n}"), "added_utc": "2024-05-01T12:00:00Z"})
}

/// A cardio session of `who` with a route and heart rate; `(id, the created record)`.
pub async fn session_with_detail(ts: &TestServer, who: &Person, slug: &str, n: usize, points: usize) -> (String, Value) {
    let mut body = body_for("cardio_session", n);
    body["files"] = json!([detail(ts, who, slug, "gps", &gps(points, n as u64)).await, detail(ts, who, slug, "heart_rate", &hr(points, n as u64)).await]);
    let v = ts.create(b(who), slug, "cardio-sessions", body).await;
    (id(&v), v)
}

/// Where the server keeps the stored bytes of `sha`.
pub fn blob(ts: &TestServer, sha: &str) -> std::path::PathBuf {
    ts.dir.path().join("files").join(&sha[0..2]).join(&sha[2..4]).join(sha)
}

pub fn stored_sha(ts: &TestServer, record: &str, role: &str) -> String {
    ts.sql(|c| c.query_row("SELECT sha256 FROM record_files WHERE record_id = ?1 AND role = ?2", [record, role], |r| r.get(0)).unwrap())
}

pub fn by_type(made: &[(&'static str, String)]) -> HashMap<&'static str, String> {
    made.iter().cloned().collect()
}
