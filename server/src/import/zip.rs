//! Reading an export zip from disk. ERV's holds photos and years of detail, so it is never held in
//! memory: the directory is read once, then one entry at a time.
//!
//! Strict on purpose. The two exporters write two plain shapes (EXPORT_FORMAT): STORE with sizes in
//! front, and Java's DEFLATE with sizes behind, ZIP64 when it is large. Anything else is refused.
//! The reasons are fixed words: they never quote the file.

use std::collections::HashMap;
use std::fs::File;
use std::io::{self, BufReader, Read};
use std::os::unix::fs::FileExt;
use std::path::Path;

pub type Refused = &'static str;

const BAD: Refused = "layout";
/// Directory size that no export comes near: about a million entries.
const MAX_DIRECTORY: u64 = 128 * 1024 * 1024;

struct Entry {
    method: u16,
    crc: u32,
    packed: u64,
    size: u64,
    /// Where its data starts.
    at: u64,
}

pub struct Zip {
    file: File,
    names: Vec<String>,
    entries: HashMap<String, Entry>,
}

/// Little-endian fields of a header.
struct Fields<'a>(&'a [u8]);

impl Fields<'_> {
    fn n<const N: usize>(&self, at: usize) -> Result<[u8; N], Refused> {
        self.0.get(at..at + N).and_then(|b| b.try_into().ok()).ok_or(BAD)
    }
    fn u16(&self, at: usize) -> Result<u16, Refused> {
        self.n(at).map(u16::from_le_bytes)
    }
    fn u32(&self, at: usize) -> Result<u32, Refused> {
        self.n(at).map(u32::from_le_bytes)
    }
    fn u64(&self, at: usize) -> Result<u64, Refused> {
        self.n(at).map(u64::from_le_bytes)
    }
}

fn bytes(file: &File, at: u64, n: usize) -> Result<Vec<u8>, Refused> {
    let mut b = vec![0; n];
    file.read_exact_at(&mut b, at).map_err(|_| BAD)?;
    Ok(b)
}

/// Relative, plain, and nothing a path could be tricked with.
fn good_name(n: &str) -> bool {
    n.len() <= 500 && n.split('/').all(|p| !p.is_empty() && p != "." && p != "..") && !n.chars().any(|c| c.is_control() || c == '\\')
}

/// Where the directory is and how many entries it lists: (start, size, count, where it must end).
fn directory(file: &File, len: u64) -> Result<(u64, u64, u64), Refused> {
    let end = len.checked_sub(22).ok_or(BAD)?;
    let b = bytes(file, end, 22)?;
    let f = Fields(&b);
    // One disk and no comment, so the end record is the last 22 bytes.
    if f.u32(0)? != 0x0605_4b50 || f.u32(4)? != 0 || f.u16(20)? != 0 || f.u16(8)? != f.u16(10)? {
        return Err(BAD);
    }
    let (n, size, at) = (f.u16(10)?, f.u32(12)?, f.u32(16)?);
    if n != u16::MAX && size != u32::MAX && at != u32::MAX {
        return if at as u64 + size as u64 == end { Ok((at as u64, size as u64, n as u64)) } else { Err(BAD) };
    }
    let locator_at = end.checked_sub(20).ok_or(BAD)?;
    let b = bytes(file, locator_at, 20)?;
    let l = Fields(&b);
    let end64 = l.u64(8)?;
    if l.u32(0)? != 0x0706_4b50 || l.u32(4)? != 0 || l.u32(16)? != 1 || end64.checked_add(56) != Some(locator_at) {
        return Err(BAD);
    }
    let b = bytes(file, end64, 56)?;
    let e = Fields(&b);
    let (count, size64, at64) = (e.u64(32)?, e.u64(40)?, e.u64(48)?);
    let same = |small: u64, none: u64, big: u64| small == none || small == big;
    let agree = same(n as u64, u16::MAX as u64, count) && same(size as u64, u32::MAX as u64, size64) && same(at as u64, u32::MAX as u64, at64);
    if e.u32(0)? != 0x0606_4b50 || e.u64(4)? != 44 || e.u64(16)? != 0 || e.u64(24)? != count || !agree || at64.checked_add(size64) != Some(end64) {
        return Err(BAD);
    }
    Ok((at64, size64, count))
}

/// The sizes and place a ZIP64 extra field holds, for those the plain fields leave to it.
fn zip64(extra: &[u8], size: &mut u64, packed: &mut u64, at: &mut u64) -> Result<(), Refused> {
    let mut i = 0;
    while i < extra.len() {
        let f = Fields(&extra[i..]);
        let (id, n) = (f.u16(0)?, f.u16(2)? as usize);
        let body = extra.get(i + 4..i + 4 + n).ok_or(BAD)?;
        if id == 1 {
            let mut p = 0;
            for v in [&mut *size, &mut *packed, &mut *at] {
                if *v == u32::MAX as u64 {
                    *v = Fields(body).u64(p)?;
                    p += 8;
                }
            }
        }
        i += 4 + n;
    }
    Ok(())
}

