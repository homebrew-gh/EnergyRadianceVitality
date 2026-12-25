//! What a phone entry becomes, and back (SCHEMA §8.4, INVARIANTS H5).

mod common;

use common::*;
use erv::import::map::{rebuild, row};
use serde_json::Map;

/// A full entry of every type as the phone writes it, with a key no app version knows.
fn entries() -> Vec<(&'static str, Value)> {
    let run = json!({"builtin": "RUN", "customTypeId": null, "customName": null, "displayLabel": "Run"});
    vec![
        ("exercise", json!({"id": "x-1", "name": "Moon Press", "muscleGroup": "chest", "pushOrPull": "push", "equipment": "barbell", "exercisePackId": "p", "hiitCapable": true, "timePerSetCapable": true, "repPerSetCapable": false})),
        ("stretch", json!({"id": "x-1", "name": "Comet Reach", "category": "hips", "requiresBothSides": true, "targetBodyParts": ["hips"], "procedure": "Reach.", "muscleGroups": ["glutes"], "defaultHoldSeconds": 40})),
        ("cardio_activity", json!({"id": "x-1", "name": "Dune Hopping", "optionalMet": 6.1})),
        ("workout", json!({"id": "x-1", "name": "Orbit", "description": "d", "sourceLabel": "s", "tags": ["a"], "segments": [{"id": "s"}], "createdAtEpochSeconds": 5})),
        ("program", json!({"id": "x-1", "name": "Lunar", "description": "d", "sourceLabel": "s", "weeklySchedule": [{"dayOfWeek": 1, "blocks": []}]})),
        ("program_mark", json!({"id": "x-1", "date": "2024-05-01", "programId": "p", "blockId": "b", "item": "0", "done": true})),
        ("weight_routine", json!({"id": "x-1", "name": "Push", "exerciseIds": ["a"], "notes": "n"})),
        ("cardio_routine", json!({"id": "x-1", "name": "Easy", "steps": [{"id": "1"}], "activity": run, "modality": "INDOOR_TREADMILL", "treadmill": {"speed": 6.2, "speedUnit": "MPH"}, "targetDurationMinutes": 30, "repeatDays": ["MONDAY"], "notes": "n"})),
        ("cardio_quick_launch", json!({"id": "x-1", "name": "Quick", "activity": run, "modality": "OUTDOOR", "treadmill": {"speed": 1.0}, "timerMode": "COUNT_DOWN", "countDownMinutes": 20, "outdoorPaceSpeed": 5.5, "outdoorPaceSpeedUnit": "KMH", "defaultRuckLoadKg": 9.07})),
        ("stretch_routine", json!({"id": "x-1", "name": "Evening", "stretchIds": ["a"], "holdSecondsPerStretch": 20, "holdSecondsByStretchId": {"a": 60}, "gapSeconds": 5, "settleAndRest": true})),
        ("weight_workout", json!({"id": "x-1", "date": "2024-05-01", "source": "LIVE", "startedAtEpochSeconds": T0, "finishedAtEpochSeconds": T0 + 9, "durationSeconds": 9, "routineId": "r", "routineName": "Push", "entries": [{"exerciseId": "a", "sets": [{"reps": 5, "weightKg": 61.23496995}]}], "estimatedKcal": 101.5, "heartRate": {"avgBpm": 120}, "heartRateExerciseSegments": [{"exerciseId": "a"}]})),
        ("cardio_session", json!({"id": "x-1", "date": "2024-05-01", "activity": run, "modality": "OUTDOOR", "treadmill": {"speed": 1.0}, "durationMinutes": 60, "distanceMeters": 9876.54321, "estimatedKcal": 700.25, "routineId": "r", "routineName": "Easy", "source": "IMPORTED", "startEpochSeconds": T0, "endEpochSeconds": T0 + 3600, "loggedAtEpochSeconds": T0 + 3601, "heartRate": {"avgBpm": 140}, "segments": [{"id": "s"}], "splits": [{"orderIndex": 0}], "routeImageUrl": "https://example.test/r", "ruckLoadKg": 9.07, "elevationGainMeters": 12.5, "elevationLossMeters": 11.25, "erg": {"source": "concept2_pm"}})),
        ("stretch_session", json!({"id": "x-1", "date": "2024-05-01", "routineId": "r", "routineName": "Evening", "stretchIds": ["a"], "totalMinutes": 12, "loggedAtEpochSeconds": T0})),
        ("workout_run", json!({"id": "x-1", "date": "2024-05-01", "workoutId": "w", "workoutName": "Orbit", "displayRef": "W-1", "startedAtEpochSeconds": T0, "finishedAtEpochSeconds": T0 + 9, "heartRate": {"avgBpm": 120}})),
        ("unified_session", json!({"id": "x-1", "date": "2024-05-01", "displayRef": "U-1", "routineId": "r", "routineName": "Mix", "startedAtEpochSeconds": T0, "finishedAtEpochSeconds": T0 + 9, "blocks": [{"blockId": "b"}], "heartRate": {"avgBpm": 99}})),
        ("unified_routine", json!({"id": "x-1", "name": "Mix", "notes": "n", "blocks": []})),
        ("heat_cold_session", json!({"id": "x-1", "date": "2024-05-01", "mode": "SAUNA", "durationSeconds": 900, "tempValue": 175.5, "tempUnit": "FAHRENHEIT", "loggedAtEpochSeconds": T0, "contrastId": "c"})),
        ("light_device", json!({"id": "x-1", "name": "Panel", "brand": "Acme", "deviceType": "BLUE_UV", "wavelengths": "660", "powerOutput": "100 W", "recommendedDurationMinutes": 10, "notes": "n"})),
        ("light_routine", json!({"id": "x-1", "name": "Morning", "timeOfDay": "NIGHT", "durationMinutes": 10, "deviceId": "d", "repeatDays": ["FRIDAY"], "notes": "n"})),
        ("light_session", json!({"id": "x-1", "date": "2024-05-01", "minutes": 10, "deviceId": "d", "deviceName": "Panel", "routineId": "r", "routineName": "Morning", "loggedAtEpochSeconds": T0})),
        ("supplement", json!({"id": "x-1", "name": "Stardust", "brand": "Acme", "dosagePlan": {"amount": 5.5}, "notes": "n", "productId": "1", "info": {"source": "dsld"}})),
        ("supplement_routine", json!({"id": "x-1", "name": "Breakfast", "timeOfDay": "NIGHT", "steps": [{"supplementId": "s"}], "notes": "n"})),
        ("supplement_log", json!({"id": "x-1", "date": "2024-05-01", "kind": "routine", "routineId": "r", "routineName": "Breakfast", "takenAtEpochSeconds": T0, "stepIntakes": [{"supplementId": "s"}]})),
        ("fast", json!({"id": "x-1", "targetDays": 1, "startedAtEpochSeconds": T0, "targetEndEpochSeconds": T0 + 9, "status": "COMPLETED", "endedAtEpochSeconds": T0 + 9, "mood": "GOOD", "weight": "180", "notes": "n", "kind": "INTERMITTENT", "protocolLabel": "16:8", "fastingHours": 16, "eatingHours": 8, "targetHours": 2})),
        ("body_day", json!({"id": "x-1", "date": "2024-05-01", "weightKg": 80.739448, "measurementsCm": {"WAIST": 81.28}, "note": "n"})),
        ("reminder", json!({"id": "x-1", "routineId": "r", "routineName": "Push", "enabled": true, "hour": 7, "minute": 30, "frequency": "WEEKLY", "repeatDays": ["MONDAY"]})),
        ("goal", json!({"id": "x-1", "title": "Lift", "metricType": "strength_workouts", "target": 3, "cardioFilter": "cycling", "selected": false})),
        ("equipment", json!({"id": "x-1", "name": "Bar", "modalities": ["CARDIO"], "catalogKind": "BARBELL", "barbell": {"barType": "OLYMPIC_MENS"}})),
        ("training_profile", json!({"id": "x-1", "profileVersion": 2, "primaryGoal": "strength"})),
        ("standard", json!({"id": "x-1", "name": "Moon", "description": "d", "source": {"label": "l", "url": "u"}, "events": [{"id": "e"}]})),
        ("standard_result", json!({"id": "x-1", "date": "2024-05-01", "standardId": "s", "eventId": "e", "value": 100.25, "note": "n"})),
        ("coach_review", json!({"id": "x-1", "kind": "weekly", "weekStart": "2024-04-29", "generatedAtEpochSeconds": T0, "periodLabel": "Week", "periodStart": "2024-04-29", "periodEnd": "2024-05-05", "weightUnit": "lb", "model": "m", "promptVersion": "1", "review": {"headline": "h"}, "liftTargets": [{"name": "n"}]})),
    ]
}

