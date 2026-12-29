//! Agent workout authoring loop: workout_guide, training_context, list_catalog, check_workout,
//! and draft creation/listing/revision/discard/approval with [B1]/[B6]/[H6]/[H8] isolation.

mod common;
use common::*;

fn agent(ts: &TestServer, p: &Person, private: bool) -> (String, String) {
    let vis: &[&str] = if private { &["private", "household"] } else { &["household"] };
    ts.mint(p, "mcp", &["read", "draft"], &["*"], vis)
}

fn parse_mcp_json(text: &str) -> Value {
    let body = text.split_once('\n').map(|(_, rest)| rest).unwrap_or(text);
    serde_json::from_str(body).unwrap_or_else(|e| panic!("MCP text is not JSON ({e}): {text}"))
}

#[tokio::test]
async fn workout_guide_and_training_context_respect_privacy() {
    let w = world();
    let ts = &w.ts;
    let (_, priv_tok) = agent(ts, &w.owner, true);
    let (_, shared_tok) = agent(ts, &w.owner, false);

    let (err, guide_text) = mcp(ts, &priv_tok, "workout_guide", json!({})).await;
    assert!(!err, "{guide_text}");
    let guide = parse_mcp_json(&guide_text)["guide"].as_str().unwrap().to_string();
    for word in ["training_context", "list_catalog", "check_workout", "create_draft", "revise_draft", "warmup", "targetWeightKg"] {
        assert!(guide.contains(word), "workout_guide missing {word}");
    }

    // Set safe preferences plus private profile, goal, equipment, workout, program, and weight log with HR.
    assert_eq!(
        ts.send(
            "PUT",
            &format!("{API}/preferences"),
            web(&w.owner),
            Some(&json!({
                "expected_version": 0,
                "preferences": {
                    "weight_training_load_unit": "LB",
                    "cardio_distance_unit": "MI",
                    "gym_membership": false,
                    "enabled_weight_exercise_pack_ids_v1": "iron-neck",
                    "active_program_id": "prog-1",
                }
            })),
        )
        .await
        .code(),
        200
    );
    ts.create(
        b(&w.owner),
        "home",
        "training-profiles",
        json!({
            "profile": {
                "profileVersion": 1,
                "primaryGoal": "strength",
                "typicalSessionMinutes": 45,
                "avoidMovementPatterns": ["heavy_overhead"],
                "stylePresetIds": [],
                "lastModifiedEpochSeconds": 100
            }
        }),
    )
    .await;
    ts.create(
        b(&w.owner),
        "home",
        "goals",
        json!({"title": "Lift 3x/week", "metric_type": "workouts", "target": 3, "selected": true}),
    )
    .await;
    ts.create(
        b(&w.owner),
        "home",
        "equipment",
        json!({"name": "Home Dumbbells", "catalog_kind": "DUMBBELLS", "modalities": ["WEIGHT_TRAINING"], "details": {}, "visibility": "private"}),
    )
    .await;
    ts.create(
        b(&w.owner),
        "home",
        "workouts",
        json!({
            "name": "Private Upper",
            "visibility": "private",
            "segments": [{"id": "seg-1", "kind": "straight_sets", "items": [{"id": "i-1", "type": "weight", "exerciseId": "erv-weight-exercise-bench-v1"}]}]
        }),
    )
    .await;
    ts.create(
        b(&w.owner),
        "home",
        "programs",
        json!({
            "name": "Main Block",
            "external_id": "client:prog-1",
            "visibility": "household",
            "weekly_schedule": [{"dayOfWeek": 1, "blocks": []}]
        }),
    )
    .await;
    // Recent lifting session with a heavier warm-up and heart rate (must exclude both).
    let today = ts.state.now()[..10].to_string();
    ts.create(
        b(&w.owner),
        "home",
        "weight-workouts",
        json!({
            "date": today,
            "source": "LIVE",
            "visibility": "private",
            "heart_rate": {"avgBpm": 9876543},
            "entries": [{
                "exerciseId": "erv-weight-exercise-bench-v1",
                "sets": [
                    {"reps": 5, "weightKg": 120.0, "warmup": true},
                    {"reps": 5, "weightKg": 80.0},
                    {"reps": 5, "weightKg": 85.0}
                ]
            }]
        }),
    )
    .await;

    // Private agent sees everything safe and NO heart rate/GPS/photos.
    let (err, text) = mcp(ts, &priv_tok, "training_context", json!({"household": "home"})).await;
    assert!(!err, "{text}");
    assert!(!text.contains("9876543"), "[H8] training_context leaked heart rate: {text}");
    let ctx = parse_mcp_json(&text);
    assert_eq!(ctx["private_records_visible"], json!(true));
    assert_eq!(ctx["units"]["weight"], json!("LB"));
    assert_eq!(ctx["equipment"]["gym_membership"], json!(false));
    assert_eq!(ctx["equipment"]["enabled_packs"], json!(["iron-neck"]));
    assert_eq!(ctx["training_profile"]["primaryGoal"], json!("strength"));
    assert_eq!(ctx["goals"][0]["title"], json!("Lift 3x/week"));
    assert_eq!(ctx["equipment"]["items"][0]["name"], json!("Home Dumbbells"));
    assert_eq!(ctx["workouts"][0]["name"], json!("Private Upper"));
    assert_eq!(ctx["workouts"][0]["segments_summary"][0]["exercises"][0]["name"], json!("Bench Press"));
    assert_eq!(ctx["programs"][0]["is_active"], json!(true));
    assert_eq!(ctx["recent_lifts"][0]["exercise_id"], json!("erv-weight-exercise-bench-v1"));
    assert_eq!(ctx["recent_lifts"][0]["best_weight_kg"], json!(85.0));
    assert_eq!(ctx["recent_lifts"][0]["reps_at_best"], json!(5));

    // Household-only agent sees shared program, NEVER private profile, goals, equipment, workouts, lifts, or prefs.
    let (err, shared_text) = mcp(ts, &shared_tok, "training_context", json!({"household": "home"})).await;
    assert!(!err, "{shared_text}");
    let sctx = parse_mcp_json(&shared_text);
    assert_eq!(sctx["private_records_visible"], json!(false));
    assert!(sctx["training_profile"].is_null());
    assert_eq!(sctx["units"]["weight"], Value::Null);
    assert_eq!(sctx["equipment"]["gym_membership"], Value::Null);
    assert_eq!(sctx["equipment"]["enabled_packs"], json!([]));
    assert_eq!(sctx["equipment"]["items"], json!([]));
    assert_eq!(sctx["goals"], json!([]));
    assert_eq!(sctx["workouts"], json!([]));
    assert_eq!(sctx["recent_lifts"], json!([]));
    assert_eq!(sctx["programs"][0]["name"], json!("Main Block"));
}

