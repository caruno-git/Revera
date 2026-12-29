// SPDX-License-Identifier: GPL-3.0-only
//! Native Windows System Media Transport Controls (WinRT SMTC) bridge.

pub const CLOSED_EVENT_SENTINEL: &str = "__CLOSED__";

#[cfg(any(target_os = "windows", test))]
const MAX_COVER_BYTES: usize = 8 * 1024 * 1024;
#[cfg(any(target_os = "windows", test))]
const TICKS_PER_MS: i64 = 10_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PollEvent {
    Event(String),
    Timeout,
    Closed,
}

#[cfg(any(target_os = "windows", test))]
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct SmtcMetadata {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub cover_url: String,
    pub cover_image_path: String,
    pub duration_ms: i64,
    pub position_ms: i64,
    pub is_playing: bool,
    pub can_next: bool,
    pub can_previous: bool,
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn parse_metadata_json(raw: &str) -> Option<SmtcMetadata> {
    let value: serde_json::Value = serde_json::from_str(raw).ok()?;
    let obj = value.as_object()?;
    let get_str = |key: &str| -> String {
        obj.get(key)
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string()
    };
    let get_i64 = |key: &str| -> i64 {
        obj.get(key)
            .and_then(|v| v.as_i64())
            .unwrap_or(0)
            .max(0)
    };
    let get_bool = |key: &str, default: bool| -> bool {
        obj.get(key).and_then(|v| v.as_bool()).unwrap_or(default)
    };
    Some(SmtcMetadata {
        track_id: get_str("trackId"),
        title: get_str("title"),
        artist: get_str("artist"),
        album: get_str("album"),
        cover_url: get_str("coverUrl"),
        cover_image_path: get_str("coverImagePath"),
        duration_ms: get_i64("durationMs"),
        position_ms: get_i64("positionMs"),
        is_playing: get_bool("isPlaying", false),
        can_next: get_bool("canNext", true),
        can_previous: get_bool("canPrevious", true),
    })
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn is_http_url(url: &str) -> bool {
    let trimmed = url.trim();
    trimmed
        .get(..7)
        .is_some_and(|prefix| prefix.eq_ignore_ascii_case("http://"))
        || trimmed
            .get(..8)
            .is_some_and(|prefix| prefix.eq_ignore_ascii_case("https://"))
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn resolve_cover_key(meta: &SmtcMetadata) -> String {
    let img_path = meta.cover_image_path.trim();
    if !img_path.is_empty() {
        return format!("file:{img_path}");
    }
    let url = meta.cover_url.trim();
    if is_http_url(url) {
        return url.to_string();
    }
    String::new()
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn format_ready_event(available: bool, reason: Option<&str>) -> String {
    match reason.filter(|r| !r.is_empty()) {
        Some(msg) => serde_json::json!({
            "type": "ready",
            "available": available,
            "reason": msg,
        })
        .to_string(),
        None => serde_json::json!({
            "type": "ready",
            "available": available,
        })
        .to_string(),
    }
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn format_command_event(command: &str) -> String {
    format!(r#"{{"type":"command","command":"{command}"}}"#)
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn format_seek_event(position_ms: i64) -> String {
    format!(r#"{{"type":"seek","positionMs":{}}}"#, position_ms.max(0))
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn timespan_ticks_from_ms(ms: i64) -> i64 {
    ms.max(0).saturating_mul(TICKS_PER_MS)
}

#[cfg(any(target_os = "windows", test))]
pub(crate) fn ms_from_timespan_ticks(ticks: i64) -> i64 {
    (ticks / TICKS_PER_MS).max(0)
}

pub fn start() -> bool {
    imp::start()
}

pub fn update_metadata(payload_json: &str) -> bool {
    imp::update_metadata(payload_json)
}

pub fn poll_event(timeout_ms: u64) -> PollEvent {
    imp::poll_event(timeout_ms)
}

pub fn close() {
    imp::close();
}

#[cfg(target_os = "windows")]
mod imp {
    use std::sync::mpsc::{self, RecvTimeoutError};
    use std::sync::{Arc, Mutex, OnceLock};
    use std::thread::{self, JoinHandle};
    use std::time::Duration;

    use windows::core::{HSTRING, Ref};
    use windows::Foundation::{TimeSpan, TypedEventHandler, Uri};
    use windows::Media::Playback::MediaPlayer;
    use windows::Media::{
        MediaPlaybackStatus, MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
        SystemMediaTransportControls, SystemMediaTransportControlsButton,
        SystemMediaTransportControlsButtonPressedEventArgs,
        SystemMediaTransportControlsTimelineProperties,
    };
    use windows::Storage::Streams::{
        DataWriter, InMemoryRandomAccessStream, RandomAccessStreamReference,
    };
    use windows::Win32::System::WinRT::{RoInitialize, RoUninitialize, RO_INIT_MULTITHREADED};

    use super::{
        format_command_event, format_ready_event, format_seek_event, is_http_url,
        ms_from_timespan_ticks, parse_metadata_json, resolve_cover_key, timespan_ticks_from_ms,
        PollEvent, SmtcMetadata, MAX_COVER_BYTES,
    };

    const INIT_TIMEOUT: Duration = Duration::from_secs(5);

    enum WorkerCommand {
        Update(SmtcMetadata),
        Shutdown,
    }

    struct SmtcHandle {
        cmd_tx: mpsc::Sender<WorkerCommand>,
        event_rx: Arc<Mutex<mpsc::Receiver<String>>>,
        worker: Option<JoinHandle<()>>,
    }

    struct RoGuard;

    impl Drop for RoGuard {
        fn drop(&mut self) {
            unsafe {
                RoUninitialize();
            }
        }
    }

    #[derive(Default)]
    struct WorkerDisplayState {
        last_meta_key: Option<(String, String, String, String)>,
        last_cover_key: String,
        current_thumb_stream: Option<InMemoryRandomAccessStream>,
    }

    static CONTROLLER: OnceLock<Mutex<Option<SmtcHandle>>> = OnceLock::new();

    fn controller_lock() -> &'static Mutex<Option<SmtcHandle>> {
        CONTROLLER.get_or_init(|| Mutex::new(None))
    }

    fn map_button(button: SystemMediaTransportControlsButton) -> Option<&'static str> {
        match button {
            SystemMediaTransportControlsButton::Play => Some("PLAY"),
            SystemMediaTransportControlsButton::Pause => Some("PAUSE"),
            SystemMediaTransportControlsButton::Stop => Some("STOP"),
            SystemMediaTransportControlsButton::Next => Some("NEXT"),
            SystemMediaTransportControlsButton::Previous => Some("PREVIOUS"),
            _ => None,
        }
    }

    fn load_local_thumbnail(
        path: &str,
    ) -> Option<(InMemoryRandomAccessStream, RandomAccessStreamReference)> {
        let meta = std::fs::metadata(path).ok()?;
        let len = meta.len();
        if !meta.is_file() || len == 0 || len > MAX_COVER_BYTES as u64 {
            return None;
        }
        let bytes = std::fs::read(path).ok()?;
        if bytes.is_empty() || bytes.len() > MAX_COVER_BYTES {
            return None;
        }
        let mem = InMemoryRandomAccessStream::new().ok()?;
        let writer = match DataWriter::CreateDataWriter(&mem) {
            Ok(w) => w,
            Err(_) => {
                let _ = mem.Close();
                return None;
            }
        };
        if writer.WriteBytes(&bytes).is_err()
            || writer.StoreAsync().and_then(|op| op.get()).is_err()
            || writer.FlushAsync().and_then(|op| op.get()).is_err()
        {
            let _ = writer.Close();
            let _ = mem.Close();
            return None;
        }
        let _ = writer.DetachStream();
        let _ = writer.Close();
        if mem.Seek(0).is_err() {
            let _ = mem.Close();
            return None;
        }
        match RandomAccessStreamReference::CreateFromStream(&mem) {
            Ok(reference) => Some((mem, reference)),
            Err(_) => {
                let _ = mem.Close();
                None
            }
        }
    }

    fn load_uri_thumbnail(url: &str) -> Option<RandomAccessStreamReference> {
        let uri = Uri::CreateUri(&HSTRING::from(url)).ok()?;
        RandomAccessStreamReference::CreateFromUri(&uri).ok()
    }

    fn apply_metadata(
        smtc: &SystemMediaTransportControls,
        meta: &SmtcMetadata,
        state: &mut WorkerDisplayState,
    ) {
        let _ = smtc.SetIsNextEnabled(meta.can_next);
        let _ = smtc.SetIsPreviousEnabled(meta.can_previous);

        let playback_status = if meta.is_playing {
            MediaPlaybackStatus::Playing
        } else if meta.title.is_empty() && meta.track_id.is_empty() {
            MediaPlaybackStatus::Stopped
        } else {
            MediaPlaybackStatus::Paused
        };
        let _ = smtc.SetPlaybackStatus(playback_status);

        let cover_key = resolve_cover_key(meta);
        let meta_key = (
            meta.title.clone(),
            meta.artist.clone(),
            meta.album.clone(),
            cover_key.clone(),
        );

        if state.last_meta_key.as_ref() != Some(&meta_key) {
            if let Ok(updater) = smtc.DisplayUpdater() {
                let _ = updater.SetType(MediaPlaybackType::Music);
                if let Ok(music) = updater.MusicProperties() {
                    let _ = music.SetTitle(&HSTRING::from(&meta.title));
                    let _ = music.SetArtist(&HSTRING::from(&meta.artist));
                    let _ = music.SetAlbumTitle(&HSTRING::from(&meta.album));
                }

                let mut prev_stream = None;
                if cover_key != state.last_cover_key {
                    // Retain the old stream until after Update() so SMTC never reads a closed stream.
                    prev_stream = state.current_thumb_stream.take();
                    let img_path = meta.cover_image_path.trim();
                    let mut thumb_applied = false;

                    if !img_path.is_empty() {
                        if let Some((mem, reference)) = load_local_thumbnail(img_path) {
                            if updater.SetThumbnail(&reference).is_ok() {
                                state.current_thumb_stream = Some(mem);
                                thumb_applied = true;
                            } else {
                                let _ = mem.Close();
                            }
                        }
                    }

                    if !thumb_applied && is_http_url(&meta.cover_url) {
                        if let Some(reference) = load_uri_thumbnail(meta.cover_url.trim()) {
                            thumb_applied = updater.SetThumbnail(&reference).is_ok();
                        }
                    }

                    if !thumb_applied {
                        let _ = updater.SetThumbnail(None);
                    }
                    state.last_cover_key = cover_key;
                }

                let _ = updater.Update();
                if let Some(old) = prev_stream {
                    let _ = old.Close();
                }
            }
            state.last_meta_key = Some(meta_key);
        }

        if meta.duration_ms > 0 {
            if let Ok(tl) = SystemMediaTransportControlsTimelineProperties::new() {
                let zero = TimeSpan { Duration: 0 };
                let end = TimeSpan {
                    Duration: timespan_ticks_from_ms(meta.duration_ms),
                };
                let clamped_pos = meta.position_ms.clamp(0, meta.duration_ms);
                let _ = tl.SetStartTime(zero);
                let _ = tl.SetMinSeekTime(zero);
                let _ = tl.SetEndTime(end);
                let _ = tl.SetMaxSeekTime(end);
                let _ = tl.SetPosition(TimeSpan {
                    Duration: timespan_ticks_from_ms(clamped_pos),
                });
                let _ = smtc.UpdateTimelineProperties(&tl);
            }
        }
    }

    fn run_winrt_session(
        cmd_rx: mpsc::Receiver<WorkerCommand>,
        event_tx: mpsc::Sender<String>,
        init_tx: mpsc::SyncSender<Result<(), String>>,
    ) {
        let player = match MediaPlayer::new() {
            Ok(p) => p,
            Err(e) => {
                let msg = e.to_string();
                let _ = event_tx.send(format_ready_event(false, Some(&msg)));
                let _ = init_tx.send(Err(msg));
                return;
            }
        };

        if let Ok(cmd_mgr) = player.CommandManager() {
            let _ = cmd_mgr.SetIsEnabled(false);
        }

        let smtc = match player.SystemMediaTransportControls() {
            Ok(s) => s,
            Err(e) => {
                let msg = e.to_string();
                let _ = player.Close();
                let _ = event_tx.send(format_ready_event(false, Some(&msg)));
                let _ = init_tx.send(Err(msg));
                return;
            }
        };

        let setup_res = (|| -> windows::core::Result<(i64, i64)> {
            smtc.SetIsEnabled(true)?;
            smtc.SetIsPlayEnabled(true)?;
            smtc.SetIsPauseEnabled(true)?;
            smtc.SetIsStopEnabled(true)?;
            smtc.SetIsNextEnabled(true)?;
            smtc.SetIsPreviousEnabled(true)?;

            let btn_tx = event_tx.clone();
            let btn_handler = TypedEventHandler::<
                SystemMediaTransportControls,
                SystemMediaTransportControlsButtonPressedEventArgs,
            >::new(
                move |_sender: Ref<'_, SystemMediaTransportControls>,
                      args: Ref<'_, SystemMediaTransportControlsButtonPressedEventArgs>| {
                    if let Ok(args_ref) = args.ok() {
                        if let Ok(button) = args_ref.Button() {
                            if let Some(cmd) = map_button(button) {
                                let _ = btn_tx.send(format_command_event(cmd));
                            }
                        }
                    }
                    Ok(())
                },
            );
            let btn_token = smtc.ButtonPressed(&btn_handler)?;

            let seek_tx = event_tx.clone();
            let seek_handler = TypedEventHandler::<
                SystemMediaTransportControls,
                PlaybackPositionChangeRequestedEventArgs,
            >::new(
                move |_sender: Ref<'_, SystemMediaTransportControls>,
                      args: Ref<'_, PlaybackPositionChangeRequestedEventArgs>| {
                    if let Ok(args_ref) = args.ok() {
                        if let Ok(span) = args_ref.RequestedPlaybackPosition() {
                            let ms = ms_from_timespan_ticks(span.Duration);
                            let _ = seek_tx.send(format_seek_event(ms));
                        }
                    }
                    Ok(())
                },
            );
            let seek_token = match smtc.PlaybackPositionChangeRequested(&seek_handler) {
                Ok(token) => token,
                Err(e) => {
                    let _ = smtc.RemoveButtonPressed(btn_token);
                    return Err(e);
                }
            };
            Ok((btn_token, seek_token))
        })();

        let (btn_token, seek_token) = match setup_res {
            Ok(tokens) => tokens,
            Err(e) => {
                let msg = e.to_string();
                let _ = smtc.SetIsEnabled(false);
                let _ = player.Close();
                let _ = event_tx.send(format_ready_event(false, Some(&msg)));
                let _ = init_tx.send(Err(msg));
                return;
            }
        };

        let _ = event_tx.send(format_ready_event(true, None));
        let _ = init_tx.send(Ok(()));

        let mut state = WorkerDisplayState::default();
        while let Ok(cmd) = cmd_rx.recv() {
            let mut latest = match cmd {
                WorkerCommand::Update(meta) => meta,
                WorkerCommand::Shutdown => break,
            };
            let mut should_exit = false;
            while let Ok(next) = cmd_rx.try_recv() {
                match next {
                    WorkerCommand::Update(meta) => latest = meta,
                    WorkerCommand::Shutdown => {
                        should_exit = true;
                        break;
                    }
                }
            }
            if should_exit {
                break;
            }
            apply_metadata(&smtc, &latest, &mut state);
        }

        if let Some(stream) = state.current_thumb_stream.take() {
            let _ = stream.Close();
        }
        let _ = smtc.RemoveButtonPressed(btn_token);
        let _ = smtc.RemovePlaybackPositionChangeRequested(seek_token);
        let _ = smtc.SetIsEnabled(false);
        let _ = player.Pause();
        let _ = player.Close();
    }

    fn worker_main(
        cmd_rx: mpsc::Receiver<WorkerCommand>,
        event_tx: mpsc::Sender<String>,
        init_tx: mpsc::SyncSender<Result<(), String>>,
    ) {
        let init_res = unsafe { RoInitialize(RO_INIT_MULTITHREADED) };
        let _ro_guard = match init_res {
            Ok(()) => RoGuard,
            Err(e) => {
                let msg = e.to_string();
                let _ = event_tx.send(format_ready_event(false, Some(&msg)));
                let _ = init_tx.send(Err(msg));
                return;
            }
        };
        // Inner call ensures all WinRT COM objects drop before RoGuard calls RoUninitialize.
        run_winrt_session(cmd_rx, event_tx, init_tx);
    }

    pub fn start() -> bool {
        close();

        let (cmd_tx, cmd_rx) = mpsc::channel();
        let (event_tx, event_rx) = mpsc::channel();
        let (init_tx, init_rx) = mpsc::sync_channel(1);

        let Ok(worker) = thread::Builder::new()
            .name("revera-smtc-winrt".into())
            .spawn(move || worker_main(cmd_rx, event_tx, init_tx))
        else {
            return false;
        };

        match init_rx.recv_timeout(INIT_TIMEOUT) {
            Ok(Ok(())) => {
                let handle = SmtcHandle {
                    cmd_tx,
                    event_rx: Arc::new(Mutex::new(event_rx)),
                    worker: Some(worker),
                };
                if let Ok(mut guard) = controller_lock().lock() {
                    *guard = Some(handle);
                    return true;
                }
                let _ = handle.cmd_tx.send(WorkerCommand::Shutdown);
                if let Some(join) = handle.worker {
                    let _ = join.join();
                }
                false
            }
            _ => {
                let _ = cmd_tx.send(WorkerCommand::Shutdown);
                drop(cmd_tx);
                let _ = worker.join();
                false
            }
        }
    }

    pub fn update_metadata(payload_json: &str) -> bool {
        let Some(meta) = parse_metadata_json(payload_json) else {
            return false;
        };
        let Ok(guard) = controller_lock().lock() else {
            return false;
        };
        let Some(handle) = guard.as_ref() else {
            return false;
        };
        handle.cmd_tx.send(WorkerCommand::Update(meta)).is_ok()
    }

    pub fn poll_event(timeout_ms: u64) -> PollEvent {
        let rx_arc = {
            let Ok(guard) = controller_lock().lock() else {
                return PollEvent::Closed;
            };
            let Some(handle) = guard.as_ref() else {
                return PollEvent::Closed;
            };
            Arc::clone(&handle.event_rx)
        };

        let Ok(rx) = rx_arc.lock() else {
            return PollEvent::Closed;
        };
        match rx.recv_timeout(Duration::from_millis(timeout_ms)) {
            Ok(event) => PollEvent::Event(event),
            Err(RecvTimeoutError::Timeout) => PollEvent::Timeout,
            Err(RecvTimeoutError::Disconnected) => PollEvent::Closed,
        }
    }

    pub fn close() {
        let taken = controller_lock()
            .lock()
            .ok()
            .and_then(|mut guard| guard.take());
        if let Some(mut handle) = taken {
            let _ = handle.cmd_tx.send(WorkerCommand::Shutdown);
            drop(handle.cmd_tx);
            if let Some(worker) = handle.worker.take() {
                let _ = worker.join();
            }
        }
    }
}

#[cfg(not(target_os = "windows"))]
mod imp {
    use super::PollEvent;

    pub fn start() -> bool {
        false
    }

    pub fn update_metadata(_payload_json: &str) -> bool {
        false
    }

    pub fn poll_event(_timeout_ms: u64) -> PollEvent {
        PollEvent::Timeout
    }

    pub fn close() {}
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_valid_metadata_json_and_clamps_negative_times() {
        let raw = r#"{
            "trackId": "spotify:track:1",
            "title": "Starlight",
            "artist": "Muse",
            "album": "Black Holes",
            "coverUrl": "https://i.scdn.co/image/abc",
            "coverImagePath": "C:\\cache\\cover.jpg",
            "durationMs": 240000,
            "positionMs": -50,
            "isPlaying": true,
            "canNext": true,
            "canPrevious": false
        }"#;
        let parsed = parse_metadata_json(raw).expect("valid JSON");
        assert_eq!(parsed.track_id, "spotify:track:1");
        assert_eq!(parsed.title, "Starlight");
        assert_eq!(parsed.artist, "Muse");
        assert_eq!(parsed.album, "Black Holes");
        assert_eq!(parsed.cover_url, "https://i.scdn.co/image/abc");
        assert_eq!(parsed.cover_image_path, "C:\\cache\\cover.jpg");
        assert_eq!(parsed.duration_ms, 240_000);
        assert_eq!(parsed.position_ms, 0);
        assert!(parsed.is_playing);
        assert!(parsed.can_next);
        assert!(!parsed.can_previous);
        assert_eq!(resolve_cover_key(&parsed), "file:C:\\cache\\cover.jpg");
    }

    #[test]
    fn rejects_invalid_or_non_object_metadata_json() {
        assert!(parse_metadata_json("not json").is_none());
        assert!(parse_metadata_json("[]").is_none());
        assert!(parse_metadata_json("null").is_none());
    }

    #[test]
    fn resolves_cover_key_priority_and_formats_events() {
        let url_only = parse_metadata_json(
            r#"{"title":"A","coverUrl":"https://cdn.example/c.jpg","coverImagePath":""}"#,
        )
        .expect("json");
        assert_eq!(resolve_cover_key(&url_only), "https://cdn.example/c.jpg");

        let invalid_url =
            parse_metadata_json(r#"{"title":"A","coverUrl":"spotify:image:123"}"#).expect("json");
        assert_eq!(resolve_cover_key(&invalid_url), "");

        assert_eq!(
            format_ready_event(true, None),
            r#"{"available":true,"type":"ready"}"#
        );
        let err_json = format_ready_event(false, Some("winrt \"failed\"\\boom"));
        let v: serde_json::Value = serde_json::from_str(&err_json).expect("valid ready json");
        assert_eq!(v["type"], "ready");
        assert_eq!(v["available"], false);
        assert_eq!(v["reason"], "winrt \"failed\"\\boom");

        assert_eq!(
            format_command_event("NEXT"),
            r#"{"type":"command","command":"NEXT"}"#
        );
        assert_eq!(
            format_seek_event(42_000),
            r#"{"type":"seek","positionMs":42000}"#
        );
        assert_eq!(format_seek_event(-100), r#"{"type":"seek","positionMs":0}"#);
        assert_eq!(timespan_ticks_from_ms(1_500), 15_000_000);
        assert_eq!(ms_from_timespan_ticks(420_000_000), 42_000);
        assert_eq!(ms_from_timespan_ticks(-50_000), 0);
    }

    #[cfg(target_os = "windows")]
    #[test]
    fn native_winrt_smtc_lifecycle_start_update_poll_close() {
        assert!(start(), "WinRT SMTC should initialize on Windows 10/11");
        let ready = poll_event(2_000);
        match ready {
            PollEvent::Event(line) => {
                let v: serde_json::Value = serde_json::from_str(&line).expect("ready JSON");
                assert_eq!(v["type"], "ready");
                assert_eq!(v["available"], true);
            }
            other => panic!("Expected ready event, got {other:?}"),
        }

        // Minimal 1x1 PNG so the InMemoryRandomAccessStream + DataWriter thumbnail path runs end-to-end.
        let png_bytes: &[u8] = &[
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48,
            0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x02, 0x00, 0x00,
            0x00, 0x90, 0x77, 0x53, 0xDE, 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41, 0x54, 0x08,
            0xD7, 0x63, 0xF8, 0xCF, 0xC0, 0x00, 0x00, 0x03, 0x01, 0x01, 0x00, 0x18, 0xDD, 0x8D,
            0xB0, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
        ];
        let cover_path = std::env::temp_dir().join(format!(
            "revera-smtc-test-{}.png",
            std::process::id()
        ));
        std::fs::write(&cover_path, png_bytes).expect("write temp cover png");

        let payload_with_cover = serde_json::json!({
            "trackId": "test-track-1",
            "title": "Test Song",
            "artist": "Test Artist",
            "album": "Test Album",
            "coverImagePath": cover_path.to_string_lossy(),
            "durationMs": 180_000,
            "positionMs": 15_000,
            "isPlaying": true,
            "canNext": true,
            "canPrevious": true
        })
        .to_string();
        assert!(update_metadata(&payload_with_cover));
        assert_eq!(poll_event(50), PollEvent::Timeout);
        assert!(update_metadata(&payload_with_cover));
        assert_eq!(poll_event(30), PollEvent::Timeout);

        let payload_cleared = serde_json::json!({
            "trackId": "",
            "title": "",
            "artist": "",
            "album": "",
            "durationMs": 0,
            "positionMs": 0,
            "isPlaying": false,
            "canNext": false,
            "canPrevious": false
        })
        .to_string();
        assert!(update_metadata(&payload_cleared));
        assert_eq!(poll_event(30), PollEvent::Timeout);

        close();
        let _ = std::fs::remove_file(&cover_path);
        assert_eq!(poll_event(50), PollEvent::Closed);
        assert!(!update_metadata(&payload_cleared));
    }
}