/// The record's own fields, and everything it keeps beside them, as the server splits a body.
fn split(t: &str, body: Map<String, Value>) -> (Map<String, Value>, Map<String, Value>) {
    let app = erv::app();
    let rt = app.record(t).unwrap();
    body.into_iter().partition(|(k, _)| rt.field(k).is_some())
}

#[test]
fn every_type_comes_back_as_it_was() {
    let app = erv::app();
    let all = entries();
    let names = |it: Vec<&'static str>| it.into_iter().collect::<std::collections::BTreeSet<_>>();
    assert_eq!(names(all.iter().map(|e| e.0).collect()), names(TYPES.iter().map(|t| t.0).collect()), "one of each");
    for (t, mut entry) in all {
        // Unknown keys: a plain one, and ones whose names the record or the crate already uses.
        for k in ["futureKey", "version", "deleted", "visibility", "files", "share_detail", "owner_user_id"] {
            entry[k] = json!({"kept": [1, 2.5]});
        }
        let rt = app.record(t).unwrap();
        let entry = entry.as_object().unwrap().clone();
        let (fields, kept) = split(t, row(rt, &entry));
        let back = rebuild(rt, "x-1", &fields, &kept);
        for (k, v) in &entry {
            assert_eq!(back.get(k), Some(v), "{t}: {k}");
        }
        assert_eq!(back.len(), entry.len(), "{t}: {back:?}");
        assert!(!kept.contains_key("visibility") && !kept.contains_key("files") && !fields.contains_key("share_detail"), "{t}: a stray key took effect");
    }
}

