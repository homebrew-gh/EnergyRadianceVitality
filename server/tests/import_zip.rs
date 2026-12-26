//! Reading an export from disk (SCHEMA §8.1): what the exporters write is read whole, and anything
//! cut, changed or odd is refused before a record is looked at.

mod common;

use std::io::Read;

use common::zips::{How, ZipMaker};
use erv::import::zip::Zip;

const ALL: [How; 3] = [How::Store, How::Deflate, How::Deflate64];

fn sample(how: How) -> Vec<u8> {
    let photo: Vec<u8> = (0..200_000u32).map(|i| ((i * 7919) >> 5) as u8).collect();
    ZipMaker::new(how).add("stores/erv_cardio/values.json", b"{}").add("files/aa", &photo).add("manifest.json", b"{\"format\":1}").finish()
}

fn open(bytes: &[u8]) -> Result<Zip, &'static str> {
    use std::sync::atomic::{AtomicU32, Ordering};
    static N: AtomicU32 = AtomicU32::new(0);
    let path = std::env::temp_dir().join(format!("erv-zip-{}-{}", std::process::id(), N.fetch_add(1, Ordering::Relaxed)));
    std::fs::write(&path, bytes).unwrap();
    let z = Zip::open(&path);
    // The open file stays readable.
    std::fs::remove_file(&path).unwrap();
    z
}

/// Everything in it, or why not.
fn whole(bytes: &[u8]) -> Result<Vec<(String, Vec<u8>)>, String> {
    let z = open(bytes)?;
    let names: Vec<String> = z.names().map(str::to_string).collect();
    let mut out = vec![];
    for n in names {
        let mut b = vec![];
        z.read(&n)?.read_to_end(&mut b).map_err(|e| e.to_string())?;
        if z.size(&n) != Some(b.len() as u64) {
            return Err("size".into());
        }
        out.push((n, b));
    }
    Ok(out)
}

#[test]
fn both_exporters_zips_are_read() {
    for how in ALL {
        let got = whole(&sample(how)).unwrap();
        assert_eq!(got.iter().map(|(n, _)| n.as_str()).collect::<Vec<_>>(), ["stores/erv_cardio/values.json", "files/aa", "manifest.json"]);
        assert_eq!(got[1].1.len(), 200_000);
        assert_eq!(got[2].1, b"{\"format\":1}");
    }
}

#[test]
fn a_cut_off_file_is_refused() {
    for how in ALL {
        let z = sample(how);
        for cut in [0, 1, 21, 22, z.len() / 2, z.len() - 23, z.len() - 1] {
            assert!(open(&z[..cut]).is_err(), "cut at {cut}");
        }
        let mut longer = z.clone();
        longer.push(0);
        assert!(open(&longer).is_err(), "a byte after the end");
    }
}

/// Every byte matters but the few no reader uses: versions, times and file attributes.
#[test]
fn a_changed_byte_is_noticed() {
    let mut tried = 0;
    for how in ALL {
        let z = ZipMaker::new(how).add("app/a", b"one two three one two three").add("manifest.json", b"{}").finish();
        let good = whole(&z).unwrap();
        for i in 0..z.len() {
            let mut bad = z.clone();
            bad[i] ^= 0x10;
            tried += 1;
            if let Ok(got) = whole(&bad) {
                assert!(got == good, "byte {i} changed what was read, and nobody noticed");
            }
        }
    }
    assert!(tried > 700, "only {tried}");
}

#[test]
fn odd_zips_are_refused() {
    let z = |names: &[&str]| {
        let mut m = ZipMaker::new(How::Deflate);
        names.iter().for_each(|n| {
            m.add(n, b"x");
        });
        m.finish()
    };
    assert!(open(&z(&["app/a", "manifest.json"])).is_ok());
    assert!(open(&z(&["app/a"])).is_err(), "no manifest: it was cut off");
    assert!(open(&z(&["manifest.json", "app/a"])).is_err(), "the manifest is last");
    assert!(open(&z(&["app/a", "app/a", "manifest.json"])).is_err(), "a name twice");
    for bad in ["../a", "/a", "app/../a", "app//a", "app\\a", "", "app/", "app/\u{0}a"] {
        assert!(open(&z(&[bad, "manifest.json"])).is_err(), "{bad:?}");
    }
}

/// A small file that unpacks without end stops at the size it gave.
#[test]
fn an_entry_never_unpacks_past_its_size() {
    let mut z = ZipMaker::new(How::Deflate).add("app/a", &vec![0; 5_000_000]).add("manifest.json", b"{}").finish();
    let from = 5_000_000u32.to_le_bytes();
    let places: Vec<usize> = (0..z.len() - 4).filter(|i| z[*i..*i + 4] == from).collect();
    assert_eq!(places.len(), 2, "after the data and in the directory");
    for p in places {
        z[p..p + 4].copy_from_slice(&1000u32.to_le_bytes());
    }
    let zip = open(&z).unwrap();
    let mut got = vec![];
    assert!(zip.read("app/a").unwrap().read_to_end(&mut got).is_err());
    assert!(got.len() <= 1000, "{}", got.len());
}