#[tokio::test]
async fn list_catalog_merges_custom_overrides_gates_packs_and_hides_private() {
    let w = world();
    let ts = &w.ts;
    let (_, priv_tok) = agent(ts, &w.owner, true);
    let (_, shared_tok) = agent(ts, &w.owner, false);

    // Enable iron-neck pack only.
    assert_eq!(
        ts.send(
            "PUT",
            &format!("{API}/preferences"),
            web(&w.owner),
            Some(&json!({"expected_version": 0, "preferences": {"enabled_weight_exercise_pack_ids_v1": "iron-neck"}})),
        )
        .await
        .code(),
        200
    );
    // Add one private custom exercise and one shared custom exercise.
    ts.create(
        b(&w.owner),
        "home",
        "exercises",
        json!({"name": "Secret Zottman Curl", "muscle_group": "biceps", "push_or_pull": "pull", "equipment": "dumbbell", "external_id": "client:custom-secret", "visibility": "private"}),
    )
    .await;
    ts.create(
        b(&w.owner),
        "home",
        "exercises",
        json!({"name": "Shared Ring Dip", "muscle_group": "chest", "push_or_pull": "push", "equipment": "other", "external_id": "client:custom-shared", "visibility": "household"}),
    )
    .await;

    let (err, text) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "exercise", "q": "bench", "equipment": "barbell", "limit": 5})).await;
    assert!(!err, "{text}");
    let res = parse_mcp_json(&text);
    assert!(res["entries"].as_array().unwrap().iter().any(|e| e["id"] == "erv-weight-exercise-bench-v1"));

    // Enabled iron-neck shows up; disabled freak-athlete-hyper-pro stays hidden unless requested.
    let (_, with_enabled) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "exercise", "q": "iron neck"})).await;
    assert!(with_enabled.contains("iron-neck"), "{with_enabled}");
    let (_, default_hyper) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "exercise", "pack": "core"})).await;
    assert!(!default_hyper.contains("freak-athlete-hyper-pro"));
    let (_, all_hyper) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "exercise", "include_disabled_packs": true, "pack": "freak-athlete-hyper-pro"})).await;
    assert!(all_hyper.contains("freak-athlete-hyper-pro"), "{all_hyper}");

    // Private custom exercise visible to private token, hidden from household-only token.
    let (_, priv_custom) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "exercise", "q": "Zottman"})).await;
    assert!(priv_custom.contains("custom-secret"));
    let (_, shared_custom) = mcp(ts, &shared_tok, "list_catalog", json!({"household": "home", "type": "exercise", "q": "Zottman"})).await;
    assert!(!shared_custom.contains("custom-secret"));
    let (_, shared_ok) = mcp(ts, &shared_tok, "list_catalog", json!({"household": "home", "type": "exercise", "q": "Ring Dip"})).await;
    assert!(shared_ok.contains("custom-shared"));

    // Stretch & cardio catalogs work too.
    let (err_s, st_text) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "stretch", "limit": 3})).await;
    assert!(!err_s && parse_mcp_json(&st_text)["returned"] == 3);
    let (err_c, ca_text) = mcp(ts, &priv_tok, "list_catalog", json!({"household": "home", "type": "cardio_activity", "q": "walk"})).await;
    assert!(!err_c && ca_text.contains("WALK"));
}

