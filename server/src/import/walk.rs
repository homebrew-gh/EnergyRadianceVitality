//! One stored value, piece by piece. A phone's cardio log holds every route it ever recorded, so it
//! is read one day at a time and never held whole. Each piece is handed over byte for byte.

use std::fmt;
use std::io::{BufReader, Read};

use serde::de::{DeserializeSeed, Deserializer, Error, MapAccess, SeqAccess, Visitor};
use serde_json::value::RawValue;

use super::zip::Refused;

/// Told a top-level key, the place in its list, and the text. The place is `None` for a value that
/// is handed over whole.
pub type Visit<'a> = dyn FnMut(&str, Option<usize>, &RawValue) -> Result<(), Refused> + 'a;

/// Walk a JSON object. The entries of each list named in `lists` come one by one; every other value
/// comes whole.
pub fn walk(from: impl Read, lists: &[&str], visit: &mut Visit<'_>) -> Result<(), Refused> {
    let mut why = None;
    let mut de = serde_json::Deserializer::from_reader(BufReader::with_capacity(64 * 1024, from));
    let done = de.deserialize_map(Top { lists, visit, why: &mut why }).and_then(|()| de.end());
    match (done, why) {
        (Ok(()), _) => Ok(()),
        (Err(_), Some(why)) => Err(why),
        (Err(_), None) => Err("not valid JSON"),
    }
}

struct Top<'a, 'v> {
    lists: &'a [&'a str],
    visit: &'a mut Visit<'v>,
    why: &'a mut Option<Refused>,
}

impl<'de> Visitor<'de> for Top<'_, '_> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("an object")
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<String>()? {
            let mut piece = Piece { key: &key, visit: &mut *self.visit, why: &mut *self.why };
            if self.lists.contains(&key.as_str()) {
                map.next_value_seed(List(piece))?;
            } else {
                let raw: Box<RawValue> = map.next_value()?;
                piece.hand(None, &raw)?;
            }
        }
        Ok(())
    }
}

struct Piece<'a, 'v> {
    key: &'a str,
    visit: &'a mut Visit<'v>,
    why: &'a mut Option<Refused>,
}

impl Piece<'_, '_> {
    fn hand<E: Error>(&mut self, at: Option<usize>, raw: &RawValue) -> Result<(), E> {
        (self.visit)(self.key, at, raw).map_err(|why| {
            *self.why = Some(why);
            E::custom(why)
        })
    }
    fn whole<E: Error>(mut self, text: String) -> Result<(), E> {
        let raw = RawValue::from_string(text).map_err(E::custom)?;
        self.hand(None, &raw)
    }
}

/// A value that should be a list. Anything else is handed over whole, so nothing is passed by.
struct List<'a, 'v>(Piece<'a, 'v>);

impl<'de> DeserializeSeed<'de> for List<'_, '_> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, d: D) -> Result<(), D::Error> {
        d.deserialize_any(self)
    }
}

impl<'de> Visitor<'de> for List<'_, '_> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("a value")
    }
    fn visit_seq<A: SeqAccess<'de>>(mut self, mut seq: A) -> Result<(), A::Error> {
        let mut at = 0;
        while let Some(raw) = seq.next_element::<Box<RawValue>>()? {
            self.0.hand(Some(at), &raw)?;
            at += 1;
        }
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        let mut text = String::from("{");
        while let Some((k, v)) = map.next_entry::<String, Box<RawValue>>()? {
            if text.len() > 1 {
                text.push(',');
            }
            text.push_str(&serde_json::to_string(&k).map_err(A::Error::custom)?);
            text.push(':');
            text.push_str(v.get());
        }
        text.push('}');
        self.0.whole(text)
    }
    fn visit_unit<E: Error>(self) -> Result<(), E> {
        self.0.whole("null".into())
    }
    fn visit_bool<E: Error>(self, v: bool) -> Result<(), E> {
        self.0.whole(v.to_string())
    }
    fn visit_i64<E: Error>(self, v: i64) -> Result<(), E> {
        self.0.whole(v.to_string())
    }
    fn visit_u64<E: Error>(self, v: u64) -> Result<(), E> {
        self.0.whole(v.to_string())
    }
    fn visit_f64<E: Error>(self, v: f64) -> Result<(), E> {
        self.0.whole(serde_json::to_string(&v).map_err(E::custom)?)
    }
    fn visit_str<E: Error>(self, v: &str) -> Result<(), E> {
        self.0.whole(serde_json::to_string(v).map_err(E::custom)?)
    }
}
