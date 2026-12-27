// SPDX-License-Identifier: GPL-3.0-only
use std::io::{self, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use librespot_audio::{AudioDecrypt, AudioFile, StreamLoaderController};
use librespot_core::{
    authentication::Credentials,
    cache::Cache,
    config::SessionConfig,
    session::Session,
    FileId, SpotifyId, SpotifyUri,
};
use librespot_metadata::{audio::AudioFileFormat, Metadata, Track};
use symphonia::core::io::MediaSource;

use crate::desktop_decoder;

const SPOTIFY_OGG_HEADER_BYTES: u64 = 167;
const AUDIO_CACHE_LIMIT_BYTES: u64 = 512 * 1024 * 1024;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(20);
const TRACK_OPEN_TIMEOUT: Duration = Duration::from_secs(25);

#[derive(Default)]
struct LibrespotManager {
    session: Option<Session>,
    cache_dir: Option<PathBuf>,
    username: String,
    premium: bool,
    last_error: String,
}

static RUNTIME: OnceLock<Result<tokio::runtime::Runtime, String>> = OnceLock::new();
static MANAGER: OnceLock<Mutex<LibrespotManager>> = OnceLock::new();

fn runtime() -> Result<&'static tokio::runtime::Runtime, String> {
    RUNTIME
        .get_or_init(|| {
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .thread_name("revera-librespot")
                .enable_all()
                .build()
                .map_err(|e| format!("tokio runtime init failed: {e}"))
        })
        .as_ref()
        .map_err(Clone::clone)
}

fn manager() -> &'static Mutex<LibrespotManager> {
    MANAGER.get_or_init(|| Mutex::new(LibrespotManager::default()))
}

fn set_last_error(msg: impl Into<String>) {
    if let Ok(mut guard) = manager().lock() {
        guard.last_error = msg.into();
    }
}

pub fn last_error() -> String {
    manager()
        .lock()
        .map(|g| g.last_error.clone())
        .unwrap_or_default()
}

fn build_cache(cache_dir: &Path) -> Result<Cache, String> {
    let creds_dir = cache_dir.join("creds");
    let audio_dir = cache_dir.join("audio");
    Cache::new(
        Some(creds_dir),
        None,
        Some(audio_dir),
        Some(AUDIO_CACHE_LIMIT_BYTES),
    )
    .map_err(|e| format!("librespot cache init failed: {e}"))
}

fn has_saved_credentials(cache_dir: &Path) -> bool {
    cache_dir.join("creds").join("credentials.json").is_file()
}

fn format_status_json(
    connected: bool,
    premium: bool,
    username: &str,
    has_saved: bool,
    error: &str,
) -> String {
    serde_json::json!({
        "connected": connected,
        "premium": premium,
        "username": username,
        "hasSavedCredentials": has_saved,
        "error": error,
    })
    .to_string()
}

fn is_session_premium(session: &Session) -> bool {
    let attr = session.get_user_attribute("type").unwrap_or_default();
    let lower = attr.to_ascii_lowercase();
    if lower == "premium" || lower.starts_with("premium") {
        return true;
    }
    if lower == "free" || lower == "open" {
        return false;
    }
    let streaming = session
        .get_user_attribute("streaming-rules")
        .unwrap_or_default();
    !streaming.contains("shuffle-mode")
}

fn detect_env_proxy() -> Option<url::Url> {
    for key in [
        "HTTPS_PROXY",
        "https_proxy",
        "HTTP_PROXY",
        "http_proxy",
        "ALL_PROXY",
        "all_proxy",
    ] {
        let Ok(raw) = std::env::var(key) else {
            continue;
        };
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            continue;
        }
        let candidate = if trimmed.contains("://") {
            trimmed.to_string()
        } else {
            format!("http://{trimmed}")
        };
        if let Ok(parsed) = url::Url::parse(&candidate) {
            if matches!(parsed.scheme(), "http" | "https") && parsed.host_str().is_some() {
                return Some(parsed);
            }
        }
    }
    None
}

fn connect_with_credentials(
    cache_dir: &Path,
    credentials: Credentials,
    persist_credentials: bool,
) -> String {
    let rt = match runtime() {
        Ok(rt) => rt,
        Err(e) => {
            set_last_error(e.clone());
            return format_status_json(false, false, "", has_saved_credentials(cache_dir), &e);
        }
    };
    let cache = match build_cache(cache_dir) {
        Ok(c) => c,
        Err(e) => {
            set_last_error(e.clone());
            return format_status_json(false, false, "", has_saved_credentials(cache_dir), &e);
        }
    };
    let mut cfg = SessionConfig::default();
    let tmp_dir = cache_dir.join("tmp");
    let _ = std::fs::create_dir_all(&tmp_dir);
    cfg.tmp_dir = tmp_dir;
    if let Some(proxy_url) = detect_env_proxy() {
        cfg.proxy = Some(proxy_url);
    }

    // librespot-core 0.8 Session::new captures tokio::runtime::Handle::current(),
    // so construction and connect must run inside our Tokio runtime context.
    let connect_res = rt.block_on(async {
        let session = Session::new(cfg, Some(cache));
        match tokio::time::timeout(
            CONNECT_TIMEOUT,
            session.connect(credentials, persist_credentials),
        )
        .await
        {
            Ok(Ok(())) => Ok(session),
            Ok(Err(e)) => Err(format!("{e}")),
            Err(_) => Err("Spotify Access Point connection timed out".to_string()),
        }
    });

    match connect_res {
        Ok(session) => {
            let username = session.username();
            let premium = is_session_premium(&session);
            if let Ok(mut guard) = manager().lock() {
                if let Some(prev) = guard.session.take() {
                    let _enter = rt.enter();
                    prev.shutdown();
                }
                guard.session = Some(session);
                guard.cache_dir = Some(cache_dir.to_path_buf());
                guard.username = username.clone();
                guard.premium = premium;
                guard.last_error.clear();
            }
            format_status_json(
                true,
                premium,
                &username,
                has_saved_credentials(cache_dir),
                "",
            )
        }
        Err(err) => {
            set_last_error(err.clone());
            format_status_json(false, false, "", has_saved_credentials(cache_dir), &err)
        }
    }
}

