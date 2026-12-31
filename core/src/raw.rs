//! Experimental little-endian, independently verifiable RAW_SENSOR frames.
use std::io::{self, ErrorKind, Read, Write};
const MAX: usize = 128 * 1024 * 1024;
fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}
fn layout(w: u32, h: u32) -> io::Result<(usize, usize)> {
    let row = (w as usize).checked_mul(2).ok_or_else(invalid)?;
    let n = row.checked_mul(h as usize).ok_or_else(invalid)?;
    if n == 0 || n > MAX {
        return Err(invalid());
    }
    Ok((row, n))
}
pub fn append(
    out: impl Write,
    w: u32,
    h: u32,
    stride: usize,
    ts: u64,
    data: &[u8],
) -> io::Result<()> {
    write_frame(out, w, h, stride, ts, data, false)
}
pub fn write_frame(
    mut out: impl Write,
    w: u32,
    h: u32,
    stride: usize,
    ts: u64,
    data: &[u8],
    packed: bool,
) -> io::Result<()> {
    let (mut row, mut n) = layout(w, h)?;
    if packed {
        if !w.is_multiple_of(4) || !h.is_multiple_of(2) {
            return Err(invalid());
        }
        row = w as usize / 4 * 5;
        n = row * h as usize;
    }
    let end = stride
        .checked_mul(h as usize - 1)
        .and_then(|x| x.checked_add(row))
        .ok_or_else(invalid)?;
    if stride < row || end > data.len() {
        return Err(invalid());
    }
    let mut header = [0u8; 20];
    header[..4].copy_from_slice(if packed { b"TR10" } else { b"TR01" });
    header[4..8].copy_from_slice(&w.to_le_bytes());
    header[8..12].copy_from_slice(&h.to_le_bytes());
    header[12..].copy_from_slice(&ts.to_le_bytes());
    let mut crc = crc32fast::Hasher::new();
    crc.update(&header);
    out.write_all(&header)?;
    if stride == row {
        crc.update(&data[..n]);
        out.write_all(&data[..n])?;
    } else {
        for line in data.chunks(stride).take(h as usize) {
            crc.update(&line[..row]);
            out.write_all(&line[..row])?;
        }
    }
    out.write_all(&crc.finalize().to_le_bytes())
}
/// TRB1 stores RAW10 in independently bit-packed tiles.
/// Incompressible frames fall back to original packed bytes.
pub fn pack_tiles(data: &[u8], out: &mut Vec<u8>) {
    out.clear();
    for tile in data.chunks(80) {
        let groups = tile.len() / 5;
        let mut flags = 0u32;
        for g in tile.as_chunks::<5>().0.iter() {
            flags |= u32::from_le_bytes(g[..4].try_into().unwrap());
        }
        let flags = (flags | (flags >> 8) | (flags >> 16) | (flags >> 24)) & 255;
        let width = (32 - flags.leading_zeros()) as usize;
        out.push(width as u8);
        let mut accumulator = 0u64;
        let mut bits = 0usize;
        for g in tile.as_chunks::<5>().0.iter() {
            let word = g[0] as u64
                | (g[1] as u64) << width
                | (g[2] as u64) << (width * 2)
                | (g[3] as u64) << (width * 3);
            accumulator |= word << bits;
            bits += width * 4;
            while bits >= 8 {
                out.push(accumulator as u8);
                accumulator >>= 8;
                bits -= 8;
            }
        }
        if bits > 0 {
            out.push(accumulator as u8);
        }
        out.extend(tile.as_chunks::<5>().0.iter().take(groups).map(|g| g[4]));
    }
}
fn unpack_tiles(data: &[u8], size: usize) -> io::Result<Vec<u8>> {
    let mut out = Vec::with_capacity(size);
    let mut offset = 0;
    while out.len() < size {
        let groups = (size - out.len()).min(80) / 5;
        let width = *data.get(offset).ok_or_else(invalid)? as usize;
        if width > 8 {
            return Err(invalid());
        }
        offset += 1;
        let upper = (groups * 4 * width).div_ceil(8);
        let end = offset + upper + groups;
        if end > data.len() {
            return Err(invalid());
        }
        let mut bit = 0;
        for i in 0..groups {
            for _ in 0..4 {
                let v = if width == 0 {
                    0
                } else {
                    let byte = bit / 8;
                    let a = data[offset + byte] as u16;
                    let b = if byte + 1 < upper {
                        data[offset + byte + 1] as u16
                    } else {
                        0
                    };
                    (((a | (b << 8)) >> (bit % 8)) & ((1 << width) - 1)) as u8
                };
                out.push(v);
                bit += width;
            }
            out.push(data[offset + upper + i]);
        }
        offset = end;
    }
    if offset != data.len() {
        return Err(invalid());
    }
    Ok(out)
}

