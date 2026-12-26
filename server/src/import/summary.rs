//! The report as a person reads it in a terminal. The same facts as the JSON, and nothing it lacks.

use std::fmt::Write;

use serde_json::Value;

/// Lists longer than this are cut short; the JSON has all of it.
const SHOWN: usize = 40;

fn plain(name: &str) -> String {
    let s = name.replace('_', " ");
    s[..1].to_uppercase() + &s[1..]
}

fn outcomes(v: &Value) -> String {
    let all: Vec<String> = v.as_object().into_iter().flatten().map(|(k, n)| format!("{n} {}", k.replace('_', " "))).collect();
    all.join(", ")
}

pub fn text(r: &Value) -> String {
    let mut o = String::new();
    let mut line = |s: String| {
        let _ = writeln!(o, "{s}");
    };
    let dry = r["dry_run"] == true;
    line(match (r["status"].as_str(), dry) {
        (Some("ok"), true) => "DRY RUN: everything adds up. Nothing was written.".into(),
        (Some("ok"), false) => "IMPORTED: everything adds up.".into(),
        _ if r["why"] == "incomplete" => "REFUSED: an export says it is incomplete. Nothing was written.".into(),
        _ => "REFUSED: the counts don't match the export. Nothing was written.".into(),
    });
    for (k, name) in [("phone", "Phone export"), ("relay", "Relay export")] {
        let f = &r[k];
        if f.is_null() {
            line(format!("{name}: none"));
            continue;
        }
        let whose = if f["key_known"] == true { "made with your Nostr key" } else { "names no Nostr key, so whose it is can't be checked" };
        line(format!("{name}: from {}, {whose}, {}", f["exported_at"].as_str().unwrap_or("?"), if f["complete"] == true { "complete" } else { "INCOMPLETE" }));
        for p in f["problems"].as_array().into_iter().flatten() {
            line(format!("  - {}", p.as_str().unwrap_or(&p.to_string())));
        }
    }
    for p in r["counts_off"].as_array().into_iter().flatten() {
        line(format!("  - {}", p.as_str().unwrap_or("")));
    }
    for (k, name) in [("types", "FROM THE PHONE"), ("relay_types", "FROM THE RELAYS")] {
        let Some(types) = r[k].as_object().filter(|t| !t.is_empty()) else { continue };
        line(format!("\n{name}{:>w$}  What happened", "In export", w = 45 - name.len()));
        for (t, v) in types {
            let days = match (v["first_day"].as_str(), v["last_day"].as_str()) {
                (Some(a), Some(b)) => format!("  ({a} to {b})"),
                _ => String::new(),
            };
            line(format!("{:<36}{:>9}  {}{days}", plain(t), v["in_export"], outcomes(&v["outcomes"])));
        }
    }
    if let Some(t) = r["totals"].as_object() {
        line("\nRECORDINGS AND PHOTOS".into());
        for (k, name, unit) in [("gps", "GPS routes", "points"), ("heart_rate", "Heart rate recordings", "samples"), ("photos", "Body photos", "")] {
            let (v, of) = (&t[k], |v: &Value, k: &str| if unit.is_empty() { String::new() } else { format!(" with {} {unit}", v[k]) });
            line(format!("{name}: {}{} in the export, {}{} stored, {} in entries that weren't written", v["in_export"], of(v, "points_in_export"), v["stored"], of(v, "points_stored"), v["in_entries_not_written"]));
        }
        let w = &t["whole_workout_heart_rate"];
        line(format!("Whole workout heart rate: {} copies in the export, {} stored, {} the same recording again", w["copies_in_export"], w["stored"], w["shared_recording"]));
    }
    if let Some(l) = r["lists"].as_object() {
        line("\nWORTH A LOOK".into());
        let files = r["files_left_out"]["held_back"].as_array();
        let mut any = false;
        for (k, name) in [
            ("only_on_the_relays", "Only On The Relays (imported; delete any you had removed)"), ("differences", "Different In The Two Exports (both copies are kept)"),
            ("changed_since_import", "Changed Since An Earlier Import (not overwritten)"), ("deleted", "Deleted Before (stay deleted)"), ("held_back", "Held Back"),
            ("unreadable", "Unreadable (kept as they are)"), ("unknown_types", "Unknown Types (kept as they are)"), ("in_progress", "Still In Progress On The Phone"),
        ] {
            let all: Vec<&Value> = l[k].as_array().into_iter().flatten().chain(files.into_iter().flatten().filter(|_| k == "held_back")).collect();
            if all.is_empty() {
                continue;
            }
            any = true;
            line(format!("{name}: {}", all.len()));
            for e in all.iter().take(SHOWN) {
                let why = e["why"].as_str().filter(|w| *w != "only_on_the_relays").map(|w| format!(": {w}")).unwrap_or_default();
                line(format!("  - {}, {}{why}", e["source"].as_str().unwrap_or(""), e["place"].as_str().unwrap_or("").replace('_', " ")));
            }
            if all.len() > SHOWN {
                line(format!("  - and {} more", all.len() - SHOWN));
            }
        }
        if !any {
            line("Nothing.".into());
        }
    }
    o
}
