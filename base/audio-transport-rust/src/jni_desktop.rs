// SPDX-License-Identifier: GPL-3.0-only
//! Desktop-only JNI entry points (Symphonia decoder, Librespot bridge, native window chrome, Windows SMTC).

use jni::objects::{JByteArray, JClass, JFloatArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jlongArray, jstring, JNI_FALSE};
use jni::JNIEnv;

use crate::jni_helpers::{
    bool_to_jboolean, catch_jni, extract_panic_message, read_required_string, read_string_or_empty,
    to_jlong_array, to_jstring,
};
use crate::{desktop_decoder, desktop_librespot, desktop_smtc, desktop_window};

fn run_librespot_status(env: &JNIEnv, cache_dir: &str, op: impl FnOnce() -> String) -> jstring {
    let out = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(op)) {
        Ok(json) => json,
        Err(payload) => {
            let msg = extract_panic_message(payload);
            desktop_librespot::format_panic_status(cache_dir, &msg)
        }
    };
    to_jstring(env, out)
}

fn valid_pid(pid: jlong) -> Option<u32> {
    u32::try_from(pid).ok().filter(|&p| p > 0)
}

// ── NativeDesktopDecoder ──

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_openFileNative(
    mut env: JNIEnv,
    _this: JObject,
    path: JString,
) -> jlong {
    catch_jni(-1, || {
        let Some(path_owned) = read_required_string(&mut env, &path) else {
            return -1;
        };
        desktop_decoder::open_file(&path_owned).unwrap_or(-1)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_openBytesNative(
    mut env: JNIEnv,
    _this: JObject,
    data: JByteArray,
    hint_ext: JString,
) -> jlong {
    catch_jni(-1, || {
        if data.is_null() {
            return -1;
        }
        let Ok(bytes) = env.convert_byte_array(&data) else {
            return -1;
        };
        let hint_owned = read_required_string(&mut env, &hint_ext);
        desktop_decoder::open_bytes(bytes, hint_owned.as_deref()).unwrap_or(-1)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_probeInfoNative(
    env: JNIEnv,
    _this: JObject,
    handle: jlong,
) -> jlongArray {
    catch_jni(std::ptr::null_mut(), || {
        let Ok(info) = desktop_decoder::probe_info(handle) else {
            return std::ptr::null_mut();
        };
        to_jlong_array(&env, &info)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_probeCodecNative(
    env: JNIEnv,
    _this: JObject,
    handle: jlong,
) -> jstring {
    catch_jni(std::ptr::null_mut(), || {
        let Ok(codec) = desktop_decoder::probe_codec(handle) else {
            return std::ptr::null_mut();
        };
        to_jstring(&env, codec)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_readInterleavedFloatNative(
    env: JNIEnv,
    _this: JObject,
    handle: jlong,
    out_samples: JFloatArray,
    max_frames: jint,
) -> jint {
    catch_jni(-1, || {
        if out_samples.is_null() || max_frames <= 0 {
            return 0;
        }
        let Ok(raw_len) = env.get_array_length(&out_samples) else {
            return -1;
        };
        if raw_len <= 0 {
            return 0;
        }
        match desktop_decoder::read_interleaved_with(
            handle,
            raw_len as usize,
            max_frames as usize,
            |samples| {
                if !samples.is_empty() {
                    env.set_float_array_region(&out_samples, 0, samples)
                        .map_err(|e| e.to_string())?;
                }
                Ok(())
            },
        ) {
            Ok(frames_read) => frames_read as jint,
            Err(_) => -1,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_seekMsNative(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
    position_ms: jlong,
) -> jboolean {
    catch_jni(JNI_FALSE, || {
        bool_to_jboolean(desktop_decoder::seek_ms(handle, position_ms).is_ok())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_closeNative(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) {
    catch_jni((), || {
        desktop_decoder::close(handle);
    });
}

// ── DesktopLibrespotNative ──

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_connectCachedNative(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
) -> jstring {
    let dir = read_string_or_empty(&mut env, &cache_dir);
    run_librespot_status(&env, &dir, || desktop_librespot::connect_cached(&dir))
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_connectAccessTokenNative(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
    access_token: JString,
) -> jstring {
    let dir = read_string_or_empty(&mut env, &cache_dir);
    let token = read_string_or_empty(&mut env, &access_token);
    run_librespot_status(&env, &dir, || {
        desktop_librespot::connect_access_token(&dir, &token)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_statusNative(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
) -> jstring {
    let dir = read_string_or_empty(&mut env, &cache_dir);
    run_librespot_status(&env, &dir, || desktop_librespot::status(&dir))
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_disconnectNative(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
    clear_saved: jboolean,
) {
    catch_jni((), || {
        let dir = read_string_or_empty(&mut env, &cache_dir);
        desktop_librespot::disconnect(&dir, clear_saved != JNI_FALSE);
    });
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_openTrackNative(
    mut env: JNIEnv,
    _class: JClass,
    track_uri: JString,
    preferred_bitrate_kbps: jint,
) -> jlong {
    catch_jni(-1, || {
        let Some(uri_owned) = read_required_string(&mut env, &track_uri) else {
            return -1;
        };
        desktop_librespot::open_track(&uri_owned, preferred_bitrate_kbps).unwrap_or(-1)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_lastErrorNative(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_jni(std::ptr::null_mut(), || {
        to_jstring(&env, desktop_librespot::last_error())
    })
}

// ── NativeDesktopWindow ──

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_applyWindowChromeNative(
    _env: JNIEnv,
    _class: JClass,
    caption_bgr: jint,
    border_bgr: jint,
    text_bgr: jint,
    dark_mode: jboolean,
) -> jboolean {
    catch_jni(JNI_FALSE, || {
        bool_to_jboolean(desktop_window::apply_process_dark_titlebar(
            caption_bgr as u32,
            border_bgr as u32,
            text_bgr as u32,
            dark_mode != JNI_FALSE,
        ))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_setProcessWindowsVisibleNative(
    _env: JNIEnv,
    _class: JClass,
    pid: jlong,
    visible: jboolean,
) -> jboolean {
    catch_jni(JNI_FALSE, || {
        let Some(target_pid) = valid_pid(pid) else {
            return JNI_FALSE;
        };
        bool_to_jboolean(desktop_window::set_process_windows_visible(
            target_pid,
            visible != JNI_FALSE,
        ))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_bindChildProcessToParentNative(
    _env: JNIEnv,
    _class: JClass,
    pid: jlong,
) -> jboolean {
    catch_jni(JNI_FALSE, || {
        let Some(child_pid) = valid_pid(pid) else {
            return JNI_FALSE;
        };
        bool_to_jboolean(desktop_window::bind_child_process_to_parent(child_pid))
    })
}

// ── NativeWindowsSmtc ──

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeWindowsSmtc_startNative(
    _env: JNIEnv,
    _this: JObject,
) -> jboolean {
    catch_jni(JNI_FALSE, || bool_to_jboolean(desktop_smtc::start()))
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeWindowsSmtc_updateMetadataNative(
    mut env: JNIEnv,
    _this: JObject,
    payload_json: JString,
) -> jboolean {
    catch_jni(JNI_FALSE, || {
        let Some(raw) = read_required_string(&mut env, &payload_json) else {
            return JNI_FALSE;
        };
        bool_to_jboolean(desktop_smtc::update_metadata(&raw))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeWindowsSmtc_pollEventNative(
    env: JNIEnv,
    _this: JObject,
    timeout_ms: jlong,
) -> jstring {
    catch_jni(std::ptr::null_mut(), || {
        let clamped_timeout = u64::try_from(timeout_ms).unwrap_or(0);
        match desktop_smtc::poll_event(clamped_timeout) {
            desktop_smtc::PollEvent::Event(json) => to_jstring(&env, json),
            desktop_smtc::PollEvent::Timeout => std::ptr::null_mut(),
            desktop_smtc::PollEvent::Closed => {
                to_jstring(&env, desktop_smtc::CLOSED_EVENT_SENTINEL)
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_revera_desktop_os_NativeWindowsSmtc_closeNative(
    _env: JNIEnv,
    _this: JObject,
) {
    catch_jni((), || {
        desktop_smtc::close();
    });
}