pub fn write_lossless(
    mut out: impl Write,
    w: u32,
    h: u32,
    stride: usize,
    ts: u64,
    data: &[u8],
) -> io::Result<()> {
    let (_, n) = layout(w, h)?;
    if !w.is_multiple_of(4) || !h.is_multiple_of(2) {
        return Err(invalid());
    }
    let row = w as usize / 4 * 5;
    let size = n / 8 * 5;
    if stride < row
        || (h as usize - 1)
            .checked_mul(stride)
            .and_then(|v| v.checked_add(row))
            .is_none_or(|v| v > data.len())
    {
        return Err(invalid());
    }
    thread_local! {static SCRATCH:std::cell::RefCell<(Vec<u8>,Vec<u8>)>=Default::default();}
    SCRATCH.with(|scratch| {
        let mut scratch = scratch.borrow_mut();
        let (split, encoded) = &mut *scratch;
        split.resize(size, 0);
        for (y, line) in data.chunks(stride).take(h as usize).enumerate() {
            split[y * row..(y + 1) * row].copy_from_slice(&line[..row]);
        }
        pack_tiles(split, encoded);
        let len = encoded.len();
        if len.saturating_add(4) >= size {
            return write_frame(out, w, h, stride, ts, data, true);
        }
        let mut header = [0u8; 24];
        header[..4].copy_from_slice(b"TRB1");
        header[4..8].copy_from_slice(&w.to_le_bytes());
        header[8..12].copy_from_slice(&h.to_le_bytes());
        header[12..20].copy_from_slice(&ts.to_le_bytes());
        header[20..].copy_from_slice(&(len as u32).to_le_bytes());
        let mut crc = crc32fast::Hasher::new();
        crc.update(&header);
        crc.update(&encoded[..len]);
        out.write_all(&header)?;
        out.write_all(&encoded[..len])?;
        out.write_all(&crc.finalize().to_le_bytes())
    })
}
#[derive(Debug)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
    pub timestamp_ns: u64,
    pub data: Vec<u8>,
}
pub fn read(input: impl Read) -> io::Result<Option<Frame>> {
    read_internal(input, true)
}
/// Validate the complete frame without expanding verified packed samples.
pub fn verify(input: impl Read) -> io::Result<Option<Frame>> {
    read_internal(input, false)
}
fn read_internal(mut input: impl Read, expand: bool) -> io::Result<Option<Frame>> {
    let mut header = [0u8; 20];
    if input.read(&mut header[..1])? == 0 {
        return Ok(None);
    }
    input.read_exact(&mut header[1..])?;
    let shuffled = &header[..4] == b"TRL1";
    let tiled = &header[..4] == b"TRB1";
    let compressed = tiled || shuffled || &header[..4] == b"TRL2";
    let packed = compressed || &header[..4] == b"TR10";
    if !packed && &header[..4] != b"TR01" {
        return Err(invalid());
    }
    let width = u32::from_le_bytes(header[4..8].try_into().unwrap());
    let height = u32::from_le_bytes(header[8..12].try_into().unwrap());
    let timestamp_ns = u64::from_le_bytes(header[12..].try_into().unwrap());
    let (_, n) = layout(width, height)?;
    if packed && (!width.is_multiple_of(4) || !height.is_multiple_of(2)) {
        return Err(invalid());
    }
    let mut crc = crc32fast::Hasher::new();
    crc.update(&header);
    let size = if packed { n / 8 * 5 } else { n };
    let payload = if compressed {
        let mut b = [0; 4];
        input.read_exact(&mut b)?;
        crc.update(&b);
        let len = u32::from_le_bytes(b) as usize;
        if len == 0 || len >= size {
            return Err(invalid());
        }
        len
    } else {
        size
    };
    let mut data = vec![0; payload];
    input.read_exact(&mut data)?;
    let mut tag = [0; 4];
    input.read_exact(&mut tag)?;
    crc.update(&data);
    if crc.finalize() != u32::from_le_bytes(tag) {
        return Err(invalid());
    }
    if tiled {
        data = unpack_tiles(&data, size)?;
    } else if compressed {
        let split = lz4_flex::block::decompress(&data, size).map_err(|_| invalid())?;
        if split.len() != size {
            return Err(invalid());
        }
        if !shuffled {
            data = split;
        } else {
            let (high, low) = split.split_at(size / 5 * 4);
            data.clear();
            data.reserve(size);
            for (g, l) in high.as_chunks::<4>().0.iter().zip(low) {
                data.extend_from_slice(g);
                data.push(*l);
            }
        }
    }
    if packed && expand {
        let mut decoded = Vec::with_capacity(n);
        for group in data.as_chunks::<5>().0.iter() {
            for i in 0..4 {
                let v = ((group[i] as u16) << 2) | ((group[4] >> (2 * i)) & 3) as u16;
                decoded.extend_from_slice(&v.to_le_bytes());
            }
        }
        data = decoded;
    }
    Ok(Some(Frame {
        width,
        height,
        timestamp_ns,
        data,
    }))
}
/// Average four sites of the same colour in each 4x4 tile, preserving
/// Bayer phase. RAW10 stays packed. The last row need not have padding.
pub fn half_bayer(
    data: &[u8],
    w: u32,
    h: u32,
    stride: usize,
    packed: bool,
    out: &mut Vec<u8>,
) -> io::Result<()> {
    layout(w, h)?;
    if !w.is_multiple_of(8) || !h.is_multiple_of(4) {
        return Err(invalid());
    }
    let row = w as usize * if packed { 5 } else { 8 } / 4;
    if stride < row
        || (h as usize - 1)
            .checked_mul(stride)
            .and_then(|v| v.checked_add(row))
            .is_none_or(|n| n > data.len())
    {
        return Err(invalid());
    }
    out.clear();
    out.reserve(row / 2 * (h as usize / 2));
    let sample = |line: &[u8], x: usize| -> u32 {
        if packed {
            let g = x / 4 * 5;
            ((line[g + x % 4] as u32) << 2) | ((line[g + 4] >> (2 * (x % 4))) & 3) as u32
        } else {
            u16::from_le_bytes([line[x * 2], line[x * 2 + 1]]) as u32
        }
    };
    for y in 0..h as usize / 2 {
        let offset = (4 * (y / 2) + y % 2) * stride;
        let a = &data[offset..offset + row];
        let b = &data[offset + 2 * stride..offset + 2 * stride + row];
        for group in 0..w as usize / 8 {
            let mut lsb = 0;
            for k in 0..4 {
                let x = group * 8 + (k / 2) * 4 + k % 2;
                let v = ((sample(a, x) + sample(a, x + 2) + sample(b, x) + sample(b, x + 2) + 2)
                    / 4) as u16;
                if packed {
                    out.push((v >> 2) as u8);
                    lsb |= ((v & 3) as u8) << (k * 2);
                } else {
                    out.extend_from_slice(&v.to_le_bytes());
                }
            }
            if packed {
                out.push(lsb);
            }
        }
    }
    Ok(())
}
/// Sparse 2x2 CFA sampling. The first 80 output bytes hold 16 histogram bins,
/// RGB hit counts and clipped sites. Optional RGBA mask follows.
pub fn meter_bayer(
    data: &[u8],
    shape: [usize; 3],
    packed: bool,
    phase: u8,
    white: u32,
    black: [u32; 4],
    out: &mut [u8],
) -> bool {
    let [w, h, pitch] = shape;
    if !(4..=32768).contains(&w)
        || !(2..=32768).contains(&h)
        || phase > 3
        || white == 0
        || white > 65535
        || pitch > 262144
        || pitch < (if packed { w.div_ceil(4) * 5 } else { w * 2 })
        || data.len() < (h - 1) * pitch + if packed { w.div_ceil(4) * 5 } else { w * 2 }
    {
        return false;
    }
    let sites = ((w + 28) / 32) * ((h + 30) / 32);
    if out.len() < 80 || (out.len() > 80 && out.len() < 80 + 4 * sites) {
        return false;
    }
    let mut bins = [0u32; 20];
    let limit = if packed { 1023 } else { white };
    let threshold = black.map(|b| (0.98 + 0.02 * b as f64 / white as f64) * limit as f64);
    let mut pos = 80;
    for y in (0..h - 1).step_by(32) {
        for x in (0..w - 3).step_by(32) {
            let mut hit = false;
            for (i, &minimum) in threshold.iter().enumerate() {
                let row = (y + i / 2) * pitch;
                let v = if packed {
                    let p = row + x / 4 * 5;
                    u32::from(data[p + i % 2]) * 4 + u32::from((data[p + 4] >> (2 * (i % 2))) & 3)
                } else {
                    let p = row + 2 * (x + i % 2);
                    u32::from(u16::from_le_bytes([data[p], data[p + 1]]))
                };
                bins[(16 * v / limit).min(15) as usize] += 1;
                if v as f64 >= minimum {
                    bins[16 + [0, 1, 1, 2][phase as usize ^ i]] += 1;
                    hit = true;
                }
            }
            bins[19] += u32::from(hit);
            if out.len() > 80 {
                out[pos..pos + 4].copy_from_slice(&[0, 0, 0, if hit { 255 } else { 0 }]);
                pos += 4;
            }
        }
    }
    for (n, b) in bins.iter().zip(out.as_chunks_mut::<4>().0) {
        b.copy_from_slice(&n.to_le_bytes());
    }
    true
}

