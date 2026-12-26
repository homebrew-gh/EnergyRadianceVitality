//! Running the importer in a test.

use std::path::PathBuf;

use erv::import::{run, Options};
use homebrew_server::ApiResult;
use serde_json::Value;

use super::exports::{PhoneExportBuilder, RelayExportBuilder};
use super::*;

/// Olive's Nostr keys are the ones the made-up exports are made with.
pub fn importer_world() -> World {
    let w = world();
    add_keys(&w.ts, &w.owner);
    w
}
pub fn add_keys(ts: &TestServer, who: &Person) {
    for k in ["ab".repeat(32), RelayExportBuilder::new().pubkey()] {
        ts.sql(|c| c.execute("INSERT INTO user_nostr_keys (pubkey, user_id, label, added_utc) VALUES (?1, ?2, 'test', '2024-01-01T00:00:00.000Z')", [&k, &who.id]).unwrap());
    }
}

pub struct Files {
    pub dir: tempfile::TempDir,
    pub phone: PathBuf,
    pub relay: Option<PathBuf>,
}
pub fn files(phone: &[u8], relay: Option<&[u8]>) -> Files {
    let dir = tempfile::tempdir().unwrap();
    let p = dir.path().join("phone.zip");
    std::fs::write(&p, phone).unwrap();
    let r = relay.map(|b| {
        let r = dir.path().join("relay.zip");
        std::fs::write(&r, b).unwrap();
        r
    });
    Files { dir, phone: p, relay: r }
}

pub async fn go(w: &World, f: &Files, opts: Options) -> ApiResult<Value> {
    run(&w.ts.state, &caller(&w.owner), "home", &f.phone, f.relay.as_deref(), opts).await
}
/// Import both, and expect it to work.
pub async fn both(w: &World, p: &PhoneExportBuilder, r: Option<&RelayExportBuilder>) -> Value {
    let rep = go(w, &files(&p.zip(), r.map(|r| r.zip()).as_deref()), Options::default()).await.unwrap_or_else(|e| panic!("{e}"));
    assert_eq!(rep["status"], "ok", "{rep:#}");
    rep
}

/// A record by its app id, with its files.
pub async fn get(w: &World, t: &str, app_id: &str) -> Option<Value> {
    let sql = format!("SELECT (SELECT id FROM {} WHERE external_id = 'client:{app_id}' AND deleted_utc IS NULL AND creator_user_id = '{}')", table(t), w.owner.id);
    let id: Option<String> = w.ts.sql(|c| c.query_row(&sql, [], |r| r.get(0)).unwrap());
    let r = w.ts.get(&format!("{API}/{}/{}", plural(t), id?), b(&w.owner)).await;
    assert_eq!(r.code(), 200, "{}", said(&r));
    Some(r.json)
}

/// Every row of every table but those named, as text.
pub fn dump(ts: &TestServer, skip: &[&str]) -> std::collections::BTreeMap<String, Vec<String>> {
    ts.sql(|c| {
        let names: Vec<String> = c.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND sql NOT LIKE '%VIRTUAL%' AND name NOT LIKE 'sqlite_%'").unwrap().query_map([], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        names
            .into_iter()
            .filter(|n| !skip.contains(&n.as_str()))
            .map(|n| {
                let mut st = c.prepare(&format!("SELECT * FROM {n}")).unwrap();
                let k = st.column_count();
                let mut rows: Vec<String> = st.query_map([], |r| Ok((0..k).map(|i| format!("{:?}|", r.get_ref(i).unwrap())).collect())).unwrap().map(Result::unwrap).collect();
                rows.sort();
                (n, rows)
            })
            .collect()
    })
}

/// Every path under one of the data folder's folders.
pub fn tree(ts: &TestServer, sub: &str) -> Vec<String> {
    fn walk(p: &std::path::Path, out: &mut Vec<String>) {
        for e in std::fs::read_dir(p).into_iter().flatten().flatten() {
            out.push(e.path().display().to_string());
            if e.path().is_dir() {
                walk(&e.path(), out);
            }
        }
    }
    let mut v = vec![];
    walk(&ts.dir.path().join(sub), &mut v);
    v.sort();
    v
}

/// How many entries the report puts on one of its lists.
pub fn listed(rep: &Value, list: &str) -> usize {
    rep["lists"][list].as_array().unwrap_or_else(|| panic!("no list {list}")).len()
}
