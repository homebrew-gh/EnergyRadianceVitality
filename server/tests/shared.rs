//! [H10] The apps and the server agree: built-in lists, the ids of old sessions, and workout JSON.
//! The Kotlin half is `ServerSharedFilesTest` and `WorkoutSharedExamplesTest`, the TypeScript half
//! `workoutExamples.test.ts`; all read the same files.

mod common;
use common::*;

fn file(p: &str) -> Value {
    let p = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("..").join(p);
    serde_json::from_str(&std::fs::read_to_string(&p).unwrap_or_else(|e| panic!("{}: {e}", p.display()))).unwrap()
}

/// The app's own test compares these lists with the app's code. This one reads the stretches from the
/// app's file itself, and checks that every entry fits its record type.
#[tokio::test]
async fn catalogs_match() {
    let w = world();
    let ts = &w.ts;
    let app = file("app/src/main/assets/stretch_catalog.json");
    let mine = &erv::catalogs::all()[1].entries;
    let ids = |v: &[Value]| v.iter().map(id).collect::<Vec<_>>();
    assert_eq!(ids(mine), ids(app["stretches"].as_array().unwrap()));
    for (a, b) in mine.iter().zip(app["stretches"].as_array().unwrap()) {
        for (k, v) in b.as_object().unwrap() {
            assert_eq!(&a[k], v, "{}.{k}", id(a));
        }
    }
    let mut n = 0;
    for c in erv::catalogs::all() {
        let all: std::collections::HashSet<String> = c.entries.iter().map(id).collect();
        assert_eq!(all.len(), c.entries.len(), "{} has an id twice", c.rtype);
        assert!(c.version >= 1);
        for e in &c.entries {
            assert_eq!(erv::catalogs::entry(c.rtype, &id(e)), Some(e));
            let body = match c.rtype {
                "exercise" => json!({"name": e["name"], "muscle_group": e["muscleGroup"], "push_or_pull": e["pushOrPull"], "equipment": e["equipment"], "overrides_catalog": true}),
                "stretch" => json!({"name": e["name"], "category": e["category"], "procedure": e["procedure"], "requires_both_sides": e["requiresBothSides"], "target_body_parts": e["targetBodyParts"], "muscle_groups": e["muscleGroups"], "overrides_catalog": true}),
                _ => json!({"name": e["displayName"], "section": e["section"], "supports_treadmill_modality": e["supportsTreadmillModality"], "overrides_catalog": true}),
            };
            import(ts, &w.owner, "home", c.rtype, &id(e), body).await.unwrap_or_else(|_| panic!("{} {} doesn't fit its type", c.rtype, id(e)));
            n += 1;
        }
    }
    println!("[H10] {n} built-in entries");
    assert!(n >= 200 && erv::catalogs::entry("exercise", "no-such-id").is_none(), "[B19] only {n}");
}

#[test]
fn legacy_ids_match_kotlin() {
    let v = file("shared/test-cases/legacy_ids.json");
    let cases = v["cases"].as_array().unwrap();
    for c in cases {
        assert_eq!(erv::catalogs::legacy_id(c["type"].as_str().unwrap(), &c["session"]).as_deref(), c["id"].as_str(), "{c}");
    }
    assert!(cases.len() >= 15, "[B19] only {}", cases.len());
    assert_eq!(erv::catalogs::legacy_id("goal", &json!({})), None);
}

/// The server's part: a workout either app writes comes back from it as the same workout.
#[tokio::test]
async fn workout_json_round_trips_both_clients() {
    let w = world();
    let v = file("shared/test-cases/workout_examples.json");
    let mut n = 0;
    for x in v["workouts"].as_array().unwrap() {
        let mut body = json!({"external_id": format!("client:{}", x["id"].as_str().unwrap())});
        for (k, v) in x.as_object().unwrap() {
            if !["id", "createdAtEpochSeconds", "lastModifiedEpochSeconds"].contains(&k.as_str()) {
                body[k] = v.clone();
            }
        }
        let made = w.ts.create(b(&w.owner), "home", "workouts", body.clone()).await;
        for cred in [b(&w.owner), web(&w.owner)] {
            let back = w.ts.get(&url("home", "workout", &id(&made)), cred).await.json;
            for (k, v) in body.as_object().unwrap().iter().filter(|(k, _)| *k != "external_id") {
                assert_eq!(&back[k], v, "{}.{k}", x["id"]);
            }
        }
        n += 1;
    }
    assert!(n >= 3, "[B19] only {n}");
}
