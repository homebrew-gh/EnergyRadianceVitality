//! "Export everything": one zip with every ERV event on every configured
//! relay, the decrypted latest version of each record with split data put back
//! together, the files in the media library, what the browser holds, and a
//! manifest saying what is and is not in it.
//!
//! The format is specified in `docs/EXPORT_FORMAT.md`; ERV's own server will
//! import it, so change it only together with that document and
//! `FORMAT_VERSION`. Ported from NoMoXcel's and FiatLife's exports.
//!
//! Privacy: the zip (and `records.json` in it, which is plaintext health data)
//! is built in memory and only ever returned to the browser. Nothing here
//! writes to disk or logs record contents; log lines carry counts only.

use std::collections::{BTreeMap, HashSet};
use std::future::Future;

use anyhow::anyhow;
use nostr::Keys;
use serde::Serialize;
use serde_json::value::RawValue;
use serde_json::Value;

use crate::erv_tags::{is_erv_d_tag, is_iso_date, MEDIA_LIBRARY_D_TAG, WORKOUTS_LIBRARY_D_TAG};
use crate::export_lists::{assemble_days, assemble_library, DayList, Library, Payload, Piece};
use crate::export_media::{fetch_media, MediaFiles};
use crate::export_relay::{fetch_relay, FetchTuning, RawEvent, RejectedEvent, RelayFetchResult};
use crate::nostr_support::{decrypt_app_content, is_tombstone_decrypt_error};
use crate::zipstore::{civil_utc, ZipWriter};

pub const FORMAT_VERSION: u32 = 1;
/// Tells this zip apart from the phone's (`erv-android-export`).
pub const EXPORT_KIND: &str = "erv-relay-export";
pub const KIND_APP_DATA: u16 = 30078;
pub const KIND_DELETION: u16 = 5;
/// Kinds read from every relay, in this order.
pub const EXPORT_KINDS: [u16; 2] = [KIND_APP_DATA, KIND_DELETION];

const REDACTED: &str = "[REDACTED]";
/// Day logs the apps split per workout: type, address prefix, payload key.
const SPLIT_DAY_LOGS: [(&str, &str, &str); 2] = [
    ("weight/day", "erv/weight/", "workouts"),
    ("cardio/day", "erv/cardio/", "sessions"),
];
const LIBRARY_TYPE: &str = "workouts/library";
/// Browser storage keys that hold unpublished workouts.
const DRAFT_KEY_PREFIX: &str = "erv-workout-draft:";
const DRAFTS_KEY_PREFIX: &str = "erv-workout-drafts:";

#[derive(Debug, Clone, Serialize)]
pub struct RelaySummary {
    pub url: String,
    pub resolved_url: String,
    pub complete: bool,
    pub errors: Vec<String>,
    /// Unique events the relay returned, per kind (before scoping).
    pub events_received: BTreeMap<String, usize>,
    /// Of those, how many are ERV events written to `raw.jsonl`.
    pub events_exported: usize,
    /// Signed by the user but outside ERV (other apps' kind 30078, kind-5
    /// deletions of other apps' events). Not exported.
    pub events_out_of_scope: usize,
    pub rejected: Vec<RejectedEvent>,
}

pub struct Collected {
    pub pubkey: String,
    /// In scope, unique by event id, sorted by (kind, d tag, created_at, id).
    pub events: Vec<RawEvent>,
    pub relays: Vec<RelaySummary>,
}

fn d_tag_of(event: &nostr::Event) -> String {
    event.tags.identifier().unwrap_or("").to_string()
}

fn tag_values(event: &nostr::Event, name: &str) -> Vec<String> {
    event
        .tags
        .iter()
        .filter_map(|t| {
            let parts = t.as_slice();
            (parts.first().map(String::as_str) == Some(name))
                .then(|| parts.get(1).cloned())
                .flatten()
        })
        .collect()
}

/// `kind:pubkey:d` of an `a` tag, when it names one of the user's ERV addresses.
fn a_target_in_scope(a: &str, pubkey: &str) -> bool {
    let mut parts = a.splitn(3, ':');
    let (Some(kind), Some(pk), Some(d)) = (parts.next(), parts.next(), parts.next()) else {
        return false;
    };
    kind.parse() == Ok(KIND_APP_DATA) && pk.eq_ignore_ascii_case(pubkey) && is_erv_d_tag(d)
}

/// Merge relay results: verify scope, dedupe by event id across relays
/// (first copy received wins), keep every version.
pub fn collect(pubkey_hex: &str, results: Vec<RelayFetchResult>) -> Collected {
    let mut seen = HashSet::new();
    let mut union: Vec<RawEvent> = Vec::new();
    for result in &results {
        for ev in &result.events {
            if seen.insert(ev.event.id) {
                union.push(ev.clone());
            }
        }
    }
    let data_ids: HashSet<String> = union
        .iter()
        .filter(|ev| ev.event.kind.as_u16() == KIND_APP_DATA && is_erv_d_tag(&d_tag_of(&ev.event)))
        .map(|ev| ev.event.id.to_hex())
        .collect();
    let in_scope = |ev: &RawEvent| -> bool {
        match ev.event.kind.as_u16() {
            KIND_APP_DATA => data_ids.contains(&ev.event.id.to_hex()),
            KIND_DELETION => {
                tag_values(&ev.event, "a")
                    .iter()
                    .any(|a| a_target_in_scope(a, pubkey_hex))
                    || tag_values(&ev.event, "e")
                        .iter()
                        .any(|e| data_ids.contains(e))
            }
            _ => false,
        }
    };

    let relays = results
        .iter()
        .map(|r| {
            let exported = r.events.iter().filter(|ev| in_scope(ev)).count();
            RelaySummary {
                url: r.url.clone(),
                resolved_url: r.resolved_url.clone(),
                complete: r.complete,
                errors: r.errors.clone(),
                events_received: r
                    .per_kind
                    .iter()
                    .map(|(k, n)| (k.to_string(), *n))
                    .collect(),
                events_exported: exported,
                events_out_of_scope: r.events.len() - exported,
                rejected: r.rejected.clone(),
            }
        })
        .collect();

    let mut events: Vec<RawEvent> = union.into_iter().filter(|ev| in_scope(ev)).collect();
    events.sort_by_cached_key(|ev| {
        (
            ev.event.kind.as_u16(),
            d_tag_of(&ev.event),
            ev.event.created_at,
            ev.event.id.to_hex(),
        )
    });
    Collected {
        pubkey: pubkey_hex.to_string(),
        events,
        relays,
    }
}

