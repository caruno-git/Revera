// SPDX-License-Identifier: GPL-3.0-only
//! Librespot session authentication, cache initialization, proxy detection, and lifecycle management.

use std::path::{Path, PathBuf};
use std::time::Duration;

use librespot_core::{
    authentication::Credentials,
    cache::Cache,
    config::SessionConfig,
    session::Session,
};

use super::status::{
    format_status_json, has_saved_credentials, manager, record_error_status, runtime,
};

const AUDIO_CACHE_LIMIT_BYTES: u64 = 512 * 1024 * 1024;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(20);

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
        Err(e) => return record_error_status(has_saved_credentials(cache_dir), e),
    };
    let cache = match build_cache(cache_dir) {
        Ok(c) => c,
        Err(e) => return record_error_status(has_saved_credentials(cache_dir), e),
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
        Err(err) => record_error_status(has_saved_credentials(cache_dir), err),
    }
}

pub(super) fn active_session() -> Result<(Session, bool), String> {
    let guard = manager()
        .lock()
        .map_err(|_| "librespot manager lock poisoned".to_string())?;
    let Some(ref s) = guard.session else {
        return Err("NOT_CONNECTED".to_string());
    };
    if s.is_invalid() {
        return Err("SESSION_CLOSED".to_string());
    }
    Ok((s.clone(), guard.premium))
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
        Err(e) => return record_error_status(false, e),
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
        return record_error_status(
            has_saved_credentials(&cache_dir),
            "Empty Spotify access token".to_string(),
        );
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
        guard.cache_dir = None;
        guard.username.clear();
        guard.premium = false;
        guard.last_error.clear();
    }
    if clear_saved && !cache_dir_str.trim().is_empty() {
        let creds_file = Path::new(cache_dir_str).join("creds").join("credentials.json");
        let _ = std::fs::remove_file(creds_file);
    }
}
