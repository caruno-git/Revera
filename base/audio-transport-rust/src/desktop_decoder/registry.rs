// SPDX-License-Identifier: GPL-3.0-only
//! Global decoder session handle registry.

use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use super::session::DecoderSession;

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
static SESSIONS: OnceLock<Mutex<HashMap<i64, Arc<Mutex<DecoderSession>>>>> = OnceLock::new();

fn sessions() -> &'static Mutex<HashMap<i64, Arc<Mutex<DecoderSession>>>> {
    SESSIONS.get_or_init(|| Mutex::new(HashMap::new()))
}

pub(super) fn insert_session(session: DecoderSession) -> Result<i64, String> {
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    let mut map = sessions()
        .lock()
        .map_err(|_| "decoder registry lock poisoned".to_string())?;
    map.insert(handle, Arc::new(Mutex::new(session)));
    Ok(handle)
}

pub(super) fn get_session(handle: i64) -> Result<Arc<Mutex<DecoderSession>>, String> {
    if handle <= 0 {
        return Err("invalid decoder handle".to_string());
    }
    let map = sessions()
        .lock()
        .map_err(|_| "decoder registry lock poisoned".to_string())?;
    map.get(&handle)
        .cloned()
        .ok_or_else(|| "decoder handle not found".to_string())
}

pub(super) fn with_session<F, R>(handle: i64, f: F) -> Result<R, String>
where
    F: FnOnce(&DecoderSession) -> Result<R, String>,
{
    let arc = get_session(handle)?;
    let session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    f(&session)
}

pub(super) fn with_session_mut<F, R>(handle: i64, f: F) -> Result<R, String>
where
    F: FnOnce(&mut DecoderSession) -> Result<R, String>,
{
    let arc = get_session(handle)?;
    let mut session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    f(&mut session)
}

pub(super) fn remove_session(handle: i64) {
    if handle <= 0 {
        return;
    }
    if let Ok(mut map) = sessions().lock() {
        map.remove(&handle);
    }
}
