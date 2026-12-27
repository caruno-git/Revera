// SPDX-License-Identifier: GPL-3.0-only
//! Spotify track audio stream resolution, decryption, Ogg offset framing, and decoder handoff.

use std::io::{self, Read, Seek, SeekFrom};
use std::sync::Mutex;
use std::time::Duration;

use librespot_audio::{AudioDecrypt, AudioFile, StreamLoaderController};
use librespot_core::{session::Session, FileId, SpotifyId, SpotifyUri};
use librespot_metadata::{audio::AudioFileFormat, Metadata, Track};
use symphonia::core::io::MediaSource;

use crate::desktop_decoder;

use super::session::active_session;
use super::status::{runtime, set_last_error};

const SPOTIFY_OGG_HEADER_BYTES: u64 = 167;
const TRACK_OPEN_TIMEOUT: Duration = Duration::from_secs(25);

fn choose_ogg_format_order(preferred_bitrate_kbps: i32) -> [AudioFileFormat; 3] {
    match preferred_bitrate_kbps {
        1..=112 => [
            AudioFileFormat::OGG_VORBIS_96,
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::OGG_VORBIS_320,
        ],
        113..=200 => [
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::OGG_VORBIS_320,
            AudioFileFormat::OGG_VORBIS_96,
        ],
        _ => [
            AudioFileFormat::OGG_VORBIS_320,
            AudioFileFormat::OGG_VORBIS_160,
            AudioFileFormat::OGG_VORBIS_96,
        ],
    }
}

fn format_bitrate_kbps(fmt: AudioFileFormat) -> i64 {
    match fmt {
        AudioFileFormat::OGG_VORBIS_320 => 320,
        AudioFileFormat::OGG_VORBIS_160 => 160,
        AudioFileFormat::OGG_VORBIS_96 => 96,
        _ => 160,
    }
}

fn select_file_from_track(
    track: &Track,
    order: &[AudioFileFormat; 3],
) -> Option<(AudioFileFormat, FileId)> {
    order
        .iter()
        .find_map(|fmt| track.files.get(fmt).map(|fid| (*fmt, *fid)))
}

async fn resolve_track_file(
    session: &Session,
    uri: &SpotifyUri,
    preferred_bitrate_kbps: i32,
) -> Result<(SpotifyId, AudioFileFormat, FileId), String> {
    let order = choose_ogg_format_order(preferred_bitrate_kbps);
    let track = Track::get(session, uri)
        .await
        .map_err(|e| format!("Track::get failed: {e}"))?;
    if let Some((fmt, fid)) = select_file_from_track(&track, &order) {
        let tid = SpotifyId::try_from(&track.id).map_err(|e| format!("bad track id: {e}"))?;
        return Ok((tid, fmt, fid));
    }
    for alt_uri in track.alternatives.iter() {
        if let Ok(alt_track) = Track::get(session, alt_uri).await {
            if let Some((fmt, fid)) = select_file_from_track(&alt_track, &order) {
                let tid = SpotifyId::try_from(&alt_track.id)
                    .map_err(|e| format!("bad alt track id: {e}"))?;
                return Ok((tid, fmt, fid));
            }
        }
    }
    Err("No playable Ogg Vorbis audio file available for track".to_string())
}

fn detect_ogg_header_offset(prefix: &[u8]) -> u64 {
    if prefix.len() >= 4 && &prefix[..4] == b"OggS" {
        return 0;
    }
    let offset = SPOTIFY_OGG_HEADER_BYTES as usize;
    if prefix.len() >= offset + 4 && &prefix[offset..offset + 4] == b"OggS" {
        return SPOTIFY_OGG_HEADER_BYTES;
    }
    prefix
        .windows(4)
        .position(|w| w == b"OggS")
        .map(|p| p as u64)
        .unwrap_or(SPOTIFY_OGG_HEADER_BYTES)
}

fn resolve_relative_seek(base: u64, delta: i64, limit: u64) -> io::Result<u64> {
    let next = (base as i64)
        .checked_add(delta)
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "seek overflow"))?;
    if next < 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "seek before start",
        ));
    }
    Ok((next as u64).min(limit))
}

struct OffsetMediaSource<T: Read + Seek + Send> {
    inner: Mutex<T>,
    controller: Option<StreamLoaderController>,
    header_offset: u64,
    payload_len: u64,
}

impl<T: Read + Seek + Send> OffsetMediaSource<T> {
    fn new(
        mut reader: T,
        total_len: u64,
        controller: Option<StreamLoaderController>,
    ) -> io::Result<Self> {
        let mut probe = [0u8; 256];
        let mut filled = 0usize;
        while filled < probe.len() {
            let n = reader.read(&mut probe[filled..])?;
            if n == 0 {
                break;
            }
            filled += n;
        }
        let header_offset = detect_ogg_header_offset(&probe[..filled]).min(total_len);
        reader.seek(SeekFrom::Start(header_offset))?;
        let payload_len = total_len.saturating_sub(header_offset);
        Ok(Self {
            inner: Mutex::new(reader),
            controller,
            header_offset,
            payload_len,
        })
    }
}

impl<T: Read + Seek + Send> Drop for OffsetMediaSource<T> {
    fn drop(&mut self) {
        if let Some(ref ctrl) = self.controller {
            ctrl.close();
        }
    }
}

impl<T: Read + Seek + Send> Read for OffsetMediaSource<T> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let mut guard = self
            .inner
            .lock()
            .map_err(|_| io::Error::other("librespot reader lock poisoned"))?;
        guard.read(buf)
    }
}