/// The smallest entry the app would read becomes a record the server takes.
#[tokio::test(flavor = "multi_thread")]
async fn every_type_is_accepted_by_the_server() {
    let w = world();
    let app = erv::app();
    let mut took = 0;
    for (t, entry) in entries() {
        let mut body = row(app.record(t).unwrap(), entry.as_object().unwrap());
        body.insert("visibility".into(), json!("private"));
        let id = match t {
            "body_day" => "day-2024-05-01",
            "training_profile" => "me",
            "coach_review" => "week-2024-04-29",
            _ => "x-1",
        };
        if let Err(e) = import(&w.ts, &w.owner, "home", t, id, Value::Object(body)).await {
            panic!("{t}: {e}");
        }
        took += 1;
    }
    assert_eq!(took, 32);
}

#[test]
fn a_catalog_activity_and_missing_keys() {
    let app = erv::app();
    let r = |t: &str, v: Value| row(app.record(t).unwrap(), v.as_object().unwrap());
    let a = r("cardio_activity", json!({"id": "RUN", "displayName": "Running", "section": "steady"}));
    assert_eq!((&a["name"], &a["section"]), (&json!("Running"), &json!("steady")));
    let s = r("cardio_session", json!({"id": "a", "date": "2024-05-01", "activity": {"displayLabel": "Run"}, "durationMinutes": 1, "routineName": null}));
    assert_eq!((&s["modality"], &s["source"]), (&json!("OUTDOOR"), &json!("MANUAL")));
    assert!(!s.contains_key("routine_name"));
    // A time no calendar holds is kept as it was, not lost.
    let f = r("fast", json!({"id": "a", "startedAtEpochSeconds": i64::MAX}));
    assert_eq!(f["imported"]["startedAtEpochSeconds"], json!(i64::MAX));
}
