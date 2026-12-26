//! What `erv check` adds to the crate's checks: every file a record names is there and whole, and the
//! exercise index says what the workouts say.

use std::collections::BTreeSet;

use rusqlite::Connection;

use homebrew_server::records;
use homebrew_server::State;

use crate::{files, types};

/// Names each record whose recording or photo is missing or damaged, never the file's hash.
pub fn detail(st: &State, c: &Connection) -> rusqlite::Result<Vec<String>> {
    let mut q = c.prepare("SELECT record_type, record_id, role, sha256, content_sha256 FROM record_files WHERE status = 'stored' ORDER BY record_type, record_id, position")?;
    let rows = q.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?, r.get::<_, String>(3)?, r.get::<_, String>(4)?)))?;
    let mut out = vec![];
    for row in rows {
        let (t, id, role, sha, content) = row?;
        if !files::intact(st, &role, &sha, &content) {
            out.push(format!("{t} {id}: its {role} file is missing or damaged"));
        }
    }
    Ok(out)
}

/// The index is worked out from the workouts, so a wrong one is reported and put right.
pub fn exercise_index(st: &State, c: &Connection) -> rusqlite::Result<Vec<String>> {
    let tx = c.unchecked_transaction()?;
    let rows = |tx: &rusqlite::Transaction<'_>| -> rusqlite::Result<BTreeSet<(String, String, String)>> {
        let mut q = tx.prepare("SELECT workout_id, exercise_id, date FROM weight_workout_exercises")?;
        let r = q.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?.collect();
        r
    };
    let before = rows(&tx)?;
    let rt = st.app.record("weight_workout").expect("registered type");
    let ids: Vec<String> = tx.prepare("SELECT id FROM weight_workouts")?.query_map([], |r| r.get(0))?.collect::<Result<_, _>>()?;
    for id in ids {
        if let Some(rec) = records::load(&tx, rt, &id)? {
            types::index_exercises(&tx, &rec)?;
        }
    }
    let wrong = before.symmetric_difference(&rows(&tx)?).count();
    if wrong == 0 {
        return Ok(vec![]);
    }
    tx.commit()?;
    Ok(vec![format!("exercise index: {wrong} rows were wrong and have been rebuilt")])
}