pub fn format_panic_status(cache_dir_str: &str, panic_msg: &str) -> String {
    let err = format!("librespot native panic: {panic_msg}");
    set_last_error(err.clone());
    let has_saved = if cache_dir_str.trim().is_empty() {
        false
    } else {
        has_saved_credentials(Path::new(cache_dir_str))
    };
    format_status_json(false, false, "", has_saved, &err)
}

pub fn connect_cached(cache_dir_str: &str) -> String {
    let cache_dir = PathBuf::from(cache_dir_str);
    if let Ok(guard) = manager().lock() {
        if let Some(ref s) = guard.session {
            if !s.is_invalid() {
                return format_status_json(
                    true,
                    guard.premium,
                    &guard.username,
                    has_saved_credentials(&cache_dir),
                    "",
                );
            }
        }
    }
    let cache = match build_cache(&cache_dir) {
        Ok(c) => c,
        Err(e) => {
            set_last_error(e.clone());
            return format_status_json(false, false, "", false, &e);
        }
    };
    let Some(creds) = cache.credentials() else {
        return format_status_json(false, false, "", false, "");
    };
    connect_with_credentials(&cache_dir, creds, true)
}

pub fn connect_access_token(cache_dir_str: &str, access_token: &str) -> String {
    let cache_dir = PathBuf::from(cache_dir_str);
    let trimmed = access_token.trim();
    if trimmed.is_empty() {
        let err = "Empty Spotify access token".to_string();
        set_last_error(err.clone());
        return format_status_json(false, false, "", has_saved_credentials(&cache_dir), &err);
    }
    connect_with_credentials(&cache_dir, Credentials::with_access_token(trimmed), true)
}

pub fn status(cache_dir_str: &str) -> String {
    let cache_dir = PathBuf::from(cache_dir_str);
    let has_saved = has_saved_credentials(&cache_dir);
    if let Ok(guard) = manager().lock() {
        let connected = guard
            .session
            .as_ref()
            .map(|s| !s.is_invalid())
            .unwrap_or(false);
        return format_status_json(
            connected,
            if connected { guard.premium } else { false },
            if connected { &guard.username } else { "" },
            has_saved,
            &guard.last_error,
        );
    }
    format_status_json(false, false, "", has_saved, "")
}

pub fn disconnect(cache_dir_str: &str, clear_saved: bool) {
    if let Ok(mut guard) = manager().lock() {
        if let Some(session) = guard.session.take() {
            if let Ok(rt) = runtime() {
                let _enter = rt.enter();
                session.shutdown();
            } else {
                session.shutdown();
            }
        }
        guard.username.clear();
        guard.premium = false;
        guard.last_error.clear();
    }
    if clear_saved && !cache_dir_str.trim().is_empty() {
        let creds_file = Path::new(cache_dir_str).join("creds").join("credentials.json");
        let _ = std::fs::remove_file(creds_file);
    }
}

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
            SeekFrom::End(delta) => {
                let end = self.payload_len as i64;
                let next = end.checked_add(delta).ok_or_else(|| {
                    io::Error::new(io::ErrorKind::InvalidInput, "seek overflow")
                })?;
                if next < 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidInput,
                        "seek before start",
                    ));
                }
                (next as u64).min(self.payload_len)
            }
            SeekFrom::Current(delta) => {
                let raw_cur = guard.stream_position()?;
                let rel_cur = raw_cur.saturating_sub(self.header_offset) as i64;
                let next = rel_cur.checked_add(delta).ok_or_else(|| {
                    io::Error::new(io::ErrorKind::InvalidInput, "seek overflow")
                })?;
                if next < 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidInput,
                        "seek before start",
                    ));
                }
                (next as u64).min(self.payload_len)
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
    let (session, is_premium) = {
        let guard = manager()
            .lock()
            .map_err(|_| "librespot manager lock poisoned".to_string())?;
        let Some(ref s) = guard.session else {
            return Err("NOT_CONNECTED".to_string());
        };
        if s.is_invalid() {
            return Err("SESSION_CLOSED".to_string());
        }
        (s.clone(), guard.premium)
    };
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
    }

    #[test]
    fn chooses_expected_ogg_bitrate_priority() {
        assert_eq!(choose_ogg_format_order(320)[0], AudioFileFormat::OGG_VORBIS_320);
        assert_eq!(choose_ogg_format_order(160)[0], AudioFileFormat::OGG_VORBIS_160);
        assert_eq!(choose_ogg_format_order(96)[0], AudioFileFormat::OGG_VORBIS_96);
    }
}
