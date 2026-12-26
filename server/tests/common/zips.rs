//! Zips as the two exporters write them, and as nobody should: made here byte by byte, so the reader
//! is never tested against itself.

use std::io::Write;

#[derive(Clone, Copy, PartialEq)]
pub enum How {
    /// The web server's: STORE, sizes in the local header.
    Store,
    /// Java's `ZipOutputStream`: DEFLATE, sizes after the data.
    Deflate,
    /// Java's, for an entry over 4 GiB: the same with ZIP64 sizes.
    Deflate64,
}

pub struct ZipMaker {
    pub out: Vec<u8>,
    central: Vec<u8>,
    count: u64,
    how: How,
    /// Bytes already written away by `flush`.
    gone: u64,
}

pub fn crc32(data: &[u8]) -> u32 {
    let mut c = flate2::Crc::new();
    c.update(data);
    c.sum()
}

impl ZipMaker {
    pub fn new(how: How) -> Self {
        Self { out: vec![], central: vec![], count: 0, how, gone: 0 }
    }
    pub fn add(&mut self, name: &str, data: &[u8]) -> &mut Self {
        let packed = match self.how {
            How::Store => data.to_vec(),
            _ => {
                let mut e = flate2::write::DeflateEncoder::new(vec![], flate2::Compression::fast());
                e.write_all(data).unwrap();
                e.finish().unwrap()
            }
        };
        let (flags, method): (u16, u16) = if self.how == How::Store { (0x0800, 0) } else { (0x0808, 8) };
        let (crc, at) = (crc32(data), self.gone + self.out.len() as u64);
        let late = self.how != How::Store;
        let o = &mut self.out;
        o.extend(0x0403_4b50u32.to_le_bytes());
        o.extend(20u16.to_le_bytes());
        o.extend(flags.to_le_bytes());
        o.extend(method.to_le_bytes());
        o.extend([0; 4]);
        o.extend(if late { 0 } else { crc }.to_le_bytes());
        o.extend(if late { 0 } else { packed.len() as u32 }.to_le_bytes());
        o.extend(if late { 0 } else { data.len() as u32 }.to_le_bytes());
        o.extend((name.len() as u16).to_le_bytes());
        o.extend(0u16.to_le_bytes());
        o.extend(name.as_bytes());
        o.extend(&packed);
        if late {
            o.extend(0x0807_4b50u32.to_le_bytes());
            o.extend(crc.to_le_bytes());
            if self.how == How::Deflate64 {
                o.extend((packed.len() as u64).to_le_bytes());
                o.extend((data.len() as u64).to_le_bytes());
            } else {
                o.extend((packed.len() as u32).to_le_bytes());
                o.extend((data.len() as u32).to_le_bytes());
            }
        }
        let big = self.how == How::Deflate64;
        let c = &mut self.central;
        c.extend(0x0201_4b50u32.to_le_bytes());
        c.extend([20, 0, 20, 0]);
        c.extend(flags.to_le_bytes());
        c.extend(method.to_le_bytes());
        c.extend([0; 4]);
        c.extend(crc.to_le_bytes());
        c.extend(if big { u32::MAX } else { packed.len() as u32 }.to_le_bytes());
        c.extend(if big { u32::MAX } else { data.len() as u32 }.to_le_bytes());
        c.extend((name.len() as u16).to_le_bytes());
        c.extend(if big { 28u16 } else { 0 }.to_le_bytes());
        c.extend([0; 10]);
        c.extend(if big { u32::MAX } else { at as u32 }.to_le_bytes());
        c.extend(name.as_bytes());
        if big {
            c.extend(1u16.to_le_bytes());
            c.extend(24u16.to_le_bytes());
            c.extend((data.len() as u64).to_le_bytes());
            c.extend((packed.len() as u64).to_le_bytes());
            c.extend(at.to_le_bytes());
        }
        self.count += 1;
        self
    }
    /// Write what there is to a file, for a zip too large to hold.
    pub fn flush(&mut self, to: &mut impl Write) {
        to.write_all(&self.out).unwrap();
        self.gone += self.out.len() as u64;
        self.out.clear();
    }
    pub fn finish(&mut self) -> Vec<u8> {
        let (at, size) = (self.gone + self.out.len() as u64, self.central.len() as u64);
        let o = &mut self.out;
        o.append(&mut self.central);
        let big = self.how == How::Deflate64;
        if big {
            let end = self.gone + o.len() as u64;
            o.extend(0x0606_4b50u32.to_le_bytes());
            o.extend(44u64.to_le_bytes());
            o.extend([45, 0, 45, 0]);
            o.extend([0; 8]);
            o.extend(self.count.to_le_bytes());
            o.extend(self.count.to_le_bytes());
            o.extend(size.to_le_bytes());
            o.extend(at.to_le_bytes());
            o.extend(0x0706_4b50u32.to_le_bytes());
            o.extend(0u32.to_le_bytes());
            o.extend(end.to_le_bytes());
            o.extend(1u32.to_le_bytes());
        }
        o.extend(0x0605_4b50u32.to_le_bytes());
        o.extend([0; 4]);
        let n = if big { u16::MAX } else { self.count as u16 };
        o.extend(n.to_le_bytes());
        o.extend(n.to_le_bytes());
        o.extend(if big { u32::MAX } else { size as u32 }.to_le_bytes());
        o.extend(if big { u32::MAX } else { at as u32 }.to_le_bytes());
        o.extend([0; 2]);
        std::mem::take(o)
    }
}