#[cfg(test)]
mod tests {
    #[test]
    fn invalid_geometry_is_rejected_before_writing() {
        for (w, h) in [(4, 0), (0, 2), (u32::MAX, 2), (5, 2), (4, 3)] {
            let mut out = Vec::new();
            assert!(super::write_frame(&mut out, w, h, 5, 0, &[], true).is_err());
            assert!(out.is_empty());
        }
    }

    use super::*;
    #[test]
    fn sparse_meter_handles_padding_and_rejects_short_buffers() {
        let mut out = [0u8; 84];
        let mut src = [0u8; 16];
        src[0] = 255;
        assert!(super::meter_bayer(
            &src,
            [4, 2, 8],
            true,
            0,
            1023,
            [64; 4],
            &mut out
        ));
        assert_eq!(
            (out[0], out[60], out[64], out[76], out[83]),
            (3, 1, 1, 1, 255)
        );
        assert!(!super::meter_bayer(
            &src[..12],
            [4, 2, 8],
            true,
            0,
            1023,
            [64; 4],
            &mut out
        ));
        src[1] = 3;
        assert!(super::meter_bayer(
            &src,
            [4, 2, 8],
            false,
            3,
            1023,
            [64; 4],
            &mut out
        ));
        assert_eq!((out[64], out[72]), (0, 1));
    }
    #[test]
    fn packed_tiles_all_widths_and_partial() {
        for width in 0..=8 {
            let mask = ((1u16 << width) - 1) as u8;
            let input: Vec<u8> = (0..185)
                .map(|i| {
                    if i % 5 == 4 {
                        (i * 31) as u8
                    } else {
                        (i * 23) as u8 & mask
                    }
                })
                .collect();
            let mut encoded = Vec::new();
            pack_tiles(&input, &mut encoded);
            assert_eq!(unpack_tiles(&encoded, input.len()).unwrap(), input);
            assert!(unpack_tiles(&encoded[..encoded.len() - 1], input.len()).is_err());
        }
    }
    #[test]
    fn compressed_roundtrip() {
        let src = [20, 21, 20, 21, 228].repeat(4096);
        let mut bytes = Vec::new();
        write_lossless(&mut bytes, 128, 128, 160, 1, &src).unwrap();
        assert_eq!(&bytes[..4], b"TRB1");
        let mut plain = Vec::new();
        write_frame(&mut plain, 128, 128, 160, 1, &src, true).unwrap();
        assert_eq!(
            read(&bytes[..]).unwrap().unwrap().data,
            read(&plain[..]).unwrap().unwrap().data
        );
        bytes[30] ^= 1;
        assert!(read(&bytes[..]).is_err());
    }
    #[test]
    fn packed_roundtrip() {
        let mut bytes = Vec::new();
        write_frame(
            &mut bytes,
            4,
            2,
            6,
            42,
            &[0, 1, 2, 255, 228, 99, 0, 1, 2, 255, 228],
            true,
        )
        .unwrap();
        let f = read(&bytes[..]).unwrap().unwrap();
        assert_eq!(f.data, [0, 0, 5, 0, 10, 0, 255, 3].repeat(2));
        bytes[21] ^= 1;
        assert!(read(&bytes[..]).is_err());
    }
    #[test]
    fn half_resolution_preserves_phase() {
        let mut out = Vec::new();
        let data: Vec<u8> = (0..32u16).flat_map(u16::to_le_bytes).collect();
        half_bayer(&data, 8, 4, 16, false, &mut out).unwrap();
        assert_eq!(
            out,
            [9, 10, 13, 14, 17, 18, 21, 22]
                .into_iter()
                .flat_map(u16::to_le_bytes)
                .collect::<Vec<_>>()
        );
        let src = [0, 1, 2, 255, 228, 0, 1, 2, 255, 228, 0, 0].repeat(4);
        half_bayer(&src[..46], 8, 4, 12, true, &mut out).unwrap();
        assert_eq!(out, [1, 128, 1, 128, 153].repeat(2));
        assert!(half_bayer(&src[..45], 8, 4, 12, true, &mut out).is_err());
    }
    #[test]
    fn padding() {
        let mut bytes = Vec::new();
        append(&mut bytes, 1, 2, 4, 123, &[2, 0, 9, 9, 3, 0]).unwrap();
        let f = read(&bytes[..]).unwrap().unwrap();
        assert_eq!(f.data, [2, 0, 3, 0]);
        assert_eq!(f.timestamp_ns, 123);
        assert!(append(&mut bytes, 2, 2, 4, 0, &[0; 7]).is_err());
    }
    #[test]
    fn interrupted() {
        let mut bytes = Vec::new();
        append(&mut bytes, 2, 2, 4, 1, &[0; 8]).unwrap();
        for end in 1..bytes.len() {
            assert!(read(&bytes[..end]).is_err())
        }
        bytes[20] ^= 1;
        assert!(read(&bytes[..]).is_err());
    }
}