#[tokio::test]
async fn check_workout_validates_catalog_safety_phone_rules_equipment_and_profile() {
    let w = world();
    let ts = &w.ts;
    let (_, tok) = agent(ts, &w.owner, true);

    assert_eq!(
        ts.send(
            "PUT",
            &format!("{API}/preferences"),
            web(&w.owner),
            Some(&json!({"expected_version": 0, "preferences": {"gym_membership": false}})),
        )
        .await
        .code(),
        200
    );
    ts.create(b(&w.owner), "home", "equipment", json!({"name": "DB Set", "catalog_kind": "DUMBBELLS", "modalities": ["WEIGHT_TRAINING"], "details": {}})).await;
    ts.create(
        b(&w.owner),
        "home",
        "training-profiles",
        json!({"profile": {"profileVersion": 1, "typicalSessionMinutes": 10, "avoidMovementPatterns": ["heavy_overhead"], "stylePresetIds": [], "lastModifiedEpochSeconds": 100}}),
    )
    .await;

    // Valid workout with warm-ups passes with clean 60s warm-up rest duration math.
    let valid = json!({
        "name": "Bench Session",
        "segments": [{
            "id": "seg-1",
            "kind": "straight_sets",
            "items": [{
                "id": "item-1",
                "type": "weight",
                "exerciseId": "erv-weight-exercise-bench-v1",
                "prescription": {
                    "setCount": 4,
                    "targetReps": 5,
                    "targetWeightKg": 80,
                    "restBetweenSetsSeconds": 180,
                    "sets": [
                        {"warmup": true, "reps": 5, "targetReps": 5, "weightKg": 40, "targetWeightKg": 40},
                        {"warmup": true, "reps": 3, "targetReps": 3, "weightKg": 60, "targetWeightKg": 60},
                        {},
                        {}
                    ]
                }
            }]
        }]
    });
    let (err, text) = mcp(ts, &tok, "check_workout", json!({"household": "home", "workout": valid})).await;
    assert!(!err, "{text}");
    let res = parse_mcp_json(&text);
    assert_eq!(res["valid"], json!(true));
    // 4 sets * 45 s + warm-up rests (60 + 60) + working rest (180) = 480 s (8 min)
    assert_eq!(res["estimated_seconds"], json!(480));
    // Warns on barbell equipment mismatch (owner only listed dumbbells).
    let codes: Vec<&str> = res["warnings"].as_array().unwrap().iter().filter_map(|x| x["code"].as_str()).collect();
    assert!(codes.contains(&"equipment_mismatch"), "{res}");

    // Bad workout catches unknown IDs, forbidden GPS/HR keys, phone compatibility, avoided pattern, and duration.
    let bad = json!({
        "name": "Broken",
        "segments": [
            {
                "kind": "superset",
                "rounds": 2,
                "items": [
                    {
                        "type": "weight",
                        "exerciseId": "erv-weight-exercise-ohp-v1",
                        "prescription": {
                            "setCount": 3,
                            "restBetweenSetsSeconds": 90,
                            "sets": [{"warmup": true, "reps": 5}, {}, {}]
                        }
                    },
                    {"type": "weight", "exerciseId": "does-not-exist"},
                    {"type": "mobility", "catalogId": "nope-stretch"},
                    {"type": "cardio", "cardio": {"activity": "TELEPORT", "durationMinutes": 30}},
                    {"type": "note", "text": "watch", "heartRateSamples": []}
                ]
            }
        ]
    });
    let (_, bad_text) = mcp(ts, &tok, "check_workout", json!({"household": "home", "workout": bad})).await;
    let bres = parse_mcp_json(&bad_text);
    assert_eq!(bres["valid"], json!(false));
    let err_paths: Vec<&str> = bres["errors"].as_array().unwrap().iter().filter_map(|x| x["path"].as_str()).collect();
    assert!(err_paths.iter().any(|p| p.contains("heartRateSamples")), "{bres}");
    assert!(err_paths.iter().any(|p| p.contains("does-not-exist") || p.ends_with(".exerciseId")), "{bres}");
    assert!(err_paths.iter().any(|p| p.ends_with(".catalogId")), "{bres}");
    assert!(err_paths.iter().any(|p| p.ends_with(".cardio.activity")), "{bres}");
    let warn_codes: Vec<&str> = bres["warnings"].as_array().unwrap().iter().filter_map(|x| x["code"].as_str()).collect();
    assert!(warn_codes.contains(&"phone_compatibility"), "{bres}");
    assert!(warn_codes.contains(&"profile_alignment"), "{bres}");
    assert!(warn_codes.contains(&"missing_id"), "{bres}");
}