impl Zip {
    /// Read and check the directory, and every entry's own header against it.
    pub fn open(path: &Path) -> Result<Zip, Refused> {
        let file = File::open(path).map_err(|_| "unreadable")?;
        let len = file.metadata().map_err(|_| "unreadable")?.len();
        let (start, size, count) = directory(&file, len)?;
        if size > MAX_DIRECTORY {
            return Err(BAD);
        }
        let dir = bytes(&file, start, size as usize)?;
        let (mut names, mut entries) = (vec![], HashMap::new());
        let (mut i, mut next) = (0usize, 0u64);
        for _ in 0..count {
            let c = Fields(dir.get(i..).ok_or(BAD)?);
            let (flags, method, crc) = (c.u16(8)?, c.u16(10)?, c.u32(16)?);
            let (mut packed, mut full) = (c.u32(20)? as u64, c.u32(24)? as u64);
            let (nl, xl, cl) = (c.u16(28)? as usize, c.u16(30)? as usize, c.u16(32)? as usize);
            let mut at = c.u32(42)? as u64;
            let name = dir.get(i + 46..i + 46 + nl).ok_or(BAD)?;
            zip64(dir.get(i + 46 + nl..i + 46 + nl + xl).ok_or(BAD)?, &mut full, &mut packed, &mut at)?;
            // Only "sizes come after" (3) and "names are UTF-8" (11), and no second disk.
            if c.u32(0)? != 0x0201_4b50 || flags & !0x0808 != 0 || cl != 0 || c.u16(34)? != 0 || at != next {
                return Err(BAD);
            }
            let late = flags & 8 != 0;
            if !matches!(method, 0 | 8) || (method == 0 && (late || packed != full)) {
                return Err(BAD);
            }
            let head = bytes(&file, at, 30)?;
            let l = Fields(&head);
            let (lnl, lxl) = (l.u16(26)? as usize, l.u16(28)? as usize);
            // An entry whose sizes come after may leave these empty or give them too.
            let said = |v: u32, real: u64| (late && v == 0) || v as u64 == real || (v == u32::MAX && real >= u32::MAX as u64);
            if l.u32(0)? != 0x0403_4b50 || l.u16(6)? != flags || l.u16(8)? != method || lnl != nl || bytes(&file, at + 30, nl)? != name {
                return Err(BAD);
            }
            if !said(l.u32(14)?, crc as u64) || !said(l.u32(18)?, packed) || !said(l.u32(22)?, full) {
                return Err(BAD);
            }
            let data = at + 30 + (nl + lxl) as u64;
            let after = data.checked_add(packed).filter(|a| *a <= start).ok_or(BAD)?;
            next = after + if late { descriptor(&file, after, start, crc, packed, full)? } else { 0 };
            let name = std::str::from_utf8(name).ok().filter(|n| good_name(n)).ok_or("entry name")?;
            if entries.insert(name.to_string(), Entry { method, crc, packed, size: full, at: data }).is_some() {
                return Err("entry name");
            }
            names.push(name.to_string());
            i += 46 + nl + xl;
        }
        if next != start || i as u64 != size {
            return Err(BAD);
        }
        if names.last().map(String::as_str) != Some("manifest.json") {
            return Err("no manifest");
        }
        Ok(Zip { file, names, entries })
    }

    /// In the file's order. The manifest is last.
    pub fn names(&self) -> impl Iterator<Item = &str> {
        self.names.iter().map(String::as_str)
    }

    pub fn size(&self, name: &str) -> Option<u64> {
        self.entries.get(name).map(|e| e.size)
    }

    /// One entry's content. Reading it to the end fails unless its length and checksum are right.
    pub fn read(&self, name: &str) -> Result<Box<dyn Read + '_>, Refused> {
        let e = self.entries.get(name).ok_or("missing part")?;
        let raw = BufReader::with_capacity(64 * 1024, Part { file: &self.file, at: e.at, left: e.packed });
        let content: Box<dyn Read + '_> = if e.method == 8 { Box::new(flate2::bufread::DeflateDecoder::new(raw)) } else { Box::new(raw) };
        Ok(Box::new(Checked { content, crc: flate2::Crc::new(), left: e.size, want: e.crc }))
    }
}

/// The sizes written after an entry's data; returns how long they are. The signature is optional in
/// the format, but Java always writes it.
fn descriptor(file: &File, at: u64, limit: u64, crc: u32, packed: u64, size: u64) -> Result<u64, Refused> {
    let room = limit.saturating_sub(at).min(24) as usize;
    let b = bytes(file, at, room)?;
    let f = Fields(&b);
    if f.u32(0)? != 0x0807_4b50 || f.u32(4)? != crc {
        return Err(BAD);
    }
    if f.u32(8)? as u64 == packed && f.u32(12)? as u64 == size {
        return Ok(16);
    }
    if f.u64(8)? == packed && f.u64(16)? == size {
        return Ok(24);
    }
    Err(BAD)
}

/// A stretch of the file, read without moving anyone else's place in it.
struct Part<'a> {
    file: &'a File,
    at: u64,
    left: u64,
}

impl Read for Part<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = buf.len().min(usize::try_from(self.left).unwrap_or(usize::MAX));
        if n == 0 {
            return Ok(0);
        }
        let got = self.file.read_at(&mut buf[..n], self.at)?;
        if got == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        self.at += got as u64;
        self.left -= got as u64;
        Ok(got)
    }
}

struct Checked<'a> {
    content: Box<dyn Read + 'a>,
    crc: flate2::Crc,
    left: u64,
    want: u32,
}

impl Read for Checked<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let bad = || io::Error::new(io::ErrorKind::InvalidData, "entry content");
        if buf.is_empty() {
            return Ok(0);
        }
        if self.left == 0 {
            // Nothing may follow, and what came must be what was promised.
            return if self.content.read(&mut [0])? == 0 && self.crc.sum() == self.want { Ok(0) } else { Err(bad()) };
        }
        let n = buf.len().min(usize::try_from(self.left).unwrap_or(usize::MAX));
        let got = self.content.read(&mut buf[..n])?;
        if got == 0 {
            return Err(bad());
        }
        self.crc.update(&buf[..got]);
        self.left -= got as u64;
        Ok(got)
    }
}
