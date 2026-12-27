// SPDX-License-Identifier: GPL-3.0-only
//! Shared Tokio runtime, session manager state, and JSON status/error bridge for Librespot.

use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};

use librespot_core::session::Session;

#[derive(Default)]
pub(super) struct LibrespotManager {
    pub(super) session: Option<Session>,
    pub(super) cache_dir: Option<PathBuf>,
    pub(super) username: String,
    pub(super) premium: bool,
    pub(super) last_error: String,
}

static RUNTIME: OnceLock<Result<tokio::runtime::Runtime, String>> = OnceLock::new();
static MANAGER: OnceLock<Mutex<LibrespotManager>> = OnceLock::new();

pub(super) fn runtime() -> Result<&'static tokio::runtime::Runtime, String> {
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

pub(super) fn manager() -> &'static Mutex<LibrespotManager> {
    MANAGER.get_or_init(|| Mutex::new(LibrespotManager::default()))
}

pub(super) fn set_last_error(msg: impl Into<String>) {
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

pub(super) fn has_saved_credentials(cache_dir: &Path) -> bool {
    cache_dir.join("creds").join("credentials.json").is_file()
}

pub(super) fn format_status_json(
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

pub(super) fn record_error_status(has_saved: bool, err: String) -> String {
    set_last_error(err.clone());
    format_status_json(false, false, "", has_saved, &err)
}

pub fn format_panic_status(cache_dir_str: &str, panic_msg: &str) -> String {
    let err = format!("librespot native panic: {panic_msg}");
    let has_saved = if cache_dir_str.trim().is_empty() {
        false
    } else {
        has_saved_credentials(Path::new(cache_dir_str))
    };
    record_error_status(has_saved, err)
}