impl<T: Read + Seek + Send> Seek for OffsetMediaSource<T> {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let mut guard = self
            .inner
            .lock()
            .map_err(|_| io::Error::other("librespot reader lock poisoned"))?;
        let target = match pos {
            SeekFrom::Start(offset) => offset.min(self.payload_len),
            SeekFrom::End(delta) => resolve_relative_seek(self.payload_len, delta, self.payload_len)?,
            SeekFrom::Current(delta) => {
                let raw_cur = guard.stream_position()?;
                let rel_cur = raw_cur.saturating_sub(self.header_offset);
                resolve_relative_seek(rel_cur, delta, self.payload_len)?
            }
        };
        let actual = guard.seek(SeekFrom::Start(self.header_offset + target))?;
        Ok(actual.saturating_sub(self.header_offset))
    }
}

impl<T: Read + Seek + Send> MediaSource for OffsetMediaSource<T> {
    fn is_seekable(&self) -> bool {
        true
    }

    fn byte_len(&self) -> Option<u64> {
        Some(self.payload_len)
    }
}

pub fn open_track(track_uri: &str, preferred_bitrate_kbps: i32) -> Result<i64, String> {
    let uri = SpotifyUri::from_uri(track_uri.trim())
        .map_err(|e| format!("Invalid Spotify URI '{track_uri}': {e}"))?;
    let (session, is_premium) = active_session()?;
    if !is_premium {
        set_last_error("PREMIUM_REQUIRED");
        return Err("PREMIUM_REQUIRED".to_string());
    }

    let rt = runtime()?;
    let opened = rt.block_on(async {
        tokio::time::timeout(TRACK_OPEN_TIMEOUT, async {
            let (track_id, fmt, file_id) =
                resolve_track_file(&session, &uri, preferred_bitrate_kbps).await?;
            let kbps = format_bitrate_kbps(fmt);
            let bytes_per_sec = ((kbps as usize) * 1024) / 8;
            let encrypted = AudioFile::open(&session, file_id, bytes_per_sec)
                .await
                .map_err(|e| format!("AudioFile::open failed: {e}"))?;
            let controller = encrypted
                .get_stream_loader_controller()
                .map_err(|e| format!("StreamLoaderController failed: {e}"))?;
            let total_len = controller.len() as u64;
            controller.set_stream_mode();
            let key = session
                .audio_key()
                .request(track_id, file_id)
                .await
                .map_err(|e| format!("AudioKey request failed: {e}"))?;
            let decrypted = AudioDecrypt::new(Some(key), encrypted);
            Ok::<_, String>((decrypted, controller, total_len, kbps))
        })
        .await
    });

    let (decrypted, controller, total_len, kbps) = match opened {
        Ok(Ok(parts)) => parts,
        Ok(Err(e)) => {
            set_last_error(e.clone());
            return Err(e);
        }
        Err(_) => {
            let err = "Spotify track open timed out".to_string();
            set_last_error(err.clone());
            return Err(err);
        }
    };

    let source = OffsetMediaSource::new(decrypted, total_len, Some(controller)).map_err(|e| {
        let msg = format!("Spotify Ogg stream header probe failed: {e}");
        set_last_error(msg.clone());
        msg
    })?;
    let payload_len = source.payload_len;
    let handle = desktop_decoder::open_media_source(
        Box::new(source),
        Some("ogg"),
        Some(payload_len),
        Some(kbps),
    )
    .map_err(|e| {
        set_last_error(e.clone());
        e
    })?;
    set_last_error("");
    Ok(handle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn detects_spotify_167_byte_ogg_header_and_seeks_cleanly() {
        let mut raw = vec![0xAAu8; SPOTIFY_OGG_HEADER_BYTES as usize];
        raw.extend_from_slice(b"OggS_payload_0123456789");
        let total = raw.len() as u64;
        let mut src = OffsetMediaSource::new(Cursor::new(raw), total, None).expect("open");
        assert_eq!(src.header_offset, SPOTIFY_OGG_HEADER_BYTES);
        assert_eq!(src.byte_len(), Some(23));

        let mut head = [0u8; 4];
        src.read_exact(&mut head).expect("read head");
        assert_eq!(&head, b"OggS");

        assert_eq!(src.seek(SeekFrom::Start(13)).expect("seek start"), 13);
        let mut tail = [0u8; 10];
        src.read_exact(&mut tail).expect("read tail");
        assert_eq!(&tail, b"0123456789");

        assert_eq!(src.seek(SeekFrom::End(-4)).expect("seek end"), 19);
        let mut last4 = [0u8; 4];
        src.read_exact(&mut last4).expect("read last4");
        assert_eq!(&last4, b"6789");

        assert_eq!(src.seek(SeekFrom::Current(-10)).expect("seek current"), 13);
        assert!(src.seek(SeekFrom::Current(-20)).is_err());
    }

    #[test]
    fn chooses_expected_ogg_bitrate_priority() {
        assert_eq!(
            choose_ogg_format_order(320)[0],
            AudioFileFormat::OGG_VORBIS_320
        );
        assert_eq!(
            choose_ogg_format_order(160)[0],
            AudioFileFormat::OGG_VORBIS_160
        );
        assert_eq!(
            choose_ogg_format_order(96)[0],
            AudioFileFormat::OGG_VORBIS_96
        );
    }
}
