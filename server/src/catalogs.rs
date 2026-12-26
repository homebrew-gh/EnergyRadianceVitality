//! The built-in exercises, stretches and cardio activities (SCHEMA §2.1), and the ids the app gives old
//! entries that have none. The lists are generated from the app: a test there fails when they differ
//! (`ServerSharedFilesTest`), and rewrites them when asked.

use std::sync::LazyLock;

use md5::{Digest, Md5};
use serde_json::Value;

/// A built-in list: the record type a changed entry becomes, and its entries as the app writes them.
pub struct Catalog {
    pub rtype: &'static str,
    pub version: i64,
    pub entries: Vec<Value>,
}

fn read(rtype: &'static str, json: &str) -> Catalog {
    let v: Value = serde_json::from_str(json).expect("a built-in list is JSON");
    Catalog { rtype, version: v["catalogVersion"].as_i64().unwrap_or(0), entries: v["entries"].as_array().cloned().unwrap_or_default() }
}

static ALL: LazyLock<[Catalog; 3]> = LazyLock::new(|| {
    [
        read("exercise", include_str!("../catalogs/exercises.json")),
        read("stretch", include_str!("../catalogs/stretches.json")),
        read("cardio_activity", include_str!("../catalogs/cardio_activities.json")),
    ]
});

pub fn all() -> &'static [Catalog] {
    &*ALL
}

/// The built-in entry with this id, if there is one.
pub fn entry(rtype: &str, id: &str) -> Option<&'static Value> {
    all().iter().find(|c| c.rtype == rtype)?.entries.iter().find(|e| e["id"].as_str() == Some(id))
}

/// The id the app works out for a session stored before sessions had ids
/// (`stableLegacyHeatColdSessionId` and its two siblings). `entry` is the session as the phone stored it.
pub fn legacy_id(rtype: &str, entry: &Value) -> Option<String> {
    let text = |k: &str| entry[k].as_str().unwrap_or("").to_string();
    let int = |k: &str| entry[k].as_i64().map(|n| n.to_string());
    let at = int("loggedAtEpochSeconds")?;
    let parts = match rtype {
        "heat_cold_session" => vec![at, int("durationSeconds")?, entry["tempValue"].as_f64().map(kotlin_double).unwrap_or_default(), text("tempUnit")],
        "light_session" => vec![at, int("minutes")?, text("routineId"), text("deviceId"), text("routineName"), text("deviceName")],
        "stretch_session" => {
            let ids: Vec<&str> = entry["stretchIds"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
            vec![at, int("totalMinutes").unwrap_or_else(|| "0".into()), text("routineId"), text("routineName"), ids.join(",")]
        }
        _ => return None,
    };
    // Java's `UUID.nameUUIDFromBytes`: MD5 with the version and variant bits set, and no namespace.
    let hash: [u8; 16] = Md5::digest(parts.join("\0").as_bytes()).into();
    Some(uuid::Builder::from_md5_bytes(hash).into_uuid().to_string())
}

/// `Double.toString` in Kotlin and Java: plain from a thousandth up to ten million, `1.0E7` beyond.
fn kotlin_double(v: f64) -> String {
    if v == 0.0 || (1e-3..1e7).contains(&v.abs()) {
        return format!("{v:?}");
    }
    let s = format!("{v:e}");
    let (digits, exp) = s.split_once('e').unwrap_or((&s, "0"));
    format!("{digits}{}E{exp}", if digits.contains('.') { "" } else { ".0" })
}
