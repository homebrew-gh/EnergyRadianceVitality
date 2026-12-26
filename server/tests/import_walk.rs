//! Reading a stored value piece by piece (SCHEMA §8.1): one day at a time, each byte for byte.

mod common;

use std::io::Read;

use erv::import::walk::walk;

type Piece = (String, Option<usize>, String);

fn all(text: &str, lists: &[&str]) -> Result<Vec<Piece>, &'static str> {
    let mut out = vec![];
    walk(text.as_bytes(), lists, &mut |k, i, raw| {
        out.push((k.into(), i, raw.get().into()));
        Ok(())
    })?;
    Ok(out)
}

fn is(k: &str, i: Option<usize>, v: &str) -> Piece {
    (k.into(), i, v.into())
}

#[test]
fn entries_come_one_by_one_as_they_were_written() {
    let text = r#" { "logs" : [ {"date":"2024-01-01","w":1.50} , {"b":[1, 2]} ], "routines": [{"id":"r"}], "x": 1e2, "logs2": null } "#;
    let want = vec![
        is("logs", Some(0), r#"{"date":"2024-01-01","w":1.50}"#),
        is("logs", Some(1), r#"{"b":[1, 2]}"#),
        is("routines", None, r#"[{"id":"r"}]"#),
        is("x", None, "1e2"),
        is("logs2", None, "null"),
    ];
    assert_eq!(all(text, &["logs", "logs2"]).unwrap(), want);
    assert_eq!(all("{}", &["logs"]).unwrap(), vec![]);
    assert_eq!(all(r#"{"logs":[]}"#, &["logs"]).unwrap(), vec![]);
}

#[test]
fn a_list_that_is_something_else_is_kept_whole() {
    assert_eq!(all(r#"{"logs":{"a":1}}"#, &["logs"]).unwrap(), vec![is("logs", None, r#"{"a":1}"#)]);
    assert_eq!(all(r#"{"logs":"no"}"#, &["logs"]).unwrap(), vec![is("logs", None, r#""no""#)]);
}

#[test]
fn broken_text_is_refused() {
    for bad in ["", "[]", "1", "{", r#"{"logs":[{"a":1}"#, r#"{"logs":[1,]}"#, r#"{"logs":[1]} x"#, r#"{"logs":[1] "a":2}"#, "{\"a\":\"\u{1}\"}"] {
        assert!(all(bad, &["logs"]).is_err(), "{bad:?}");
    }
    assert!(walk(&b"{\"a\":\"\xff\"}"[..], &[], &mut |_, _, _| Ok(())).is_err(), "not UTF-8");
}

#[test]
fn a_refusal_stops_the_walk() {
    let mut seen = 0;
    let r = walk(&br#"{"logs":[1,2,3]}"#[..], &["logs"], &mut |_, _, _| {
        seen += 1;
        if seen == 2 { Err("enough") } else { Ok(()) }
    });
    assert_eq!((r, seen), (Err("enough"), 2));
}

/// Text of any length comes through without being gathered: the reader has given only a little more
/// than what has been handed over.
#[test]
fn a_long_history_is_never_held_whole() {
    use std::cell::Cell;
    struct Long<'a> {
        n: usize,
        buf: Vec<u8>,
        given: &'a Cell<usize>,
    }
    const DAYS: usize = 20_000;
    impl Read for Long<'_> {
        fn read(&mut self, out: &mut [u8]) -> std::io::Result<usize> {
            if self.buf.is_empty() && self.n <= DAYS {
                self.buf = match self.n {
                    0 => br#"{"logs":[0"#.to_vec(),
                    DAYS => b"]}".to_vec(),
                    n => format!(r#",{{"n":{n},"pad":"{}"}}"#, "x".repeat(1000)).into_bytes(),
                };
                self.n += 1;
            }
            let k = out.len().min(self.buf.len());
            out[..k].copy_from_slice(&self.buf[..k]);
            self.buf.drain(..k);
            self.given.set(self.given.get() + k);
            Ok(k)
        }
    }
    let given = Cell::new(0);
    let (mut handed, mut most, mut count) = (0, 0, 0);
    walk(Long { n: 0, buf: vec![], given: &given }, &["logs"], &mut |_, _, raw| {
        most = most.max(given.get() - handed);
        handed += raw.get().len();
        count += 1;
        Ok(())
    })
    .unwrap();
    assert_eq!(count, DAYS);
    assert!(given.get() > 20_000_000);
    assert!(most < 300_000, "held {most} bytes");
}
