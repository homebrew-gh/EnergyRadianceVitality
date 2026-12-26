//! Putting split ERV data back together for the export: day logs that were
//! split over `…/session/<id>` addresses, and the workout library that is an
//! index plus one address per workout (and per segment for large workouts).
//!
//! The rules are the apps' own (`WeightSync.kt`, `CardioSync.kt`,
//! `WorkoutSync.kt`, `workoutTraining.ts`), except that nothing is dropped in
//! silence: whatever the apps would hide is kept here with the reason.
//! Entries are embedded byte for byte, so unknown fields and number formats
//! survive.

use std::collections::{BTreeMap, HashSet};

use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use serde_json::Value;

use crate::erv_tags::{WORKOUTS_LIBRARY_D_TAG, WORKOUTS_LIBRARY_WORKOUT_PREFIX};

type Fields = BTreeMap<String, Box<RawValue>>;

#[derive(Debug, Clone)]
pub enum Payload {
    /// The decrypted JSON text.
    Live(String),
    Tombstone,
    Failed,
}

/// The latest version of one address.
#[derive(Debug, Clone)]
pub struct Piece {
    pub d_tag: String,
    pub event_id: String,
    pub created_at: u64,
    pub payload: Payload,
}

#[derive(Debug, Clone, Serialize)]
pub struct Source {
    pub d_tag: String,
    pub event_id: String,
    pub created_at: u64,
}