/// `raw.jsonl`: one received event per line, byte-for-byte. A literal CR or LF
/// can only be whitespace between JSON tokens (strings escape them), so the
/// rare relay that sends one gets it turned into a space; those event ids are
/// listed by [`raw_whitespace_normalized`].
pub fn raw_jsonl(collected: &Collected) -> Vec<u8> {
    let mut out = Vec::new();
    for ev in &collected.events {
        out.extend(
            ev.raw
                .bytes()
                .map(|b| if b == b'\n' || b == b'\r' { b' ' } else { b }),
        );
        out.push(b'\n');
    }
    out
}

pub fn raw_whitespace_normalized(collected: &Collected) -> Vec<String> {
    collected
        .events
        .iter()
        .filter(|ev| ev.raw.contains(['\n', '\r']))
        .map(|ev| ev.event.id.to_hex())
        .collect()
}

/// Record type from a d tag: `erv/weight/2026-01-02/session/x` is `weight/day`,
/// `erv/weight/routines` is `weight/routines`.
pub fn record_type(d_tag: &str) -> String {
    let rest = d_tag.trim().strip_prefix("erv/").unwrap_or(d_tag);
    if d_tag.trim().starts_with(WORKOUTS_LIBRARY_D_TAG) {
        return LIBRARY_TYPE.into();
    }
    let segs: Vec<&str> = rest.split('/').collect();
    match segs.iter().position(|s| is_iso_date(s)) {
        Some(1) => format!("{}/day", segs[0]),
        Some(n) if n > 0 => segs[..n].join("/"),
        _ => segs[..segs.len().min(2)].join("/"),
    }
}

/// The day an address is about, when it has one.
fn day_of(d_tag: &str) -> Option<&str> {
    d_tag.split('/').find(|s| is_iso_date(s))
}

