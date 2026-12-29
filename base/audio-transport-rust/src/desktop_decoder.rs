// SPDX-License-Identifier: GPL-3.0-only
//! Desktop audio decoder facade backed by Symphonia and a handle-indexed session registry.

mod probe;
mod registry;
mod session;
#[cfg(test)]
mod tests;

use std::fs::File;
use std::io::Cursor;
use std::path::Path;

use symphonia::core::io::{MediaSource, MediaSourceStream, MediaSourceStreamOptions};

pub use probe::AudioInfo;

use probe::hint_from_extension;
use registry::{insert_session, remove_session, with_session, with_session_mut};
use session::DecoderSession;

pub fn open_file(path: &str) -> Result<i64, String> {
    let file_path = Path::new(path);
    let file = File::open(file_path).map_err(|e| format!("open file failed: {e}"))?;
    let byte_len = file.metadata().ok().map(|m| m.len());
    let hint = hint_from_extension(file_path.extension().and_then(|e| e.to_str()));
    let mss = MediaSourceStream::new(Box::new(file), MediaSourceStreamOptions::default());
    let session = DecoderSession::open_mss(mss, hint, byte_len)?;
    insert_session(session)
}

pub fn open_bytes(bytes: Vec<u8>, hint_ext: Option<&str>) -> Result<i64, String> {
    let byte_len = Some(bytes.len() as u64);
    let hint = hint_from_extension(hint_ext);
    let cursor = Cursor::new(bytes);
    let mss = MediaSourceStream::new(Box::new(cursor), MediaSourceStreamOptions::default());
    let session = DecoderSession::open_mss(mss, hint, byte_len)?;
    insert_session(session)
}

pub fn open_media_source(
    source: Box<dyn MediaSource>,
    hint_ext: Option<&str>,
    byte_len: Option<u64>,
    bitrate_override_kbps: Option<i64>,
) -> Result<i64, String> {
    let hint = hint_from_extension(hint_ext);
    let mss = MediaSourceStream::new(source, MediaSourceStreamOptions::default());
    let mut session = DecoderSession::open_mss(mss, hint, byte_len)?;
    if let Some(kbps) = bitrate_override_kbps.filter(|&v| v > 0) {
        if session.info.bitrate_kbps <= 0 {
            session.info.bitrate_kbps = kbps;
        }
    }
    insert_session(session)
}

pub fn probe_info(handle: i64) -> Result<[i64; 5], String> {
    with_session(handle, |session| Ok(session.info.as_array()))
}

pub fn probe_codec(handle: i64) -> Result<String, String> {
    with_session(handle, |session| Ok(session.info.codec.clone()))
}

pub fn read_interleaved_f32(
    handle: i64,
    out: &mut [f32],
    max_frames: usize,
) -> Result<usize, String> {
    with_session_mut(handle, |session| {
        session.read_interleaved_f32(out, max_frames)
    })
}

pub fn read_interleaved_with<F, R>(
    handle: i64,
    raw_array_len: usize,
    max_frames: usize,
    copy_fn: F,
) -> Result<usize, String>
where
    F: FnOnce(&[f32]) -> Result<R, String>,
{
    with_session_mut(handle, |session| {
        session.read_interleaved_with(raw_array_len, max_frames, copy_fn)
    })
}

pub fn seek_ms(handle: i64, position_ms: i64) -> Result<(), String> {
    with_session_mut(handle, |session| session.seek_ms(position_ms))
}

pub fn close(handle: i64) {
    remove_session(handle);
}
