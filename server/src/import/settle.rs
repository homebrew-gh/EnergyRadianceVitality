//! What happens to every entry of both exports (SCHEMA §8.3, §8.5). It decides from the exports and
//! what earlier runs did, and writes nothing.

use std::collections::{BTreeMap, HashMap};

use serde_json::{json, Map, Value};

use super::map;
use super::phone::{Item, Kept, Phone, RunHeartRate};
use super::relay::Relay;

type Obj = Map<String, Value>;
pub type Key = (&'static str, String);

/// What an earlier run did with an entry.
#[derive(Clone)]
pub struct Prior {
    pub hash: String,
    pub outcome: String,
    pub why: Option<String>,
}

/// One entry of one export, and what became of it.
pub struct Fate {
    pub source: &'static str,
    pub rtype: &'static str,
    pub counted: String,
    pub place: String,
    pub app_id: String,
    pub hash: String,
    pub outcome: &'static str,
    pub why: Option<String>,
    /// An entry that became no record.
    pub kept: Option<Value>,
    /// The copy that wasn't used.
    pub other: Option<Value>,
}

/// A record to write.
pub struct Write {
    pub item: Item,
    /// Its fate's place in the list.
    pub fate: usize,
}

#[derive(Default)]
pub struct Plan {
    pub fates: Vec<Fate>,
    pub writes: Vec<Write>,
    /// Deleted entries: (type, app id, second).
    pub gone: Vec<(&'static str, String, i64)>,
    /// Copies of a run's heart rate that added nothing.
    pub shared_copies: usize,
}

/// Types with one record per day, week or person. A second entry with the same id can't be another record.
const ONE_EACH: &[&str] = &["body_day", "coach_review", "training_profile"];

/// Types whose entries say when they were last changed. For the rest the phone's copy is used.
const TIMED: &[&str] = &["workout", "program", "weight_routine", "program_mark", "body_day", "fast", "heat_cold_session", "standard_result", "training_profile"];


fn known(outcome: &str) -> &'static str {
    const ALL: &[&str] = &[
        "written", "already_present", "changed_since_import", "same_in_both", "other_copy_used", "deleted", "held_back", "in_catalog", "shared_recording",
        "in_progress", "unreadable_kept", "dropped", "refused_unknown_type",
    ];
    ALL.iter().find(|o| **o == outcome).copied().unwrap_or("held_back")
}

pub fn changed_at(i: &Item) -> Option<i64> {
    let logged = || (i.rtype == "heat_cold_session").then(|| i.entry.get("loggedAtEpochSeconds").and_then(Value::as_i64)).flatten();
    i.modified.or_else(logged)
}

fn content(i: &Item) -> Value {
    let files: Vec<Value> = i.files.iter().map(|f| json!({"role": f.role, "content_sha256": f.content_sha256, "item_count": f.count, "app_id": f.app_id})).collect();
    json!({"entry": i.entry, "link": i.link, "files": files})
}

fn fate(source: &'static str, i: &Item, outcome: &'static str) -> Fate {
    Fate {
        source,
        rtype: i.rtype,
        counted: i.counted.into(),
        place: format!("{} {}", i.counted, i.n),
        app_id: i.app_id.clone(),
        hash: i.hash.clone(),
        outcome,
        why: None,
        kept: None,
        other: None,
    }
}

/// Decide everything. `here` says whether the server already holds, or has deleted, this app id.
pub fn settle(phone: &Phone, relay: Option<&Relay>, prior: &HashMap<(String, String, String), Prior>, here: &dyn Fn(&Item) -> Option<&'static str>) -> Plan {
    let mut p = Plan::default();
    let mut markers = phone.deleted.clone();
    let mut others: HashMap<Key, &Item> = HashMap::new();
    if let Some(r) = relay {
        for (k, at) in &r.from.deleted {
            let have = markers.entry(k.clone()).or_insert(*at);
            *have = at.max(have).to_owned();
        }
        others = r.from.items.iter().map(|i| ((i.rtype, i.app_id.clone()), i)).collect();
    }
    let before = |source: &str, i: &Item| prior.get(&(source.to_string(), i.rtype.to_string(), i.app_id.clone()));
    // A repeated id's copies are the same entry to a marker.
    let marker = |i: &Item| {
        let id = i.app_id.split('~').next().unwrap_or(&i.app_id).to_string();
        markers.get(&(i.rtype, id)).copied().filter(|at| *at >= changed_at(i).unwrap_or(0))
    };

    let first: HashMap<(&str, &str), &str> = phone.items.iter().filter(|i| ONE_EACH.contains(&i.rtype)).map(|i| ((i.rtype, i.app_id.as_str()), i.hash.as_str())).collect();
    for i in &phone.items {
        let other = others.remove(&(i.rtype, i.app_id.clone()));
        let mut f = fate("phone", i, "written");
        let mut g = other.map(|o| fate("relay", o, "same_in_both"));
        let (own, theirs) = (before("phone", i), before("relay", i));
        // A copy settled before with the same content stays as it was settled.
        let told = other.zip(theirs).filter(|(o, b)| b.outcome != "already_present" && b.hash == o.hash).map(|(_, b)| known(&b.outcome));
        let diff = other.map(|o| map::differing(i.rtype, &i.entry, &o.entry)).unwrap_or_default();
        let used = |g: &mut Option<Fate>, o: Option<&Item>| {
            if let (Some(g), Some(o), false) = (g.as_mut(), o, diff.is_empty()) {
                g.outcome = "other_copy_used";
                g.why = Some(diff.join(", "));
                g.other = Some(content(o));
            }
        };
        let newer = other.is_some_and(|o| {
            !diff.is_empty() && TIMED.contains(&i.rtype) && o.note.is_none() && changed_at(o).unwrap_or(0) > changed_at(i).unwrap_or(0)
        });
        let twin = i.app_id.split_once('~').filter(|_| ONE_EACH.contains(&i.rtype)).and_then(|(id, _)| first.get(&(i.rtype, id)));
        if let Some(twin) = twin {
            // The app keeps the newest weekly review twice.
            if *twin == i.hash {
                f.outcome = "same_in_both";
            } else {
                f.outcome = "held_back";
                f.why = Some("another entry has the same id".into());
                f.kept = Some(content(i));
            }
        } else if own.is_some_and(|b| matches!(b.outcome.as_str(), "written" | "other_copy_used")) {
            // Imported before, whichever copy was used then.
            f.outcome = if own.is_some_and(|b| b.hash == i.hash) { "already_present" } else { "changed_since_import" };
            used(&mut g, other);
        } else if own.is_none() && theirs.is_some_and(|b| b.outcome == "written") {
            // Imported from the relays, before the phone's export had it.
            f.outcome = if other.is_some() && diff.is_empty() && i.files.is_empty() { "already_present" } else { "changed_since_import" };
            used(&mut g, other);
        } else if let Some(b) = own.filter(|b| b.hash == i.hash) {
            f.outcome = known(&b.outcome);
            f.why = b.why.clone();
        } else if let Some(at) = marker(i).filter(|_| other.is_none_or(|o| marker(o).is_some())) {
            f.outcome = "deleted";
            f.kept = Some(content(i));
            p.gone.push((i.rtype, i.app_id.clone(), at));
            if let (Some(g), Some(o)) = (g.as_mut(), other) {
                g.outcome = "deleted";
                g.kept = Some(content(o));
            }
        } else if let Some(there) = here(i) {
            f.outcome = there;
            if there == "deleted" {
                f.kept = Some(content(i));
            }
            used(&mut g, other);
        } else if map::built_in(i.rtype, &i.app_id, &i.entry) && diff.is_empty() {
            f.outcome = "in_catalog";
            if let Some(g) = &mut g {
                g.outcome = "in_catalog";
            }
        } else if let (true, Some(o), Some(g)) = (newer, other, g.as_mut()) {
            // The relay copy was changed last; the phone still gives what only it has.
            f.outcome = "other_copy_used";
            f.why = Some(diff.join(", "));
            f.other = Some(content(i));
            g.outcome = "written";
            let mut item = i.clone();
            item.entry = map::merged(&i.entry, &o.entry);
            item.modified = o.modified;
            p.writes.push(Write { item, fate: p.fates.len() + 1 });
        } else {
            used(&mut g, other);
            p.writes.push(Write { item: i.clone(), fate: p.fates.len() });
        }
        if let (Some(g), Some(b)) = (g.as_mut(), theirs) {
            if told.is_some_and(|t| t != "written") {
                g.why = b.why.clone();
            }
            g.outcome = match told {
                Some("written") => "already_present",
                Some(o) => o,
                None if b.outcome == "written" => "changed_since_import",
                None => g.outcome,
            };
        }
        p.fates.push(f);
        p.fates.extend(g);
    }

    for o in relay.into_iter().flat_map(|r| &r.from.items) {
        if others.remove(&(o.rtype, o.app_id.clone())).is_none() {
            continue;
        }
        let mut g = fate("relay", o, "written");
        let signed = relay.and_then(|r| r.gone.get(&(o.rtype, o.app_id.clone()))).copied().filter(|at| *at >= o.seen.unwrap_or(0));
        let b = before("relay", o);
        if let Some(b) = b.filter(|b| b.outcome == "written") {
            g.outcome = if b.hash == o.hash { "already_present" } else { "changed_since_import" };
        } else if let Some(b) = b.filter(|b| b.hash == o.hash && !["same_in_both", "other_copy_used"].contains(&b.outcome.as_str())) {
            g.outcome = known(&b.outcome);
            g.why = b.why.clone();
        } else if let Some(at) = marker(o).or(signed) {
            g.outcome = "deleted";
            g.kept = Some(content(o));
            p.gone.push((o.rtype, o.app_id.clone(), at));
        } else if let Some(there) = here(o) {
            g.outcome = there;
            if there == "deleted" {
                g.kept = Some(content(o));
            }
        } else if o.note == Some("leftover") {
            g.outcome = "held_back";
            g.why = Some("leftover".into());
            g.kept = Some(content(o));
        } else if map::built_in(o.rtype, &o.app_id, &o.entry) {
            g.outcome = "in_catalog";
        } else {
            g.why = Some(if o.note == Some("incomplete") { "only_on_the_relays, incomplete" } else { "only_on_the_relays" }.into());
            p.writes.push(Write { item: o.clone(), fate: p.fates.len() });
        }
        p.fates.push(g);
    }
    // Markers for entries neither file holds: a later export may.
    for ((t, id), at) in &markers {
        if !p.gone.iter().any(|g| g.0 == *t && g.1 == *id) && !p.fates.iter().any(|f| f.rtype == *t && f.app_id == *id) {
            p.gone.push((t, id.clone(), *at));
        }
    }
    for (source, kept) in [("phone", Some(&phone.kept)), ("relay", relay.map(|r| &r.from.kept))] {
        let counts = if source == "phone" { Some(&phone.counts) } else { relay.map(|r| &r.from.counts) };
        for k in kept.into_iter().flatten() {
            let mut f = rest(source, k);
            // An entry of a counted list, that became no item.
            if let Some((list, _)) = k.place.rsplit_once(' ').filter(|(l, _)| counts.is_some_and(|c| c.contains_key(*l))) {
                f.counted = list.into();
            }
            p.fates.push(f);
        }
    }
    p
}

fn rest(source: &'static str, k: &Kept) -> Fate {
    let hash = homebrew_server::util::sha256_hex(k.text.as_deref().unwrap_or(k.outcome).as_bytes());
    Fate {
        source,
        rtype: "",
        counted: String::new(),
        place: k.place.clone(),
        app_id: k.place.clone(),
        hash,
        outcome: k.outcome,
        why: None,
        kept: k.text.as_ref().map(|t| json!(t)),
        other: None,
    }
}

/// One `workout_run` per composed workout (SCHEMA §8.4), from the links its parts carry. The parts
/// must already be in `writes`; their links become fields here.
pub fn runs(p: &mut Plan, heart_rates: &[&RunHeartRate], workout_names: &HashMap<String, String>) -> Vec<Item> {
    struct Run {
        link: Obj,
        days: Vec<String>,
        from: Option<i64>,
        to: Option<i64>,
        n: usize,
    }
    let mut runs: BTreeMap<String, Run> = BTreeMap::new();
    for w in &mut p.writes {
        let Some(link) = w.item.link.clone() else { continue };
        let text = |k: &str| link.get(k).and_then(Value::as_str).unwrap_or("").to_string();
        let id = super::phone::usable_id(&text("sessionId"));
        let int = |ks: [&str; 2]| ks.iter().find_map(|k| w.item.entry.get(*k).and_then(Value::as_i64)).filter(|n| *n > 0);
        let (from, to) = (int(["startedAtEpochSeconds", "startEpochSeconds"]), int(["finishedAtEpochSeconds", "endEpochSeconds"]));
        let n = runs.len() + 1;
        let run = runs.entry(id).or_insert_with(|| Run { link: link.clone(), days: vec![], from: None, to: None, n });
        run.days.extend(w.item.entry.get("date").and_then(Value::as_str).map(str::to_string));
        run.from = [run.from, from].into_iter().flatten().min();
        run.to = run.to.max(to);
        // Where a part disagrees with its run, or says more, its own words are kept.
        let odd: Obj = link
            .iter()
            .filter(|(k, v)| !["sessionId", "segmentId", "itemId"].contains(&k.as_str()) && !v.is_null() && run.link.get(*k) != Some(v))
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();
        if !odd.is_empty() {
            w.item.entry.insert("workoutLinkOwn".into(), Value::Object(odd));
        }
    }
    let mut out = vec![];
    for (id, run) in runs {
        let mut copies: Vec<&RunHeartRate> = heart_rates.iter().copied().filter(|h| h.run == id).collect();
        // The longest is the run's.
        copies.sort_by_key(|h| std::cmp::Reverse(h.file.count));
        let mut e = Obj::new();
        let part = |k: &str| run.link.get(k).cloned().unwrap_or(json!(""));
        let workout = part("workoutId");
        e.insert("id".into(), json!(id));
        e.insert("date".into(), json!(run.days.iter().min()));
        e.insert("workoutName".into(), json!(workout.as_str().and_then(|w| workout_names.get(w))));
        e.insert("workoutId".into(), workout);
        e.insert("displayRef".into(), part("displayRef"));
        e.insert("startedAtEpochSeconds".into(), json!(run.from));
        e.insert("finishedAtEpochSeconds".into(), json!(run.to));
        if let Some(h) = copies.first() {
            e.insert("heartRate".into(), Value::Object(h.summary.clone()));
        }
        // What the link itself had that a run has no field for.
        for (k, v) in &run.link {
            if !["sessionId", "workoutId", "segmentId", "itemId", "displayRef"].contains(&k.as_str()) && !v.is_null() {
                e.entry(k.clone()).or_insert(v.clone());
            }
        }
        let mut files: Vec<super::phone::Detail> = vec![];
        for h in &copies {
            if !files.iter().any(|f| f.content_sha256 == h.file.content_sha256) {
                files.push(h.file.clone());
            }
        }
        p.shared_copies += copies.len() - files.len();
        let hash = homebrew_server::util::sha256_hex(json!([super::phone::sorted(&Value::Object(e.clone())), files.iter().map(|f| &f.content_sha256).collect::<Vec<_>>()]).to_string().as_bytes());
        out.push(Item { rtype: "workout_run", counted: "workout_runs", n: run.n, app_id: id, entry: e, files, link: None, hash, created: run.from, modified: None, seen: None, note: None });
    }
    out
}
