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