#[tokio::test]
async fn mcp_draft_lifecycle_and_cross_token_isolation() {
    let w = world();
    let ts = &w.ts;
    let (_, tok1) = agent(ts, &w.owner, true);
    let (_, tok2) = agent(ts, &w.owner, true);

    let content = json!({
        "name": "Upper v1",
        "segments": [{"id": "seg-1", "kind": "straight_sets", "items": [{"id": "i-1", "type": "weight", "exerciseId": "erv-weight-exercise-bench-v1", "prescription": {"setCount": 3, "targetReps": 8}}]}]
    });
    let (err, created_text) = mcp(ts, &tok1, "create_draft", json!({"household": "home", "record_type": "workout", "content": content, "note": "First try"})).await;
    assert!(!err, "{created_text}");
    let draft_id = id(&parse_mcp_json(&created_text));

    // Token 1 sees its draft; token 2 cannot see, revise, or discard it.
    let (_, list1) = mcp(ts, &tok1, "list_drafts", json!({"household": "home"})).await;
    assert!(list1.contains(&draft_id));
    let (_, list2) = mcp(ts, &tok2, "list_drafts", json!({"household": "home"})).await;
    assert!(!list2.contains(&draft_id));
    assert!(mcp(ts, &tok2, "revise_draft", json!({"household": "home", "draft_id": draft_id, "content": {"name": "Hijack"}})).await.0);
    assert!(mcp(ts, &tok2, "discard_draft", json!({"household": "home", "draft_id": draft_id})).await.0);

    // Token 1 revises its draft in place.
    let revised = json!({
        "name": "Upper v2",
        "segments": [{"id": "seg-1", "kind": "straight_sets", "items": [{"id": "i-1", "type": "weight", "exerciseId": "erv-weight-exercise-bench-v1", "prescription": {"setCount": 4, "targetReps": 6}}]}]
    });
    let (err, rev_text) = mcp(ts, &tok1, "revise_draft", json!({"household": "home", "draft_id": draft_id, "content": revised, "note": "Adjusted volume"})).await;
    assert!(!err, "{rev_text}");
    assert_eq!(parse_mcp_json(&rev_text)["content"]["name"], json!("Upper v2"));

    // Still zero live workouts until the person approves.
    assert_eq!(ts.get(&format!("{API}/workouts"), b(&w.owner)).await.json["workouts"].as_array().unwrap().len(), 0);
    assert_eq!(ts.post(&format!("{API}/drafts/{draft_id}/done"), b(&w.owner), &json!({})).await.code(), 200);
    let workouts = ts.get(&format!("{API}/workouts"), b(&w.owner)).await.json["workouts"].clone();
    assert_eq!(workouts.as_array().unwrap().len(), 1);
    let workout_id = id(&workouts[0]);
    assert_eq!(workouts[0]["name"], json!("Upper v2"));

    // Token 1 drafts a throwaway proposal and discards it.
    let (_, tmp_text) = mcp(ts, &tok1, "create_draft", json!({"household": "home", "record_type": "workout", "content": {"name": "Scratch", "segments": []}})).await;
    let tmp_id = id(&parse_mcp_json(&tmp_text));
    assert!(!mcp(ts, &tok1, "discard_draft", json!({"household": "home", "draft_id": tmp_id})).await.0);
    let (_, list_after) = mcp(ts, &tok1, "list_drafts", json!({"household": "home"})).await;
    assert!(!list_after.contains(&tmp_id));

    // Token 1 proposes an edit to the approved workout, and person approves it.
    let (err, edit_text) = mcp(ts, &tok1, "create_draft", json!({"household": "home", "record_type": "workout", "target_id": workout_id, "content": {"name": "Upper v3"}, "note": "Rename"})).await;
    assert!(!err, "{edit_text}");
    let edit_id = id(&parse_mcp_json(&edit_text));
    assert_eq!(ts.post(&format!("{API}/drafts/{edit_id}/done"), b(&w.owner), &json!({})).await.code(), 200);
    assert_eq!(ts.get(&url("home", "workout", &workout_id), b(&w.owner)).await.json["name"], json!("Upper v3"));
}