#[derive(Debug, Clone, Default, Serialize, PartialEq, Eq)]
pub struct TypeCounts {
    /// What the apps show: workouts, sessions or library workouts after split
    /// data is put back together. `null` for types that are never split.
    pub items: Option<usize>,
    /// Addresses (d tags) of this type.
    pub records: usize,
    pub live: usize,
    pub tombstoned: usize,
    pub failed: usize,
    /// Records whose latest version a kind-5 deletion covers (any status).
    pub deleted_by_kind5: usize,
    /// Event versions of this type in `raw.jsonl`.
    pub versions: usize,
    /// Entries of each top-level list in the live records, summed.
    pub entries: BTreeMap<String, usize>,
    /// First and last day with a live record, for types kept per day.
    pub first_day: Option<String>,
    pub last_day: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Failure {
    pub event_id: String,
    pub kind: u16,
    pub d_tag: String,
    pub created_at: u64,
    /// True when this is the version shown in `records.json`.
    pub latest: bool,
    /// `decrypt`, `parse` or `shape`.
    pub stage: String,
    pub reason: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct SecretRecord {
    pub d_tag: String,
    pub event_id: String,
    /// JSON pointers into the record's `data`, replaced by `"[REDACTED]"`.
    pub fields: Vec<String>,
}

pub struct Assembled {
    pub records_json: Vec<u8>,
    pub counts: BTreeMap<String, TypeCounts>,
    pub days: BTreeMap<&'static str, DayList>,
    pub library: Library,
    pub failures: Vec<Failure>,
    pub secrets: Vec<SecretRecord>,
    /// The latest `erv/media/library`, with its file keys. Never written out.
    pub media_library: Option<Value>,
    pub deletion_events: usize,
}

/// `scheme://user:password@host…`
fn is_url_with_password(s: &str) -> bool {
    let Some((_, rest)) = s.split_once("://") else {
        return false;
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    authority
        .rsplit_once('@')
        .is_some_and(|(user, _)| user.contains(':'))
}

fn holds_nsec(s: &str) -> bool {
    s.match_indices("nsec1").any(|(at, _)| {
        let tail = &s.as_bytes()[at + 5..];
        tail.len() >= 58 && tail[..58].iter().all(u8::is_ascii_alphanumeric)
    })
}

/// Replace secret strings in place; returns where they were (JSON pointers).
fn redact(value: &mut Value, path: &str, out: &mut Vec<String>) {
    match value {
        Value::Object(map) => {
            for (key, v) in map.iter_mut() {
                let at = format!("{path}/{}", key.replace('~', "~0").replace('/', "~1"));
                if key == "keyBase64" && !v.is_null() {
                    *v = Value::String(REDACTED.into());
                    out.push(at);
                } else {
                    redact(v, &at, out);
                }
            }
        }
        Value::Array(items) => {
            for (i, v) in items.iter_mut().enumerate() {
                redact(v, &format!("{path}/{i}"), out);
            }
        }
        Value::String(s) if is_url_with_password(s) || holds_nsec(s) => {
            *s = REDACTED.into();
            out.push(path.to_string());
        }
        _ => {}
    }
}

enum Decoded {
    Json(String, Value),
    Tombstone,
    Failed {
        stage: &'static str,
        reason: String,
        plaintext: Option<String>,
    },
}

fn decode(keys: &Keys, content: &str) -> Decoded {
    let text = match decrypt_app_content(keys, content) {
        Ok(text) => text,
        Err(e) if is_tombstone_decrypt_error(&e) => return Decoded::Tombstone,
        Err(reason) => {
            return Decoded::Failed {
                stage: "decrypt",
                reason,
                plaintext: None,
            }
        }
    };
    match serde_json::from_str::<Value>(&text) {
        Ok(value) => Decoded::Json(text, value),
        Err(e) => Decoded::Failed {
            stage: "parse",
            reason: format!("not valid JSON: {e}"),
            // Text that cannot be searched field by field is only kept when it
            // holds nothing that looks like a secret.
            plaintext: (!holds_nsec(&text) && !text.contains("keyBase64")).then_some(text),
        },
    }
}

#[derive(Serialize)]
struct ErrorOut {
    stage: &'static str,
    reason: String,
}

#[derive(Serialize)]
struct RecordOut {
    d_tag: String,
    kind: u16,
    event_id: String,
    created_at: u64,
    /// `live`, `tombstoned` (published empty) or `failed`.
    status: &'static str,
    /// The decrypted payload, embedded verbatim (re-serialized only when redacted).
    data: Option<Box<RawValue>>,
    /// Decrypted text that is not valid JSON; otherwise null.
    plaintext: Option<String>,
    error: Option<ErrorOut>,
    tags: Vec<Vec<String>>,
    versions: usize,
    deleted_by: Vec<String>,
    redacted: bool,
}

#[derive(Serialize)]
struct DeletionTargets {
    a: Vec<String>,
    e: Vec<String>,
}

#[derive(Serialize)]
struct DeletionOut {
    event_id: String,
    created_at: u64,
    targets: DeletionTargets,
}

#[derive(Serialize)]
struct ListsOut<'a> {
    #[serde(flatten)]
    days: &'a BTreeMap<&'static str, DayList>,
    #[serde(rename = "workouts/library")]
    library: &'a Library,
}

#[derive(Serialize)]
struct RecordsDoc<'a> {
    format: u32,
    exported_at: &'a str,
    pubkey: &'a str,
    types: BTreeMap<String, Vec<RecordOut>>,
    lists: ListsOut<'a>,
    deletions: Vec<DeletionOut>,
    failures: &'a [Failure],
}

/// Decrypt and group: the latest version per address, every failure listed.
pub fn assemble(
    keys: &Keys,
    collected: &Collected,
    exported_at: &str,
) -> anyhow::Result<Assembled> {
    let mut by_address: BTreeMap<String, Vec<&nostr::Event>> = BTreeMap::new();
    let mut deletions = Vec::new();
    for ev in &collected.events {
        if ev.event.kind.as_u16() == KIND_DELETION {
            deletions.push(&ev.event);
        } else {
            by_address
                .entry(d_tag_of(&ev.event))
                .or_default()
                .push(&ev.event);
        }
    }

    let mut types: BTreeMap<String, Vec<RecordOut>> = BTreeMap::new();
    let mut counts: BTreeMap<String, TypeCounts> = BTreeMap::new();
    let mut pieces: BTreeMap<String, Vec<Piece>> = BTreeMap::new();
    let mut failures = Vec::new();
    let mut secrets = Vec::new();
    let mut media_library = None;

    for (d_tag, mut versions) in by_address {
        // Newest first; equal timestamps: lowest id wins (NIP-01).
        versions.sort_by(|a, b| {
            b.created_at
                .cmp(&a.created_at)
                .then_with(|| a.id.to_hex().cmp(&b.id.to_hex()))
        });
        let latest = versions[0];
        let latest_id = latest.id.to_hex();
        let ty = record_type(&d_tag);
        let count = counts.entry(ty.clone()).or_default();
        count.records += 1;
        count.versions += versions.len();

        for ev in &versions[1..] {
            if let Decoded::Failed { stage, reason, .. } = decode(keys, &ev.content) {
                failures.push(Failure {
                    event_id: ev.id.to_hex(),
                    kind: KIND_APP_DATA,
                    d_tag: d_tag.clone(),
                    created_at: ev.created_at.as_secs(),
                    latest: false,
                    stage: stage.into(),
                    reason,
                });
            }
        }

        let a_address = format!("{KIND_APP_DATA}:{}:{d_tag}", collected.pubkey);
        let mut deleted_by: Vec<String> = deletions
            .iter()
            .filter(|del| {
                let by_a = del.created_at >= latest.created_at
                    && tag_values(del, "a")
                        .iter()
                        .any(|a| a.eq_ignore_ascii_case(&a_address));
                by_a || tag_values(del, "e").contains(&latest_id)
            })
            .map(|del| del.id.to_hex())
            .collect();
        deleted_by.sort();
        if !deleted_by.is_empty() {
            count.deleted_by_kind5 += 1;
        }

        let mut record = RecordOut {
            d_tag: d_tag.clone(),
            kind: KIND_APP_DATA,
            event_id: latest_id.clone(),
            created_at: latest.created_at.as_secs(),
            status: "live",
            data: None,
            plaintext: None,
            error: None,
            tags: latest.tags.iter().map(|t| t.as_slice().to_vec()).collect(),
            versions: versions.len(),
            deleted_by,
            redacted: false,
        };
        let payload = match decode(keys, &latest.content) {
            Decoded::Tombstone => {
                record.status = "tombstoned";
                count.tombstoned += 1;
                Payload::Tombstone
            }
            Decoded::Failed {
                stage,
                reason,
                plaintext,
            } => {
                record.status = "failed";
                count.failed += 1;
                failures.push(Failure {
                    event_id: latest_id.clone(),
                    kind: KIND_APP_DATA,
                    d_tag: d_tag.clone(),
                    created_at: latest.created_at.as_secs(),
                    latest: true,
                    stage: stage.into(),
                    reason: reason.clone(),
                });
                record.error = Some(ErrorOut { stage, reason });
                record.plaintext = plaintext;
                Payload::Failed
            }
            Decoded::Json(text, mut value) => {
                count.live += 1;
                for (key, list) in value.as_object().into_iter().flatten() {
                    if let Some(list) = list.as_array() {
                        *count.entries.entry(key.clone()).or_default() += list.len();
                    }
                }
                if let Some(day) = day_of(&d_tag) {
                    let day = day.to_string();
                    if count.first_day.as_ref().is_none_or(|first| day < *first) {
                        count.first_day = Some(day.clone());
                    }
                    if count.last_day.as_ref().is_none_or(|last| day > *last) {
                        count.last_day = Some(day);
                    }
                }
                if d_tag == MEDIA_LIBRARY_D_TAG {
                    media_library = Some(value.clone());
                }
                let mut fields = Vec::new();
                redact(&mut value, "", &mut fields);
                let text = if fields.is_empty() {
                    text
                } else {
                    record.redacted = true;
                    secrets.push(SecretRecord {
                        d_tag: d_tag.clone(),
                        event_id: latest_id.clone(),
                        fields,
                    });
                    serde_json::to_string(&value)?
                };
                record.data = Some(
                    RawValue::from_string(text.trim().to_string())
                        .map_err(|e| anyhow!("re-embed payload of {d_tag}: {e}"))?,
                );
                Payload::Live(text)
            }
        };
        pieces.entry(ty.clone()).or_default().push(Piece {
            d_tag,
            event_id: latest_id,
            created_at: latest.created_at.as_secs(),
            payload,
        });
        types.entry(ty).or_default().push(record);
    }

    let mut days = BTreeMap::new();
    for (ty, prefix, items_key) in SPLIT_DAY_LOGS {
        let Some(pieces) = pieces.get(ty) else {
            continue;
        };
        let list = assemble_days(prefix, items_key, pieces);
        note_shape_failures(&list.summary.failed, pieces, &mut failures);
        if let Some(count) = counts.get_mut(ty) {
            count.items = Some(list.summary.items);
            count.first_day.clone_from(&list.summary.first_day);
            count.last_day.clone_from(&list.summary.last_day);
        }
        days.insert(ty, list);
    }
    let library_pieces = pieces.get(LIBRARY_TYPE).map_or(&[][..], Vec::as_slice);
    let library = assemble_library(library_pieces);
    note_shape_failures(&library.summary.failed, library_pieces, &mut failures);
    if let Some(count) = counts.get_mut(LIBRARY_TYPE) {
        count.items = Some(library.summary.items);
    }

    let records_json = serde_json::to_vec_pretty(&RecordsDoc {
        format: FORMAT_VERSION,
        exported_at,
        pubkey: &collected.pubkey,
        types,
        lists: ListsOut {
            days: &days,
            library: &library,
        },
        deletions: deletions
            .iter()
            .map(|d| DeletionOut {
                event_id: d.id.to_hex(),
                created_at: d.created_at.as_secs(),
                targets: DeletionTargets {
                    a: tag_values(d, "a"),
                    e: tag_values(d, "e"),
                },
            })
            .collect(),
        failures: &failures,
    })?;

    Ok(Assembled {
        records_json,
        counts,
        days,
        library,
        failures,
        secrets,
        media_library,
        deletion_events: deletions.len(),
    })
}

/// Records that decrypted to JSON but not to the list they should hold.
fn note_shape_failures(failed: &[String], pieces: &[Piece], failures: &mut Vec<Failure>) {
    for piece in pieces {
        if failed.contains(&piece.d_tag) && matches!(piece.payload, Payload::Live(_)) {
            failures.push(Failure {
                event_id: piece.event_id.clone(),
                kind: KIND_APP_DATA,
                d_tag: piece.d_tag.clone(),
                created_at: piece.created_at,
                latest: true,
                stage: "shape".into(),
                reason:
                    "valid JSON, but not laid out like this type; it is in records.json as it is"
                        .into(),
            });
        }
    }
}

pub struct ExportMeta {
    pub exported_at_unix: i64,
    pub server_version: String,
    pub package_version: Option<String>,
    pub npub: String,
    /// Changes made here that no relay has confirmed yet. They are only in the
    /// server's memory.
    pub unsent_pending: usize,
    pub unsent_failed: usize,
    /// The browser's own ERV storage, key to stored text, when it sent it.
    pub browser: Option<BTreeMap<String, String>>,
}

pub struct ExportBundle {
    pub zip: Vec<u8>,
    /// The manifest as written into the zip.
    pub manifest: Value,
    pub file_name: String,
}

fn plural(n: usize, one: &str, many: &str) -> String {
    format!("{n} {}", if n == 1 { one } else { many })
}

/// Why the export may be missing something. Empty means complete.
fn problems(
    meta: &ExportMeta,
    collected: &Collected,
    assembled: &Assembled,
    media: &MediaFiles,
) -> Vec<String> {
    let mut out = Vec::new();
    for relay in &collected.relays {
        if !relay.complete && relay.errors.is_empty() {
            out.push(format!("relay {}: read incomplete", relay.url));
        }
        for err in &relay.errors {
            out.push(format!("relay {}: {err}", relay.url));
        }
    }
    for f in assembled.failures.iter().filter(|f| f.latest) {
        out.push(format!(
            "{}: the latest version could not be read ({}); its raw event is in raw.jsonl",
            f.d_tag, f.stage
        ));
    }
    let library = &assembled.library.summary;
    if !library.missing.is_empty() {
        out.push(format!(
            "{} in the workout library list on no relay that was read; the ids are in the manifest",
            plural(library.missing.len(), "workout is", "workouts are")
        ));
    }
    if !library.missing_segments.is_empty() {
        out.push(format!(
            "{} of large library workouts on no relay that was read; the ids are in the manifest",
            plural(library.missing_segments.len(), "segment is", "segments are")
        ));
    }
    if !media.missing.is_empty() {
        out.push(format!(
            "{} in the media library could not be exported; the reasons are in the manifest",
            plural(media.missing.len(), "file", "files")
        ));
    }
    let unsent = meta.unsent_pending + meta.unsent_failed;
    if unsent > 0 {
        out.push(format!(
            "{} made in this web app not on your relays yet, so not in this export. Wait for \
             sync to finish, or retry it, then export again",
            plural(unsent, "change is", "changes are")
        ));
    }
    match &meta.browser {
        None => out.push("the browser did not send its unpublished workout drafts".into()),
        Some(storage) => {
            for key in storage
                .keys()
                .filter(|k| draft_count(k, &storage[*k]).is_none())
            {
                out.push(format!(
                    "browser storage {key} could not be read as drafts; its text is in browser.json"
                ));
            }
        }
    }
    out
}

/// Drafts under one browser storage key; `None` when they cannot be read.
fn draft_count(key: &str, text: &str) -> Option<usize> {
    if key.starts_with(DRAFTS_KEY_PREFIX) {
        return Some(serde_json::from_str::<Value>(text).ok()?.as_object()?.len());
    }
    if key.starts_with(DRAFT_KEY_PREFIX) {
        serde_json::from_str::<Value>(text).ok()?.as_object()?;
        return Some(1);
    }
    Some(0)
}

pub fn bundle(
    meta: &ExportMeta,
    collected: &Collected,
    assembled: &Assembled,
    media: &MediaFiles,
) -> anyhow::Result<ExportBundle> {
    let problems = problems(meta, collected, assembled, media);
    let exported_at = rfc3339_utc(meta.exported_at_unix);
    let mut lists: BTreeMap<&str, Value> = BTreeMap::new();
    for (ty, list) in &assembled.days {
        lists.insert(ty, serde_json::to_value(&list.summary)?);
    }
    lists.insert(
        LIBRARY_TYPE,
        serde_json::to_value(&assembled.library.summary)?,
    );
    let browser = meta.browser.as_ref();
    let manifest = serde_json::json!({
        "format": FORMAT_VERSION,
        "kind": EXPORT_KIND,
        "exported_at": exported_at,
        "app": {
            "name": "erv",
            "server_version": meta.server_version,
            "package_version": meta.package_version,
        },
        "pubkey": collected.pubkey,
        "npub": meta.npub,
        "complete": problems.is_empty(),
        "problems": problems,
        "relays": collected.relays,
        "counts": {
            "by_type": assembled.counts,
            "records": assembled.counts.values().map(|c| c.records).sum::<usize>(),
            "raw_events": collected.events.len(),
            "deletion_events": assembled.deletion_events,
            "failures": assembled.failures.len(),
        },
        "lists": lists,
        "failures": assembled.failures,
        "files": {
            "listed": media.listed,
            "exported": media.by_source.values().sum::<usize>(),
            "unique": media.files.len(),
            "bytes": media.files.values().map(Vec::len).sum::<usize>(),
            "by_source": media.by_source,
            "missing": media.missing,
        },
        "browser": {
            "included": browser.is_some(),
            "keys": browser.map(|b| b.keys().collect::<Vec<_>>()).unwrap_or_default(),
            "workout_drafts": browser
                .map(|b| b.iter().filter_map(|(k, v)| draft_count(k, v)).sum::<usize>())
                .unwrap_or(0),
        },
        "unsent": { "pending": meta.unsent_pending, "failed": meta.unsent_failed },
        "left_out": {
            "redacted": assembled.secrets,
            "not_exported": [
                "your nsec (private key) and the passphrase that seals it",
                "the AI provider settings and API key kept on this server",
                "other apps' events on the same relays",
            ],
        },
        "raw_whitespace_normalized": raw_whitespace_normalized(collected),
    });

    let mut zip = ZipWriter::new(meta.exported_at_unix);
    zip.add("raw.jsonl", &raw_jsonl(collected))?;
    zip.add("records.json", &assembled.records_json)?;
    if let Some(storage) = browser {
        let doc = serde_json::json!({
            "format": FORMAT_VERSION,
            "exported_at": exported_at,
            "storage": storage,
        });
        zip.add("browser.json", &serde_json::to_vec_pretty(&doc)?)?;
    }
    for (sha, bytes) in &media.files {
        zip.add(&format!("files/{sha}"), bytes)?;
    }
    zip.add("manifest.json", &serde_json::to_vec_pretty(&manifest)?)?;

    let (y, mo, d, h, mi, s) = civil_utc(meta.exported_at_unix);
    Ok(ExportBundle {
        zip: zip.finish()?,
        manifest,
        file_name: format!("erv-relay-export-{y:04}{mo:02}{d:02}T{h:02}{mi:02}{s:02}Z.zip"),
    })
}

/// Read every relay, decrypt, fetch the media files and zip it all.
/// `not_allowed` are configured relays the URL policy forbids; they are
/// reported, not read. Fails only when no relay could be read at all; anything
/// less is recorded in the manifest.
pub async fn run_export<F, Fut>(
    keys: &Keys,
    relay_urls: &[String],
    not_allowed: &[String],
    tuning: impl Fn(&str) -> FetchTuning,
    meta: ExportMeta,
    fetch_blob: F,
) -> anyhow::Result<ExportBundle>
where
    F: Fn(String, String) -> Fut,
    Fut: Future<Output = Result<Vec<u8>, String>>,
{
    if relay_urls.is_empty() {
        return Err(anyhow!("no relay is configured"));
    }
    let mut results = Vec::new();
    for url in relay_urls {
        results.push(fetch_relay(keys, url, &EXPORT_KINDS, tuning(url)).await);
    }
    if results.iter().all(|r| r.events.is_empty() && !r.complete) {
        let reasons: Vec<String> = results
            .iter()
            .map(|r| format!("{}: {}", r.url, r.errors.join("; ")))
            .collect();
        return Err(anyhow!("no relay could be read: {}", reasons.join(" | ")));
    }
    results.extend(not_allowed.iter().map(|url| RelayFetchResult {
        url: url.clone(),
        resolved_url: url.clone(),
        events: Vec::new(),
        per_kind: BTreeMap::new(),
        complete: false,
        errors: vec!["not read: the relay URL policy does not allow it".into()],
        rejected: Vec::new(),
    }));
    let collected = collect(&keys.public_key().to_hex(), results);
    let assembled = assemble(keys, &collected, &rfc3339_utc(meta.exported_at_unix))?;
    let media = fetch_media(assembled.media_library.as_ref(), fetch_blob).await;
    let bundle = bundle(&meta, &collected, &assembled, &media)?;
    tracing::info!(
        complete = %bundle.manifest["complete"],
        raw_events = collected.events.len(),
        failures = assembled.failures.len(),
        files = media.files.len(),
        files_missing = media.missing.len(),
        zip_bytes = bundle.zip.len(),
        "export built"
    );
    Ok(bundle)
}

/// `YYYY-MM-DDTHH:MM:SSZ` for a Unix time.
pub fn rfc3339_utc(unix_secs: i64) -> String {
    let (y, mo, d, h, mi, s) = civil_utc(unix_secs);
    format!("{y:04}-{mo:02}-{d:02}T{h:02}:{mi:02}:{s:02}Z")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::export_media::tests::encrypted;
    use crate::export_relay::tests::{app_event, fast_tuning, odd_json, FakeRelay, Stored};
    use crate::nostr_support::encrypt_to_self;
    use crate::zipstore::tests::read_zip;
    use nostr::{Event, EventBuilder, JsonUtil, Kind, Tag, Timestamp};
    use serde_json::json;

    const T0: i64 = 1_797_777_010; // 2026-12-20T14:30:10Z

    fn enc(keys: &Keys, d_tag: &str, plaintext: &str, at: u64) -> Event {
        app_event(keys, d_tag, &encrypt_to_self(keys, plaintext).unwrap(), at)
    }

    fn relay(url: &str, events: &[Event]) -> RelayFetchResult {
        let mut per_kind = BTreeMap::new();
        for e in events {
            *per_kind.entry(e.kind.as_u16()).or_insert(0) += 1;
        }
        RelayFetchResult {
            url: url.into(),
            resolved_url: url.into(),
            events: events
                .iter()
                .map(|e| RawEvent {
                    raw: e.as_json(),
                    event: e.clone(),
                })
                .collect(),
            per_kind,
            complete: true,
            errors: vec![],
            rejected: vec![],
        }
    }

    fn deletion(keys: &Keys, tag: (&str, String), at: u64) -> Event {
        EventBuilder::new(Kind::Custom(5), "")
            .tag(Tag::parse([tag.0, tag.1.as_str()]).unwrap())
            .custom_created_at(Timestamp::from(at))
            .sign_with_keys(keys)
            .unwrap()
    }

    fn a_tag(keys: &Keys, d_tag: &str) -> (&'static str, String) {
        ("a", format!("30078:{}:{d_tag}", keys.public_key()))
    }

    fn meta() -> ExportMeta {
        ExportMeta {
            exported_at_unix: T0,
            server_version: "0.1.0".into(),
            package_version: Some("0.1.2:36".into()),
            npub: "npub1test".into(),
            unsent_pending: 0,
            unsent_failed: 0,
            browser: Some(BTreeMap::new()),
        }
    }

    fn export_results(
        keys: &Keys,
        results: Vec<RelayFetchResult>,
        meta: ExportMeta,
    ) -> (Value, Value, ExportBundle) {
        let c = collect(&keys.public_key().to_hex(), results);
        let a = assemble(keys, &c, "t").unwrap();
        let b = bundle(&meta, &c, &a, &MediaFiles::default()).unwrap();
        (
            serde_json::from_slice(&a.records_json).unwrap(),
            b.manifest.clone(),
            b,
        )
    }

    /// Records and manifest for one relay's events.
    fn export(keys: &Keys, events: &[Event]) -> (Value, Value) {
        let (r, m, _) = export_results(keys, vec![relay("wss://r", events)], meta());
        (r, m)
    }

    fn day(ids: &[&str]) -> String {
        let items: Vec<Value> = ids.iter().map(|id| json!({ "id": id })).collect();
        json!({ "workouts": items }).to_string()
    }

    #[test]
    fn addresses_map_to_types() {
        for (d_tag, ty) in [
            ("erv/weight/2026-01-02", "weight/day"),
            ("erv/weight/2026-01-02/session/x", "weight/day"),
            ("erv/cardio/2026-01-02", "cardio/day"),
            ("erv/body_tracker/2026-01-02", "body_tracker/day"),
            ("erv/weight/routines", "weight/routines"),
            ("erv/equipment", "equipment"),
            ("erv/workouts/library", "workouts/library"),
            (
                "erv/workouts/library/workout/a/segment/s",
                "workouts/library",
            ),
            ("erv/coach/review", "coach/review"),
            ("erv/coach/review/week/2026-01-05", "coach/review/week"),
            ("erv/programs/progress/abc", "programs/progress"),
            ("erv/new-thing/x/y", "new-thing/x"),
        ] {
            assert_eq!(record_type(d_tag), ty, "{d_tag}");
        }
    }

    #[test]
    fn keeps_every_version_and_shows_the_latest() {
        let keys = Keys::generate();
        let v1 = enc(&keys, "erv/equipment", r#"{"v":1}"#, 100);
        let v2 = enc(&keys, "erv/equipment", r#"{"v":2}"#, 200);
        let (doc, m, b) = export_results(
            &keys,
            vec![
                relay("wss://one", &[v2.clone()]),
                relay("wss://two", &[v1, v2.clone()]),
            ],
            meta(),
        );
        let r = &doc["types"]["equipment"][0];
        assert_eq!(
            (r["versions"].as_u64(), r["event_id"].as_str()),
            (Some(2), Some(v2.id.to_hex().as_str()))
        );
        assert_eq!(r["data"]["v"], 2);
        assert_eq!(m["counts"]["raw_events"], 2);
        let raw = &read_zip(&b.zip)[0];
        assert_eq!(raw.0, "raw.jsonl");
        assert_eq!(raw.1.iter().filter(|b| **b == b'\n').count(), 2);
        assert_eq!(m["complete"], true, "{}", m["problems"]);
    }

    #[test]
    fn unknown_fields_and_types_survive_byte_for_byte() {
        let keys = Keys::generate();
        let item = r#"{"zeta":1,"id":"a","future":{"x":[1,{"y":null}],"big":123456789012345678901234567890},"kg":0.10}"#;
        let text = format!(r#"{{"v":9,"workouts":[ {item} ]}}"#);
        let c = collect(
            &keys.public_key().to_hex(),
            vec![relay(
                "wss://r",
                &[
                    enc(&keys, "erv/weight/2026-01-02", &text, 1),
                    enc(&keys, "erv/brand-new", r#"{"n":1.50}"#, 1),
                ],
            )],
        );
        let doc = String::from_utf8(assemble(&keys, &c, "t").unwrap().records_json).unwrap();
        assert!(doc.contains(&text), "{doc}");
        assert_eq!(
            doc.matches(item).count(),
            2,
            "in the record and in the day: {doc}"
        );
        assert!(doc.contains(r#"{"n":1.50}"#));
    }

    #[test]
    fn only_erv_events_and_their_deletions_are_exported() {
        let keys = Keys::generate();
        let log = enc(&keys, "erv/weight/2026-01-02", &day(&["a"]), 100);
        let other = enc(&keys, "fiatlife/bill/1", "{}", 100);
        let by_a = deletion(&keys, a_tag(&keys, "erv/weight/2026-01-02"), 150);
        let by_e = deletion(&keys, ("e", log.id.to_hex()), 150);
        let too_old = deletion(&keys, a_tag(&keys, "erv/weight/2026-01-02"), 50);
        let foreign = deletion(&keys, a_tag(&keys, "fiatlife/bill/1"), 150);
        let (doc, m) = export(
            &keys,
            &[log, other, by_a.clone(), by_e.clone(), too_old, foreign],
        );
        assert_eq!(m["counts"]["raw_events"], 4);
        assert_eq!(m["counts"]["deletion_events"], 3);
        assert_eq!(m["relays"][0]["events_out_of_scope"], 2);
        assert_eq!(doc["deletions"].as_array().unwrap().len(), 3);
        let mut want = vec![by_a.id.to_hex(), by_e.id.to_hex()];
        want.sort();
        assert_eq!(doc["types"]["weight/day"][0]["deleted_by"], json!(want));
        assert_eq!(m["counts"]["by_type"]["weight/day"]["deleted_by_kind5"], 1);
    }

    #[test]
    fn cleared_records_are_not_failures_and_old_plain_json_is_read() {
        let keys = Keys::generate();
        let (doc, m) = export(
            &keys,
            &[
                app_event(&keys, "erv/weight/routines", "", 1),
                app_event(&keys, "erv/equipment", r#"{"plain":true}"#, 1),
            ],
        );
        assert_eq!(doc["types"]["weight/routines"][0]["status"], "tombstoned");
        assert_eq!(doc["types"]["equipment"][0]["data"]["plain"], true);
        assert_eq!(m["complete"], true, "{}", m["problems"]);
    }

    #[test]
    fn unreadable_records_are_listed_and_make_the_export_incomplete() {
        let keys = Keys::generate();
        let (doc, m) = export(
            &keys,
            &[
                app_event(&keys, "erv/equipment", "not encrypted", 1),
                enc(&keys, "erv/training-profile", "{oops", 1),
                enc(&keys, "erv/weight/2026-01-02", r#"{"workouts":"oops"}"#, 1),
            ],
        );
        let stages: Vec<&str> = m["failures"]
            .as_array()
            .unwrap()
            .iter()
            .map(|f| f["stage"].as_str().unwrap())
            .collect();
        assert_eq!(stages, ["decrypt", "parse", "shape"]);
        assert_eq!(doc["types"]["training-profile"][0]["plaintext"], "{oops");
        assert_eq!(m["complete"], false);
        assert_eq!(m["problems"].as_array().unwrap().len(), 3);
    }

    #[test]
    fn manifest_counts_items_entries_and_days() {
        let keys = Keys::generate();
        let (doc, m) = export(
            &keys,
            &[
                enc(&keys, "erv/weight/2026-01-02/session/a", &day(&["a"]), 1),
                enc(&keys, "erv/weight/2026-01-02/session/b", &day(&["b"]), 1),
                enc(&keys, "erv/weight/2026-02-03", &day(&["c", "d"]), 1),
                enc(&keys, "erv/sauna/2026-01-01", r#"{"sessions":[{},{}]}"#, 1),
                enc(
                    &keys,
                    "erv/weight/routines",
                    r#"{"routines":[{},{},{}]}"#,
                    1,
                ),
                enc(
                    &keys,
                    "erv/workouts/library",
                    r#"{"sharded":true,"workoutIds":["w","x"]}"#,
                    5,
                ),
                enc(
                    &keys,
                    "erv/workouts/library/workout/w",
                    r#"{"workout":{"id":"w","segments":[]}}"#,
                    4,
                ),
            ],
        );
        let by = &m["counts"]["by_type"];
        assert_eq!(by["weight/day"]["items"], 4);
        assert_eq!(by["weight/day"]["records"], 3);
        assert_eq!(by["weight/day"]["first_day"], "2026-01-02");
        assert_eq!(by["weight/day"]["last_day"], "2026-02-03");
        assert_eq!(by["sauna/day"]["entries"]["sessions"], 2);
        assert_eq!(by["weight/routines"]["entries"]["routines"], 3);
        assert_eq!(by["weight/routines"]["items"], Value::Null);
        assert_eq!(by["workouts/library"]["items"], 1);
        assert_eq!(m["lists"]["workouts/library"]["missing"], json!(["x"]));
        assert_eq!(m["complete"], false);
        assert!(
            m["problems"].to_string().contains("1 workout"),
            "{}",
            m["problems"]
        );
        assert_eq!(
            doc["lists"]["weight/day"]["days"][0]["items"]
                .as_array()
                .unwrap()
                .len(),
            2
        );
        assert_eq!(doc["lists"]["workouts/library"]["workouts"][0]["id"], "w");
    }

    #[test]
    fn file_keys_and_other_secrets_never_reach_the_zip() {
        let keys = Keys::generate();
        let nsec = nostr::ToBech32::to_bech32(keys.secret_key()).unwrap();
        let (_, item) = encrypted(b"x", "body_tracker");
        let key = item["encryption"]["keyBase64"]
            .as_str()
            .unwrap()
            .to_string();
        let (doc, m, b) = export_results(
            &keys,
            vec![relay(
                "wss://r",
                &[
                    enc(
                        &keys,
                        "erv/media/library",
                        &json!({"items": [item]}).to_string(),
                        1,
                    ),
                    enc(
                        &keys,
                        "erv/weight/2026-01-02",
                        &json!({"workouts": [{"id": "a", "note": format!("key {nsec}")}]})
                            .to_string(),
                        1,
                    ),
                    enc(
                        &keys,
                        "erv/settings",
                        r#"{"url":"https://me:hunter2@host.example/x"}"#,
                        1,
                    ),
                ],
            )],
            meta(),
        );
        for (name, bytes) in read_zip(&b.zip) {
            let text = String::from_utf8_lossy(&bytes).to_string();
            for secret in [&key, &nsec, "hunter2"] {
                assert!(!text.contains(secret), "{name} holds a secret");
            }
        }
        assert_eq!(
            doc["types"]["media/library"][0]["data"]["items"][0]["encryption"]["keyBase64"],
            REDACTED
        );
        assert_eq!(doc["types"]["media/library"][0]["redacted"], true);
        assert_eq!(m["left_out"]["redacted"].as_array().unwrap().len(), 3);
    }

    #[test]
    fn unsent_changes_and_browser_data_are_accounted_for() {
        let keys = Keys::generate();
        let events = [enc(&keys, "erv/equipment", "{}", 1)];
        let run = |meta| export_results(&keys, vec![relay("wss://r", &events)], meta);

        let drafts = r#"{"w1":{"id":"w1","name":"Draft","segments":[]},"w2":{}}"#;
        let (_, m, b) = run(ExportMeta {
            browser: Some(BTreeMap::from([
                ("erv-workout-drafts:npub1x".to_string(), drafts.to_string()),
                (
                    "erv-weight-training-load-unit".to_string(),
                    "KG".to_string(),
                ),
            ])),
            ..meta()
        });
        assert_eq!(m["browser"]["included"], true);
        assert_eq!(m["browser"]["workout_drafts"], 2);
        assert_eq!(m["complete"], true, "{}", m["problems"]);
        let entries = read_zip(&b.zip);
        let stored = entries.iter().find(|(n, _)| n == "browser.json").unwrap();
        let stored: Value = serde_json::from_slice(&stored.1).unwrap();
        assert_eq!(stored["storage"]["erv-workout-drafts:npub1x"], drafts);

        let (_, m, _) = run(ExportMeta {
            unsent_pending: 2,
            unsent_failed: 1,
            browser: None,
            ..meta()
        });
        assert_eq!(m["browser"]["included"], false);
        assert_eq!(m["complete"], false);
        assert!(
            m["problems"].to_string().contains("3 change"),
            "{}",
            m["problems"]
        );
        assert!(
            m["problems"].to_string().contains("browser"),
            "{}",
            m["problems"]
        );
    }

    #[test]
    fn a_relay_that_failed_is_reported_not_hidden() {
        let keys = Keys::generate();
        let mut down = relay("wss://down", &[]);
        down.complete = false;
        down.errors = vec!["connect: connection refused".into()];
        let ok = relay("wss://good", &[enc(&keys, "erv/equipment", "{}", 1)]);
        let (_, m, _) = export_results(&keys, vec![ok, down], meta());
        assert_eq!(m["relays"][0]["complete"], true);
        assert_eq!(m["relays"][1]["errors"][0], "connect: connection refused");
        assert_eq!(m["complete"], false);
        assert!(m["problems"].to_string().contains("wss://down"));
    }

    #[tokio::test]
    async fn end_to_end_from_fake_relays_to_zip() {
        let keys = Keys::generate();
        let (sealed, item) = encrypted(b"synthetic picture", "cardio_route");
        let (_, mut gone) = encrypted(b"another", "cardio_route");
        gone["blobUrl"] = json!("https://phone.lan/gone");
        let sha = item["sha256"].as_str().unwrap().to_string();
        let events = [
            enc(
                &keys,
                "erv/media/library",
                &json!({"items": [item, gone]}).to_string(),
                1,
            ),
            enc(&keys, "erv/weight/2026-01-02", &day(&["a"]), 1),
        ];
        let mut stored: Vec<Stored> = events.iter().map(Stored::from_event).collect();
        stored[1] = Stored::with_raw(&events[1], odd_json(&events[1]));
        let (url, _) = FakeRelay {
            events: stored,
            ..Default::default()
        }
        .spawn()
        .await;
        let b = run_export(
            &keys,
            &[url],
            &["ws://not-allowed".to_string()],
            |_| fast_tuning(),
            meta(),
            |url, _| {
                let sealed = sealed.clone();
                async move {
                    if url.ends_with("gone") {
                        Err("not found".into())
                    } else {
                        Ok(sealed)
                    }
                }
            },
        )
        .await
        .unwrap();
        let entries = read_zip(&b.zip);
        let names: Vec<&str> = entries.iter().map(|(n, _)| n.as_str()).collect();
        let file = format!("files/{sha}");
        assert_eq!(
            names,
            [
                "raw.jsonl",
                "records.json",
                "browser.json",
                &file,
                "manifest.json"
            ]
        );
        assert!(String::from_utf8_lossy(&entries[0].1).contains(&odd_json(&events[1])));
        assert_eq!(entries[3].1, b"synthetic picture");
        let m: Value = serde_json::from_slice(&entries[4].1).unwrap();
        assert_eq!(m, b.manifest);
        assert_eq!(
            (m["format"].as_u64(), m["kind"].as_str()),
            (Some(1), Some("erv-relay-export"))
        );
        assert_eq!(m["files"]["listed"], 2);
        assert_eq!(m["files"]["exported"], 1);
        assert_eq!(m["files"]["missing"][0]["reason"], "not found");
        assert_eq!(m["relays"][1]["complete"], false);
        assert_eq!(m["complete"], false);
        assert_eq!(b.file_name, "erv-relay-export-20261220T143010Z.zip");
    }

    #[tokio::test]
    async fn fails_outright_when_no_relay_can_be_read() {
        let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("ws://{}", l.local_addr().unwrap());
        drop(l);
        let err = run_export(
            &Keys::generate(),
            &[url],
            &[],
            |_| fast_tuning(),
            meta(),
            |_, _| async { Ok(vec![]) },
        )
        .await
        .err()
        .unwrap();
        assert!(err.to_string().contains("no relay could be read"));
    }

    /// `server/tests/golden/relay.zip`, for the ERV server's import tests: what the phone would have
    /// published (`relay_payloads.json`, made by the app's `ServerGoldenExportTest`) and things made
    /// on the web, through this exporter. All made up, with a key made for this file. Rewrite it with
    /// `ERV_WRITE_SHARED=1 cargo test golden_relay_export`.
    #[test]
    fn golden_relay_export() {
        let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../server/tests/golden");
        let keys = Keys::parse(&"01".repeat(32)).unwrap();
        let payloads: BTreeMap<String, String> =
            serde_json::from_slice(&std::fs::read(format!("{dir}/relay_payloads.json")).unwrap())
                .unwrap();
        let at = 1_714_600_000;
        let mut events: Vec<Event> = payloads
            .iter()
            .map(|(d, text)| enc(&keys, d, text, at))
            .collect();
        let (_, item) = encrypted(b"synthetic picture", "cardio_route");
        for (d, text) in [
            // Made on the web, and never seen by the phone.
            ("erv/weight/2024-06-02", r#"{"date":"2024-06-02","workouts":[{"id":"web-lift","source":"MANUAL","entries":[],"webOnly":{"x":1.50}}]}"#.to_string()),
            ("erv/weight/2024-06-03/session/erased-lift", r#"{"date":"2024-06-03","workouts":[{"id":"erased-lift","source":"MANUAL"}]}"#.into()),
            ("erv/training-profile", r#"{"profileVersion":2,"primaryGoal":"endurance","lastModifiedEpochSeconds":1714600000}"#.into()),
            ("erv/standards/results", r#"{"results":[{"id":"result-1","standardId":"custom-moon","eventId":"e1","value":90,"date":"2024-05-01","lastModifiedEpochSeconds":1714000000},{"id":"result-gone","standardId":"custom-moon","eventId":"e1","value":1,"date":"2024-05-01","lastModifiedEpochSeconds":1714000000}],"lastModifiedEpochSeconds":1714000000}"#.into()),
            ("erv/equipment", r#"{"gymMembership":false,"equipment":[{"id":"rings","name":"Rings","modalities":["WEIGHT_TRAINING"]}]}"#.into()),
            ("erv/brand-new", r#"{"n":1.50}"#.into()),
            ("erv/settings", r#"{"dataRelays":["wss://relay.example"]}"#.into()),
            ("erv/media/library", json!({"items": [item]}).to_string()),
        ] {
            events.push(enc(&keys, d, &text, at));
        }
        // Older than the library's list, which doesn't name it.
        events.push(enc(&keys, "erv/workouts/library/workout/forgotten", r#"{"workout":{"id":"forgotten","name":"Forgotten","segments":[]}}"#, at - 9000));
        events.push(deletion(&keys, a_tag(&keys, "erv/weight/2024-06-03/session/erased-lift"), at + 5));
        events.push(app_event(&keys, "erv/cardio/2024-06-04/session/emptied", "", at));

        let c = collect(&keys.public_key().to_hex(), vec![relay("wss://r", &events)]);
        let a = assemble(&keys, &c, "2024-05-13T01:46:40Z").unwrap();
        let mut media = MediaFiles { listed: 1, ..Default::default() };
        media.files.insert(item["sha256"].as_str().unwrap().into(), b"synthetic picture".to_vec());
        media.by_source.insert("cardio_route".into(), 1);
        let mut meta = meta();
        meta.exported_at_unix = 1_715_564_800;
        meta.browser = Some(BTreeMap::from([
            ("erv-workout-drafts:npub1test".into(), json!({
                "orbit-day": {"id": "orbit-day", "name": "Orbit Day, Longer", "segments": [], "savedAtMs": 1_714_600_000_000i64},
                "draft-1": {"id": "draft-1", "name": "Never Published", "segments": [{"id": "s"}], "savedAtMs": 1_714_600_000_000i64},
            }).to_string()),
            ("erv.sidebarCollapsed".into(), "1".into()),
        ]));
        let b = bundle(&meta, &c, &a, &media).unwrap();
        assert_eq!(b.manifest["complete"], true, "{}", b.manifest["problems"]);
        let path = format!("{dir}/relay.zip");
        if std::env::var("ERV_WRITE_SHARED").is_ok() {
            std::fs::write(&path, &b.zip).unwrap();
        }
        // Encryption and signatures differ each time; what the records say doesn't.
        let said = |zip: &[u8]| -> (BTreeMap<String, Value>, Value) {
            let parts: BTreeMap<String, Vec<u8>> = read_zip(zip).into_iter().collect();
            let doc: Value = serde_json::from_slice(&parts["records.json"]).unwrap();
            let m: Value = serde_json::from_slice(&parts["manifest.json"]).unwrap();
            let records = doc["types"].as_object().unwrap().values().flat_map(|l| l.as_array().unwrap());
            // The picture's own key and address are new each time.
            let data = |r: &Value| if r["d_tag"] == "erv/media/library" { Value::Null } else { r["data"].clone() };
            (records.map(|r| (r["d_tag"].as_str().unwrap().into(), data(r))).collect(), m["counts"].clone())
        };
        let golden = std::fs::read(&path).expect("run with ERV_WRITE_SHARED=1 to make it");
        assert_eq!(said(&b.zip), said(&golden), "relay.zip is out of date");
    }
}
