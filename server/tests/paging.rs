//! Every list pages completely: each record exactly once, though many share a sort value.

mod common;
use common::*;
use std::collections::HashSet;

#[tokio::test(flavor = "multi_thread")]
async fn lists_page_completely() {
    let w = world();
    let ts = &w.ts;
    let mut pages = 0;
    for (t, pl) in TYPES.iter().filter(|(t, _)| !ONE_EACH.contains(t)) {
        let key = pl.replace('-', "_");
        let mut want = HashSet::new();
        for n in 0..60 {
            // One day for all of them, but for a body day, which has its own.
            want.insert(make(ts, &w.owner, "home", t, body_for(t, if *t == "body_day" { n } else { 0 })).await);
        }
        let mut got: Vec<String> = vec![];
        let mut cursor: Option<String> = None;
        loop {
            let c = cursor.map(|c| format!("&cursor={c}")).unwrap_or_default();
            let r = ts.get(&format!("{API}/{pl}?limit=17{c}"), b(&w.owner)).await;
            assert_eq!(r.code(), 200, "{t}: {}", said(&r));
            got.extend(r.json[&key].as_array().unwrap().iter().map(id));
            pages += 1;
            cursor = r.json["next_cursor"].as_str().map(str::to_string);
            if cursor.is_none() {
                break;
            }
        }
        let set: HashSet<String> = got.iter().cloned().collect();
        assert_eq!(set.len(), got.len(), "{t}: a record came back twice while paging");
        assert_eq!(set, want, "{t}: paging lost records");
    }
    assert_eq!(pages, 31 * 4);
    for bad in ["x", "aTox"] {
        assert_eq!(ts.get(&format!("{API}/goals?cursor={bad}"), b(&w.owner)).await.code(), 400, "{bad}");
    }
}