#[tokio::test]
async fn coach_requests_and_enriched_training_context() {
    let w = world();
    let ts = &w.ts;
    let (_, tok) = agent(ts, &w.owner, true);
    let (_, member_tok) = agent(ts, &w.member, true);

    // Owner queues a coaching request with chips; agents cannot create or delete requests.
    let created = ts
        .post(
            &format!("{API}/coach-requests"),
            b(&w.owner),
            &json!({"kind": "plan_suggest", "prompt": "Build a 4-day upper/lower week.", "chips": ["4-day upper/lower", "Build new workouts too"]}),
        )
        .await;
    assert_eq!(created.code(), 201, "{}", said(&created));
    let req_id = id(&created.json);

    assert_eq!(
        ts.post(
            &format!("{API}/coach-requests"),
            Cred::Bearer(&tok),
            &json!({"kind": "workout_create", "prompt": "Nope"}),
        )
        .await
        .code(),
        401
    );
    assert_eq!(
        ts.send("DELETE", &format!("{API}/coach-requests/{req_id}"), Cred::Bearer(&tok), None)
            .await
            .code(),
        401
    );

    // Agent cannot dismiss; only mark fulfilled.
    assert_eq!(
        ts.send(
            "PATCH",
            &format!("{API}/coach-requests/{req_id}"),
            Cred::Bearer(&tok),
            Some(&json!({"status": "dismissed"})),
        )
        .await
        .code(),
        400
    );

    // Owner's agent sees it via list_requests and training_context; member's agent does not.
    let (err, list_text) = mcp(ts, &tok, "list_requests", json!({"household": "home"})).await;
    assert!(!err, "{list_text}");
    assert!(list_text.contains(&req_id));
    let (err, member_list) = mcp(ts, &member_tok, "list_requests", json!({"household": "home"})).await;
    assert!(!err, "{member_list}");
    assert!(!member_list.contains(&req_id));

    // [B1] Hidden coach request equals missing id for other household members, agents, and strangers.
    let missing_id = homebrew_server::util::new_id();
    for (label, cred, slug, expect_patch_code, expect_del_code) in [
        ("member", b(&w.member), "home", 404, 404),
        ("member agent", Cred::Bearer(&member_tok), "home", 404, 401),
        ("stranger on home", b(&w.stranger), "home", 404, 404),
        ("stranger on away", b(&w.stranger), "away", 404, 404),
    ] {
        let patch_body = json!({"status": "fulfilled"});
        let p_real = ts.send("PATCH", &format!("/api/v1/households/{slug}/coach-requests/{req_id}"), cred, Some(&patch_body)).await;
        let p_miss = ts.send("PATCH", &format!("/api/v1/households/{slug}/coach-requests/{missing_id}"), cred, Some(&patch_body)).await;
        assert_eq!((p_real.code(), &p_real.body), (p_miss.code(), &p_miss.body), "[B1] PATCH coach-request differed for {label}");
        assert_eq!(p_real.code(), expect_patch_code, "[B1] PATCH coach-request status for {label}");

        let d_real = ts.send("DELETE", &format!("/api/v1/households/{slug}/coach-requests/{req_id}"), cred, None).await;
        let d_miss = ts.send("DELETE", &format!("/api/v1/households/{slug}/coach-requests/{missing_id}"), cred, None).await;
        assert_eq!((d_real.code(), &d_real.body), (d_miss.code(), &d_miss.body), "[B1] DELETE coach-request differed for {label}");
        assert_eq!(d_real.code(), expect_del_code, "[B1] DELETE coach-request status for {label}");
    }

    // Add a latest coach_review and ensure training_context surfaces open_requests + latest_coach_review.
    let review = ts
        .post(
            &format!("{API}/coach-reviews"),
            b(&w.owner),
            &json!({
                "kind": "review",
                "period_label": "Last 4 Weeks",
                "generated_utc": "2026-12-28T12:00:00Z",
                "weight_unit": "lb",
                "model": "agent-coach",
                "review": {"headline": "Steady progress on bench.", "nextWeek": [{"action": "Add 5 lb on bench", "why": "Hit 3x8"}]},
                "lift_targets": [{"exerciseId": "erv-weight-exercise-bench-v1", "name": "Bench Press", "trend": "up", "next": "185 x 8, 8, 8", "why": "Hit 180"}]
            }),
        )
        .await;
    assert_eq!(review.code(), 201, "{}", said(&review));

    let (err, ctx_text) = mcp(ts, &tok, "training_context", json!({"household": "home"})).await;
    assert!(!err, "{ctx_text}");
    let ctx = parse_mcp_json(&ctx_text);
    assert_eq!(ctx["open_requests"].as_array().unwrap().len(), 1);
    assert_eq!(ctx["latest_coach_review"]["headline"], json!("Steady progress on bench."));
    assert_eq!(ctx["latest_coach_review"]["lift_targets"].as_array().unwrap().len(), 1);

    // Agent fulfills the request via MCP complete_request.
    let (err, done_text) = mcp(ts, &tok, "complete_request", json!({"household": "home", "request_id": req_id})).await;
    assert!(!err, "{done_text}");
    let done = parse_mcp_json(&done_text);
    assert_eq!(done["status"], json!("fulfilled"));
    assert!(done["fulfilled_by"].as_str().unwrap().starts_with("agent:"));

    // Owner deletes the request cleanly.
    assert_eq!(ts.send("DELETE", &format!("{API}/coach-requests/{req_id}"), b(&w.owner), None).await.code(), 204);
}