impl Source {
    fn of(piece: &Piece) -> Self {
        Self {
            d_tag: piece.d_tag.clone(),
            event_id: piece.event_id.clone(),
            created_at: piece.created_at,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct Day {
    pub date: String,
    /// The day's workouts or sessions, one per id.
    pub items: Vec<Box<RawValue>>,
    pub sources: Vec<Source>,
    /// Addresses of this day that could not be read.
    pub failed: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct DayList {
    /// The payload key the items come from: `workouts` or `sessions`.
    pub items_key: String,
    pub days: Vec<Day>,
    #[serde(skip)]
    pub summary: DaySummary,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct DaySummary {
    pub items: usize,
    pub days_with_items: usize,
    pub first_day: Option<String>,
    pub last_day: Option<String>,
    /// Days put together from `…/session/…` addresses.
    pub split_days: usize,
    /// Days that have both a whole log and split ones. One may be left over
    /// from an earlier save, so such a day can hold something deleted since.
    pub whole_and_split_days: Vec<String>,
    /// Extra copies of an item already counted; the newest copy is kept.
    pub repeated: usize,
    /// Of those, how many said something different from the copy kept.
    pub repeated_differing: usize,
    pub without_id: usize,
    pub failed: Vec<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct LibraryWorkout {
    pub id: String,
    /// `listed`: in the library index, shown by the apps.
    /// `unlisted_newer`: not in the index but newer than it, shown by the phone.
    /// `leftover`: not in the index and older than it, hidden by the apps.
    /// `deleted`: removed by a delete marker.
    pub status: &'static str,
    pub complete: bool,
    /// Segments the workout names that are on no relay (or unreadable).
    pub missing_segments: Vec<String>,
    pub workout: Box<RawValue>,
    pub sources: Vec<Source>,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct Library {
    pub workouts: Vec<LibraryWorkout>,
    /// Workout id to the Unix second it was deleted.
    pub deleted_workouts: BTreeMap<String, i64>,
    #[serde(skip)]
    pub summary: LibrarySummary,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct LibrarySummary {
    /// Workouts the apps show.
    pub items: usize,
    /// Index ids with no readable workout anywhere, and not marked deleted.
    pub missing: Vec<String>,
    /// `<workout id>/<segment id>` for each missing segment.
    pub missing_segments: Vec<String>,
    pub leftover: usize,
    pub deleted: usize,
    pub delete_markers: usize,
    /// Segment addresses no workout uses.
    pub unused_segments: usize,
    pub failed: Vec<String>,
}

/// An entry's own id, when it has a usable one.
fn id_of(item: &RawValue) -> Option<String> {
    #[derive(Deserialize)]
    struct WithId {
        id: Option<String>,
    }
    serde_json::from_str::<WithId>(item.get())
        .ok()?
        .id
        .filter(|id| !id.trim().is_empty())
}

/// The list under `key`; a missing or null list is an empty one. `None` when
/// the text is not an object or the value is not a list.
fn list_under(text: &str, key: &str) -> Option<Vec<Box<RawValue>>> {
    let fields: Fields = serde_json::from_str(text).ok()?;
    match fields.get(key) {
        None => Some(Vec::new()),
        Some(raw) if raw.get() == "null" => Some(Vec::new()),
        Some(raw) => serde_json::from_str(raw.get()).ok(),
    }
}

fn same_json(a: &RawValue, b: &RawValue) -> bool {
    a.get() == b.get()
        || matches!(
            (serde_json::from_str::<Value>(a.get()), serde_json::from_str::<Value>(b.get())),
            (Ok(a), Ok(b)) if a == b
        )
}

/// One day per date under `prefix`, its items united by id like the apps do.
/// Where copies differ the newest event wins.
pub fn assemble_days(prefix: &str, items_key: &str, pieces: &[Piece]) -> DayList {
    let mut by_date: BTreeMap<String, Vec<&Piece>> = BTreeMap::new();
    for piece in pieces {
        let Some(rest) = piece.d_tag.trim().strip_prefix(prefix) else {
            continue;
        };
        let date = rest.split('/').next().unwrap_or(rest);
        by_date.entry(date.to_string()).or_default().push(piece);
    }

    let mut out = DayList {
        items_key: items_key.to_string(),
        ..Default::default()
    };
    let summary = &mut out.summary;
    for (date, mut pieces) in by_date {
        let is_split = |p: &Piece| p.d_tag.trim().len() > prefix.len() + date.len();
        // Newest first, so the first copy of an id is the one to keep.
        pieces.sort_by(|a, b| {
            b.created_at
                .cmp(&a.created_at)
                .then_with(|| a.d_tag.cmp(&b.d_tag))
        });
        let mut kept: Vec<(u64, Option<String>, Box<RawValue>)> = Vec::new();
        let mut sources = Vec::new();
        let mut failed = Vec::new();
        let (mut whole, mut split) = (false, false);
        for piece in pieces {
            let text = match &piece.payload {
                Payload::Live(text) => text,
                Payload::Tombstone => continue,
                Payload::Failed => {
                    failed.push(piece.d_tag.clone());
                    continue;
                }
            };
            let Some(items) = list_under(text, items_key) else {
                failed.push(piece.d_tag.clone());
                continue;
            };
            sources.push(Source::of(piece));
            if !items.is_empty() {
                if is_split(piece) {
                    split = true;
                } else {
                    whole = true;
                }
            }
            for item in items {
                let id = id_of(&item);
                match &id {
                    None => summary.without_id += 1,
                    Some(id) => {
                        let earlier = kept.iter().find(|(_, k, _)| k.as_ref() == Some(id));
                        if let Some((_, _, first)) = earlier {
                            summary.repeated += 1;
                            if !same_json(first, &item) {
                                summary.repeated_differing += 1;
                            }
                            continue;
                        }
                    }
                }
                kept.push((piece.created_at, id, item));
            }
        }
        // Oldest first; a stable sort keeps each log's own order.
        kept.sort_by_key(|(at, _, _)| *at);
        summary.items += kept.len();
        if !kept.is_empty() {
            summary.days_with_items += 1;
            summary.first_day.get_or_insert_with(|| date.clone());
            summary.last_day = Some(date.clone());
        }
        if split {
            summary.split_days += 1;
        }
        if whole && split {
            summary.whole_and_split_days.push(date.clone());
        }
        failed.sort();
        summary.failed.extend(failed.iter().cloned());
        out.days.push(Day {
            date,
            items: kept.into_iter().map(|(_, _, item)| item).collect(),
            sources,
            failed,
        });
    }
    out
}

/// A workout address, decoded.
struct Head<'a> {
    piece: Option<&'a Piece>,
    id: String,
    workout: Box<RawValue>,
    /// Segment ids stored at their own addresses, in order.
    segment_ids: Option<Vec<String>>,
}

fn parse_head(text: &str) -> Option<Head<'static>> {
    let mut fields: Fields = serde_json::from_str(text).ok()?;
    let flag = |f: &Fields, key: &str| f.get(key).is_some_and(|v| v.get() == "true");
    let (workout, segment_ids) = match fields.remove("workout") {
        Some(workout) => {
            let ids = if flag(&fields, "segmentShards") {
                let raw = fields.get("segmentIds").map_or("[]", |v| v.get());
                Some(
                    serde_json::from_str::<Option<Vec<String>>>(raw)
                        .ok()?
                        .unwrap_or_default(),
                )
            } else {
                None
            };
            (workout, ids)
        }
        // An older phone wrote the workout itself, with no wrapper.
        None => (RawValue::from_string(text.trim().to_string()).ok()?, None),
    };
    Some(Head {
        piece: None,
        id: id_of(&workout)?,
        workout,
        segment_ids,
    })
}

fn modified_at(workout: &RawValue) -> i64 {
    serde_json::from_str::<Value>(workout.get())
        .ok()
        .and_then(|v| v.get("lastModifiedEpochSeconds")?.as_i64())
        .unwrap_or(0)
}

/// The library as the phone reads it: index order first, then workouts newer
/// than an index that never got to list them. Delete markers drop a workout
/// not edited since. What the phone would hide follows with its status.
pub fn assemble_library(pieces: &[Piece]) -> Library {
    let mut out = Library::default();
    let mut index: Option<(&Piece, Fields)> = None;
    let mut heads: Vec<Head> = Vec::new();
    let mut segments: BTreeMap<(String, String), (&Piece, Box<RawValue>)> = BTreeMap::new();

    for piece in pieces {
        let text = match &piece.payload {
            Payload::Live(text) => text,
            Payload::Tombstone => continue,
            Payload::Failed => {
                out.summary.failed.push(piece.d_tag.clone());
                continue;
            }
        };
        let d_tag = piece.d_tag.trim();
        let understood = if d_tag == WORKOUTS_LIBRARY_D_TAG {
            match serde_json::from_str::<Fields>(text) {
                Ok(fields) => {
                    index = Some((piece, fields));
                    true
                }
                Err(_) => false,
            }
        } else if let Some(rest) = d_tag.strip_prefix(WORKOUTS_LIBRARY_WORKOUT_PREFIX) {
            match rest.split_once("/segment/") {
                Some((workout, segment)) => serde_json::from_str::<Fields>(text)
                    .ok()
                    .and_then(|mut f| f.remove("segment"))
                    .map(|body| {
                        segments.insert((workout.into(), segment.into()), (piece, body));
                    })
                    .is_some(),
                None => parse_head(text)
                    .map(|head| {
                        heads.push(Head {
                            piece: Some(piece),
                            ..head
                        })
                    })
                    .is_some(),
            }
        } else {
            false
        };
        if !understood {
            out.summary.failed.push(piece.d_tag.clone());
        }
    }

    let mut sharded = false;
    let mut listed_ids: Vec<String> = Vec::new();
    let mut whole: Vec<Head> = Vec::new();
    if let Some((piece, fields)) = &index {
        sharded = fields.get("sharded").is_some_and(|v| v.get() == "true");
        let index_failed = |out: &mut Library| out.summary.failed.push(piece.d_tag.clone());
        match fields
            .get("deletedWorkouts")
            .map(|v| serde_json::from_str::<Option<BTreeMap<String, i64>>>(v.get()))
        {
            Some(Ok(markers)) => out.deleted_workouts = markers.unwrap_or_default(),
            Some(Err(_)) => index_failed(&mut out),
            None => {}
        }
        if sharded {
            match fields
                .get("workoutIds")
                .map(|v| serde_json::from_str::<Option<Vec<String>>>(v.get()))
            {
                Some(Ok(ids)) => listed_ids = ids.unwrap_or_default(),
                Some(Err(_)) => index_failed(&mut out),
                None => {}
            }
        } else {
            let items = fields
                .get("workouts")
                .map(|v| serde_json::from_str::<Option<Vec<Box<RawValue>>>>(v.get()));
            match items {
                Some(Ok(items)) => {
                    for workout in items.unwrap_or_default() {
                        match id_of(&workout) {
                            Some(id) => whole.push(Head {
                                piece: Some(piece),
                                id,
                                workout,
                                segment_ids: None,
                            }),
                            None => index_failed(&mut out),
                        }
                    }
                }
                Some(Err(_)) => index_failed(&mut out),
                None => {}
            }
        }
    }
    let index_at = index.as_ref().map(|(piece, _)| piece.created_at);

    // Status before delete markers, in the order the phone shows them.
    let mut ordered: Vec<(&'static str, Head)> = Vec::new();
    let single_record = !whole.is_empty();
    ordered.extend(whole.into_iter().map(|head| ("listed", head)));
    if sharded {
        for id in &listed_ids {
            match heads.iter().position(|h| &h.id == id) {
                Some(at) => ordered.push(("listed", heads.remove(at))),
                None if out.deleted_workouts.contains_key(id) => {}
                None if ordered.iter().any(|(_, h)| &h.id == id) => {}
                None => out.summary.missing.push(id.clone()),
            }
        }
    }
    heads.sort_by(|a, b| a.id.cmp(&b.id));
    let mut leftovers = Vec::new();
    for head in heads {
        let at = head.piece.map_or(0, |p| p.created_at);
        match index_at {
            None => ordered.push(("listed", head)),
            Some(index_at) if !single_record && at > index_at => {
                ordered.push(("unlisted_newer", head));
            }
            Some(_) => leftovers.push(("leftover", head)),
        }
    }
    ordered.extend(leftovers);

    let mut used: HashSet<(String, String)> = HashSet::new();
    for (status, head) in ordered {
        let status = match out.deleted_workouts.get(&head.id) {
            Some(&deleted_at) if modified_at(&head.workout) <= deleted_at => "deleted",
            _ => status,
        };
        let mut sources: Vec<Source> = head.piece.map(Source::of).into_iter().collect();
        let mut missing_segments = Vec::new();
        let mut workout = head.workout;
        if let Some(mut ids) = head.segment_ids {
            if ids.is_empty() {
                ids = segments
                    .keys()
                    .filter(|(w, _)| *w == head.id)
                    .map(|(_, s)| s.clone())
                    .collect();
            }
            let mut found = Vec::new();
            for id in ids {
                let key = (head.id.clone(), id);
                match segments.get(&key) {
                    Some((piece, body)) => {
                        found.push(body.get());
                        sources.push(Source::of(piece));
                        used.insert(key);
                    }
                    None => missing_segments.push(key.1),
                }
            }
            workout = with_segments(workout, &found);
        }
        match status {
            "leftover" => out.summary.leftover += 1,
            "deleted" => out.summary.deleted += 1,
            _ => {
                if missing_segments.is_empty() {
                    out.summary.items += 1;
                }
                out.summary
                    .missing_segments
                    .extend(missing_segments.iter().map(|s| format!("{}/{s}", head.id)));
            }
        }
        out.workouts.push(LibraryWorkout {
            id: head.id,
            status,
            complete: missing_segments.is_empty(),
            missing_segments,
            workout,
            sources,
        });
    }
    out.summary.delete_markers = out.deleted_workouts.len();
    out.summary.unused_segments = segments.keys().filter(|k| !used.contains(k)).count();
    out.summary.failed.sort();
    out.summary.failed.dedup();
    out
}

/// The workout with its `segments` replaced; every other field byte for byte.
fn with_segments(workout: Box<RawValue>, segments: &[&str]) -> Box<RawValue> {
    let Ok(mut fields) = serde_json::from_str::<Fields>(workout.get()) else {
        return workout;
    };
    let joined = format!("[{}]", segments.join(","));
    match RawValue::from_string(joined) {
        Ok(list) => fields.insert("segments".into(), list),
        Err(_) => return workout,
    };
    serde_json::value::to_raw_value(&fields).unwrap_or(workout)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn live(d_tag: &str, at: u64, text: &str) -> Piece {
        Piece {
            d_tag: d_tag.into(),
            event_id: format!("ev-{d_tag}"),
            created_at: at,
            payload: Payload::Live(text.into()),
        }
    }

    fn failed(d_tag: &str) -> Piece {
        Piece {
            payload: Payload::Failed,
            ..live(d_tag, 1, "")
        }
    }

    fn weight(pieces: &[Piece]) -> DayList {
        assemble_days("erv/weight/", "workouts", pieces)
    }

    fn texts(day: &Day) -> Vec<&str> {
        day.items.iter().map(|i| i.get()).collect()
    }

    #[test]
    fn split_day_logs_become_one_day_with_items_byte_for_byte() {
        let list = weight(&[
            live(
                "erv/weight/2026-01-02/session/b",
                20,
                r#"{"date":"2026-01-02","workouts":[{"id":"b","kg":1.50,"future":{"x":1e2}}]}"#,
            ),
            live(
                "erv/weight/2026-01-02/session/a",
                10,
                r#"{"date":"2026-01-02","workouts":[{"id":"a"}]}"#,
            ),
            live(
                "erv/weight/2026-01-05",
                30,
                r#"{"date":"2026-01-05","workouts":[{"id":"c"}]}"#,
            ),
        ]);
        assert_eq!(list.days.len(), 2);
        assert_eq!(list.days[0].date, "2026-01-02");
        assert_eq!(
            texts(&list.days[0]),
            [
                r#"{"id":"a"}"#,
                r#"{"id":"b","kg":1.50,"future":{"x":1e2}}"#
            ]
        );
        assert_eq!(list.days[0].sources.len(), 2);
        let s = &list.summary;
        assert_eq!((s.items, s.days_with_items, s.split_days), (3, 2, 1));
        assert_eq!(s.first_day.as_deref(), Some("2026-01-02"));
        assert_eq!(s.last_day.as_deref(), Some("2026-01-05"));
        assert!(s.whole_and_split_days.is_empty());
    }

    #[test]
    fn the_newest_copy_of_a_repeated_item_is_kept_and_the_difference_counted() {
        let list = weight(&[
            live(
                "erv/weight/2026-01-02",
                50,
                r#"{"workouts":[{"id":"a","v":"new"},{"id":"b"}]}"#,
            ),
            live(
                "erv/weight/2026-01-02/session/a",
                10,
                r#"{"workouts":[{"id":"a","v":"old"}]}"#,
            ),
            live(
                "erv/weight/2026-01-02/session/b",
                10,
                r#"{"workouts":[{"id":"b"}]}"#,
            ),
        ]);
        assert_eq!(
            texts(&list.days[0]),
            [r#"{"id":"a","v":"new"}"#, r#"{"id":"b"}"#]
        );
        assert_eq!(
            (list.summary.repeated, list.summary.repeated_differing),
            (2, 1)
        );
        assert_eq!(list.summary.whole_and_split_days, ["2026-01-02"]);
    }

    #[test]
    fn cleared_and_unreadable_days_are_not_counted_as_data() {
        let mut gone = live("erv/weight/2026-01-01", 1, "");
        gone.payload = Payload::Tombstone;
        let list = weight(&[
            gone,
            live(
                "erv/weight/2026-01-02",
                1,
                r#"{"date":"2026-01-02","workouts":[]}"#,
            ),
            failed("erv/weight/2026-01-03/session/x"),
            live("erv/weight/2026-01-04", 1, r#"{"workouts":"oops"}"#),
            live(
                "erv/weight/2026-01-05",
                1,
                r#"{"workouts":[{"name":"no id"},{"name":"no id"}]}"#,
            ),
        ]);
        let s = &list.summary;
        assert_eq!((s.items, s.days_with_items, s.without_id), (2, 1, 2));
        assert_eq!(s.first_day.as_deref(), Some("2026-01-05"));
        assert_eq!(
            s.failed,
            ["erv/weight/2026-01-03/session/x", "erv/weight/2026-01-04"]
        );
        assert_eq!(
            list.days
                .iter()
                .find(|d| d.date == "2026-01-03")
                .unwrap()
                .failed
                .len(),
            1
        );
    }

    #[test]
    fn a_day_log_that_leaves_its_list_out_is_an_empty_day() {
        let list = weight(&[live("erv/weight/2026-01-02", 1, r#"{"date":"2026-01-02"}"#)]);
        assert_eq!(list.summary.items, 0);
        assert!(list.summary.failed.is_empty());
    }

    fn head(id: &str, at: u64, extra: &str) -> Piece {
        live(
            &format!("erv/workouts/library/workout/{id}"),
            at,
            &format!(r#"{{"workout":{{"id":"{id}","name":"{id}","segments":[]{extra}}}}}"#),
        )
    }

    fn index(at: u64, ids: &[&str], extra: &str) -> Piece {
        live(
            "erv/workouts/library",
            at,
            &format!(
                r#"{{"sharded":true,"workoutIds":{}{extra}}}"#,
                serde_json::to_string(ids).unwrap()
            ),
        )
    }

    fn statuses(lib: &Library) -> Vec<(&str, &str)> {
        lib.workouts
            .iter()
            .map(|w| (w.id.as_str(), w.status))
            .collect()
    }

    #[test]
    fn the_library_follows_its_index_and_reports_a_missing_workout() {
        let lib = assemble_library(&[
            head("a", 10, ""),
            head("b", 10, ""),
            head("late", 99, ""),
            head("old", 10, ""),
            index(50, &["b", "gone", "a"], ""),
        ]);
        assert_eq!(
            statuses(&lib),
            [
                ("b", "listed"),
                ("a", "listed"),
                ("late", "unlisted_newer"),
                ("old", "leftover")
            ]
        );
        assert_eq!(lib.summary.items, 3);
        assert_eq!(lib.summary.leftover, 1);
        assert_eq!(lib.summary.missing, ["gone"]);
    }

    #[test]
    fn segments_are_put_back_in_the_workouts_order() {
        let seg = |id: &str, body: &str| {
            live(
                &format!("erv/workouts/library/workout/a/segment/{id}"),
                10,
                body,
            )
        };
        let lib = assemble_library(&[
            live(
                "erv/workouts/library/workout/a",
                10,
                r#"{"workout":{"id":"a","name":"Long","segments":[],"future":1.50},"segmentShards":true,"segmentIds":["s2","s1"]}"#,
            ),
            seg("s1", r#"{"segment":{"id":"s1","n":2.0}}"#),
            seg("s2", r#"{"segment":{"id":"s2"}}"#),
            seg("stale", r#"{"segment":{"id":"stale"}}"#),
            index(20, &["a"], ""),
        ]);
        let w = &lib.workouts[0];
        assert!(w.complete);
        assert_eq!(w.sources.len(), 3);
        assert!(
            w.workout
                .get()
                .contains(r#""segments":[{"id":"s2"},{"id":"s1","n":2.0}]"#),
            "{}",
            w.workout.get()
        );
        assert!(w.workout.get().contains(r#""future":1.50"#));
        assert_eq!(lib.summary.items, 1);
        assert_eq!(lib.summary.unused_segments, 1);
    }

    #[test]
    fn a_missing_segment_makes_its_workout_incomplete_but_keeps_the_rest() {
        let lib = assemble_library(&[
            live(
                "erv/workouts/library/workout/a",
                10,
                r#"{"workout":{"id":"a","segments":[]},"segmentShards":true,"segmentIds":["s1","s2"]}"#,
            ),
            live(
                "erv/workouts/library/workout/a/segment/s1",
                10,
                r#"{"segment":{"id":"s1"}}"#,
            ),
            failed("erv/workouts/library/workout/a/segment/s2"),
            index(20, &["a"], ""),
        ]);
        assert!(!lib.workouts[0].complete);
        assert_eq!(lib.workouts[0].missing_segments, ["s2"]);
        assert!(lib.workouts[0]
            .workout
            .get()
            .contains(r#""segments":[{"id":"s1"}]"#));
        assert_eq!(lib.summary.missing_segments, ["a/s2"]);
        assert_eq!(
            lib.summary.failed,
            ["erv/workouts/library/workout/a/segment/s2"]
        );
    }

    #[test]
    fn delete_markers_win_unless_the_workout_was_edited_after() {
        let lib = assemble_library(&[
            head("a", 10, r#","lastModifiedEpochSeconds":100"#),
            head("b", 10, r#","lastModifiedEpochSeconds":300"#),
            index(
                50,
                &["a", "b", "c"],
                r#","deletedWorkouts":{"a":200,"b":200,"c":200}"#,
            ),
        ]);
        assert_eq!(statuses(&lib), [("a", "deleted"), ("b", "listed")]);
        assert_eq!((lib.summary.items, lib.summary.deleted), (1, 1));
        assert_eq!(lib.summary.delete_markers, 3);
        assert!(
            lib.summary.missing.is_empty(),
            "a deleted workout is not missing"
        );
    }

    #[test]
    fn the_old_single_record_library_and_a_library_without_an_index_are_read() {
        let old = assemble_library(&[
            live(
                "erv/workouts/library",
                50,
                r#"{"workouts":[{"id":"m","n":1.0}]}"#,
            ),
            head("x", 10, ""),
        ]);
        assert_eq!(statuses(&old), [("m", "listed"), ("x", "leftover")]);
        assert_eq!(old.workouts[0].workout.get(), r#"{"id":"m","n":1.0}"#);
        let bare = assemble_library(&[live(
            "erv/workouts/library/workout/a",
            10,
            r#"{"id":"a","segments":null}"#,
        )]);
        assert_eq!(statuses(&bare), [("a", "listed")]);
        assert_eq!(assemble_library(&[]).summary.items, 0);
    }
}
