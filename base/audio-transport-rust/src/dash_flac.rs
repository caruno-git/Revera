// SPDX-License-Identifier: GPL-3.0-only
//! ISOBMFF DASH-FLAC box extraction (`dfLa` STREAMINFO and `mdat` frame payloads).

use std::borrow::Cow;

/// Extracts the FLAC STREAMINFO slice from an ISOBMFF init segment's `dfLa` box.
pub fn extract_stream_info_slice(init: &[u8]) -> Option<&[u8]> {
    let k = init.windows(4).position(|w| w == b"dfLa")?;
    let hdr_end = k.checked_add(12)?;
    if hdr_end > init.len() {
        return None;
    }
    let len = ((init[k + 9] as usize) << 16)
        | ((init[k + 10] as usize) << 8)
        | (init[k + 11] as usize);
    if len == 0 {
        return None;
    }
    init.get(hdr_end..hdr_end.checked_add(len)?)
}

/// Extracts the FLAC STREAMINFO block from an ISOBMFF init segment's `dfLa` box.
pub fn extract_stream_info(init: &[u8]) -> Option<Vec<u8>> {
    extract_stream_info_slice(init).map(|s| s.to_vec())
}

#[inline]
fn next_box(seg: &[u8], i: usize) -> Option<(usize, usize, &[u8])> {
    if i.checked_add(8)? > seg.len() {
        return None;
    }
    let size32 = u32::from_be_bytes([seg[i], seg[i + 1], seg[i + 2], seg[i + 3]]) as u64;
    let (size, hdr): (u64, usize) = match size32 {
        1 => {
            if i.checked_add(16)? > seg.len() {
                return None;
            }
            let s64 = u64::from_be_bytes(seg[i + 8..i + 16].try_into().ok()?);
            (s64, 16)
        }
        0 => ((seg.len() - i) as u64, 8),
        _ => (size32, 8),
    };
    let remaining = (seg.len() - i) as u64;
    if size < (hdr as u64) || size > remaining {
        return None;
    }
    Some((size as usize, hdr, &seg[i + 4..i + 8]))
}

fn scan_mdat_boxes<'a>(seg: &'a [u8], mut offset: usize, mut visit: impl FnMut(&'a [u8])) {
    while let Some((box_len, hdr, box_type)) = next_box(seg, offset) {
        if box_type == b"mdat" {
            visit(&seg[offset + hdr..offset + box_len]);
        }
        offset += box_len;
    }
}

/// Extracts all `mdat` payloads from a fragmented MP4 segment with overflow-safe 32/64-bit box bounds.
/// Borrows directly from `seg` when there is at most one `mdat` box.
pub fn extract_mdat_payloads_cow(seg: &[u8]) -> Cow<'_, [u8]> {
    let mut first: Option<&[u8]> = None;
    let mut i = 0usize;
    while let Some((box_len, hdr, box_type)) = next_box(seg, i) {
        if box_type == b"mdat" {
            let payload = &seg[i + hdr..i + box_len];
            match first {
                None => first = Some(payload),
                Some(prev) => {
                    let next_off = i + box_len;
                    let mut total = prev.len() + payload.len();
                    scan_mdat_boxes(seg, next_off, |chunk| total += chunk.len());
                    let mut out = Vec::with_capacity(total);
                    out.extend_from_slice(prev);
                    out.extend_from_slice(payload);
                    scan_mdat_boxes(seg, next_off, |chunk| out.extend_from_slice(chunk));
                    return Cow::Owned(out);
                }
            }
        }
        i += box_len;
    }
    Cow::Borrowed(first.unwrap_or(&[]))
}

/// Concatenates every `mdat` box payload from a fragmented MP4 segment using
/// overflow-safe bounds checks for both 32-bit and 64-bit (`size == 1`) boxes.
pub fn extract_mdat_payloads(seg: &[u8]) -> Vec<u8> {
    extract_mdat_payloads_cow(seg).into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_dfla_stream_info() {
        let mut init = vec![0u8; 20];
        init[4..8].copy_from_slice(b"dfLa");
        init[15] = 4;
        init[16..20].copy_from_slice(&[1, 2, 3, 4]);
        assert_eq!(extract_stream_info(&init), Some(vec![1, 2, 3, 4]));
        assert_eq!(extract_stream_info(b"no_box_here"), None);
    }

    #[test]
    fn extracts_mdat_and_ignores_overflowing_64bit_boxes() {
        let mut seg = Vec::new();
        seg.extend_from_slice(&12u32.to_be_bytes());
        seg.extend_from_slice(b"mdat");
        seg.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD]);
        seg.extend_from_slice(&1u32.to_be_bytes());
        seg.extend_from_slice(b"mdat");
        seg.extend_from_slice(&(0x1_0000_0000u64).to_be_bytes());
        assert_eq!(extract_mdat_payloads(&seg), vec![0xAA, 0xBB, 0xCC, 0xDD]);
    }

    #[test]
    fn concatenates_multiple_mdat_boxes_and_zero_sized_eof_box() {
        let mut seg = Vec::new();
        seg.extend_from_slice(&10u32.to_be_bytes());
        seg.extend_from_slice(b"moof\x00\x01");
        seg.extend_from_slice(&10u32.to_be_bytes());
        seg.extend_from_slice(b"mdat\x11\x22");
        seg.extend_from_slice(&0u32.to_be_bytes());
        seg.extend_from_slice(b"mdat\x33\x44\x55");
        let cow = extract_mdat_payloads_cow(&seg);
        assert!(matches!(cow, Cow::Owned(_)));
        assert_eq!(cow.as_ref(), &[0x11, 0x22, 0x33, 0x44, 0x55]);
    }
}