#[tokio::test]
async fn program_guide_check_program_and_full_weekly_mcp_loop() {
    let w = world();
    let ts = &w.ts;
    let (_, tok1) = agent(ts, &w.owner, true);
    let (_, tok2) = agent(ts, &w.owner, true);

    // Read program_guide
    let (err, guide_text) = mcp(ts, &tok1, "program_guide", json!({})).await;
    assert!(!err, "{guide_text}");
    for word in ["weekly_schedule", "external_id", "check_program", "complete_request"] {
        assert!(guide_text.contains(word), "program_guide missing {word}");
    }

    // Profile asks for 3 days/week.
    let _ = ts
        .post(&format!("{API}/training-profiles"), b(&w.owner), &json!({"profile": {"typicalTrainingDaysPerWeek": 3}}))
        .await;

    // One saved workout with a distinct client app_id.
    let saved_w = ts
        .post(
            &format!("{API}/workouts"),
            b(&w.owner),
            &json!({
                "external_id": "client:saved-lower-a",
                "name": "Lower A",
                "segments": [{"id": "s1", "kind": "straight_sets", "items": [{"id": "i1", "type": "weight", "exerciseId": "erv-weight-exercise-squat-v1"}]}]
            }),
        )
        .await;
    assert_eq!(saved_w.code(), 201, "{}", said(&saved_w));
    let saved_server_id = id(&saved_w.json);

    // Agent 1 queues a new workout draft with external_id "client:draft-upper-a".
    let (err, w_draft_text) = mcp(
        ts,
        &tok1,
        "create_draft",
        json!({
            "household": "home",
            "record_type": "workout",
            "note": "New upper day",
            "content": {
                "external_id": "client:draft-upper-a",
                "name": "Upper A",
                "segments": [{"id": "seg-1", "kind": "straight_sets", "items": [{"id": "item-1", "type": "weight", "exerciseId": "erv-weight-exercise-bench-v1", "prescription": {"setCount": 3, "targetReps": 8}}]}]
            }
        }),
    )
    .await;
    assert!(!err, "{w_draft_text}");
    let w_draft_id = id(&parse_mcp_json(&w_draft_text));

    // Agent 1 checks a weekly program referencing both saved-lower-a and draft-upper-a.
    let good_program = json!({
        "name": "Upper / Lower Week",
        "weekly_schedule": [
            {"dayOfWeek": 1, "blocks": [{"id": "b1", "kind": "workout", "workoutId": "draft-upper-a", "title": "Upper A"}]},
            {"dayOfWeek": 2, "blocks": []},
            {"dayOfWeek": 3, "blocks": [{"id": "b2", "kind": "workout", "workoutId": "saved-lower-a", "title": "Lower A"}]},
            {"dayOfWeek": 4, "blocks": []},
            {"dayOfWeek": 5, "blocks": [{"id": "b3", "kind": "workout", "workoutId": "draft-upper-a", "title": "Upper A"}]},
            {"dayOfWeek": 6, "blocks": []},
            {"dayOfWeek": 7, "blocks": []}
        ]
    });
    let (err, check_text) = mcp(ts, &tok1, "check_program", json!({"household": "home", "program": good_program})).await;
    assert!(!err, "{check_text}");
    let checked = parse_mcp_json(&check_text);
    assert_eq!(checked["valid"], json!(true), "{checked}");
    assert_eq!(checked["planned_days"], json!(3));
    assert_eq!(checked["rest_days"], json!(4));
    assert_eq!(checked["referenced_pending_drafts"].as_array().unwrap().len(), 1);
    assert_eq!(checked["referenced_pending_drafts"][0]["draft_id"], json!(w_draft_id));

    // Cross-token isolation: token 2 cannot resolve token 1's pending workout draft.
    let (err, tok2_check_text) = mcp(ts, &tok2, "check_program", json!({"household": "home", "program": good_program})).await;
    assert!(!err, "{tok2_check_text}");
    let tok2_checked = parse_mcp_json(&tok2_check_text);
    assert_eq!(tok2_checked["valid"], json!(false), "{tok2_checked}");

    // Bad cases: camelCase weeklySchedule, server id instead of app_id, draft id instead of client id, unknown id.
    let bad_camel = json!({"name": "Bad", "weeklySchedule": []});
    let bad_camel_res = parse_mcp_json(&mcp(ts, &tok1, "check_program", json!({"household": "home", "program": bad_camel})).await.1);
    assert_eq!(bad_camel_res["valid"], json!(false));
    assert!(bad_camel_res["errors"][0]["message"].as_str().unwrap().contains("weekly_schedule"));

    let bad_ids = json!({
        "name": "Bad IDs",
        "weekly_schedule": [
            {"dayOfWeek": 1, "blocks": [{"id": "b1", "kind": "workout", "workoutId": saved_server_id}]},
            {"dayOfWeek": 2, "blocks": [{"id": "b2", "kind": "workout", "workoutId": w_draft_id}]},
            {"dayOfWeek": 3, "blocks": [{"id": "b3", "kind": "workout", "workoutId": "nope"}]},
            {"dayOfWeek": 4, "blocks": [{"id": "b4", "kind": "workout", "workoutId": "saved-lower-a"}, {"id": "b5", "kind": "workout", "workoutId": "saved-lower-a"}]},
            {"dayOfWeek": 5, "blocks": [{"id": "b6", "kind": "workout", "workoutId": "saved-lower-a"}]},
            {"dayOfWeek": 6, "blocks": [{"id": "b7", "kind": "workout", "workoutId": "saved-lower-a"}]}
        ]
    });
    let bad_res = parse_mcp_json(&mcp(ts, &tok1, "check_program", json!({"household": "home", "program": bad_ids})).await.1);
    assert_eq!(bad_res["valid"], json!(false));
    assert_eq!(bad_res["errors"].as_array().unwrap().len(), 3, "{bad_res}");
    let warns: Vec<&str> = bad_res["warnings"].as_array().unwrap().iter().filter_map(|x| x["code"].as_str()).collect();
    assert!(warns.contains(&"duplicate_workout_on_day"), "{bad_res}");
    assert!(warns.contains(&"consecutive_repeat"), "{bad_res}");
    assert!(warns.contains(&"profile_alignment"), "{bad_res}");

    // Agent 1 drafts the program; person approves the workout draft and program draft.
    let (err, p_draft_text) = mcp(
        ts,
        &tok1,
        "create_draft",
        json!({"household": "home", "record_type": "program", "content": good_program, "note": "Weekly split"}),
    )
    .await;
    assert!(!err, "{p_draft_text}");
    let p_draft_id = id(&parse_mcp_json(&p_draft_text));

    assert_eq!(ts.post(&format!("{API}/drafts/{w_draft_id}/done"), b(&w.owner), &json!({})).await.code(), 200);
    assert_eq!(ts.post(&format!("{API}/drafts/{p_draft_id}/done"), b(&w.owner), &json!({})).await.code(), 200);
    let workouts = ts.get(&format!("{API}/workouts"), b(&w.owner)).await.json["workouts"].clone();
    assert!(workouts.as_array().unwrap().iter().any(|x| x["external_id"] == json!("client:draft-upper-a")));
    let programs = ts.get(&format!("{API}/programs"), b(&w.owner)).await.json["programs"].clone();
    assert_eq!(programs.as_array().unwrap().len(), 1);
    assert_eq!(programs[0]["name"], json!("Upper / Lower Week"));
}
