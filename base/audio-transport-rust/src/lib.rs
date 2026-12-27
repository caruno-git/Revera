pub mod dash_flac;
#[cfg(not(target_os = "android"))]
pub mod desktop_decoder;
#[cfg(not(target_os = "android"))]
pub mod desktop_librespot;
#[cfg(not(target_os = "android"))]
pub mod desktop_window;
pub mod dsp;
pub mod safe_net;

use jni::objects::{JByteArray, JClass, JFloatArray, JString};
use jni::sys::{jbyteArray, jdouble, jdoubleArray, jfloatArray, jint};
use jni::JNIEnv;
use reqwest::blocking::Client;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, RANGE};
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::sync::OnceLock;
use std::time::Duration;

const MAX_RANGE_BYTES: usize = 8 * 1024 * 1024;
const MAX_FULL_RESPONSE_BYTES: u64 = 16 * 1024 * 1024;

fn response_bytes(status: u16, mut bytes: Vec<u8>, start: u64, end: u64) -> Result<Vec<u8>, String> {
    let count = end.checked_sub(start).and_then(|n| n.checked_add(1))
        .and_then(|n| usize::try_from(n).ok()).ok_or("invalid audio range")?;
    match status {
        206 if bytes.len() == count => Ok(bytes),
        206 => Err(format!("short CDN range: expected {count}, received {}", bytes.len())),
        200 => {
            let from = usize::try_from(start).map_err(|_| "range overflow")?;
            let to = from.checked_add(count).ok_or("range overflow")?;
            if to > bytes.len() {
                return Err("truncated full CDN response".into());
            }
            if from > 0 {
                bytes.copy_within(from..to, 0);
            }
            bytes.truncate(count);
            Ok(bytes)
        }
        _ => Err(format!("CDN HTTP {status}")),
    }
}

static CLIENT: OnceLock<Result<Client, String>> = OnceLock::new();

fn fetch(url: &str, headers: &str, start: u64, end: u64) -> Result<Vec<u8>, String> {
    let count = end.checked_sub(start).and_then(|n| n.checked_add(1))
        .and_then(|n| usize::try_from(n).ok()).ok_or("invalid audio range")?;
    if count > MAX_RANGE_BYTES {
        return Err("audio range too large".into());
    }
    let client = CLIENT.get_or_init(|| Client::builder()
        .connect_timeout(Duration::from_millis(2500))
        .timeout(Duration::from_millis(3800))
        .pool_idle_timeout(Duration::from_secs(15))
        .tcp_nodelay(true)
        .redirect(reqwest::redirect::Policy::custom(|attempt| {
            if attempt.url().scheme() != "https" {
                attempt.error("audio CDN redirect must use HTTPS")
            } else if attempt.previous().len() >= 10 {
                attempt.error("too many audio CDN redirects")
            } else {
                attempt.follow()
            }
        }))
        .build().map_err(|e| e.to_string())).as_ref().map_err(Clone::clone)?;
    let parsed = reqwest::Url::parse(url).map_err(|e| e.to_string())?;
    if parsed.scheme() != "https" { return Err("audio CDN must use HTTPS".into()); }
    let trimmed_headers = headers.trim();
    let mut h = if trimmed_headers == "{}" {
        HeaderMap::with_capacity(1)
    } else {
        let fields: BTreeMap<String, String> = serde_json::from_str(trimmed_headers).map_err(|e| e.to_string())?;
        let mut map = HeaderMap::with_capacity(fields.len() + 1);
        for (name, value) in fields {
            map.insert(
                HeaderName::from_bytes(name.as_bytes()).map_err(|e| e.to_string())?,
                HeaderValue::from_str(&value).map_err(|e| e.to_string())?,
            );
        }
        map
    };
    let mut range_buf = [0u8; 64];
    let range_len = {
        let mut cursor = &mut range_buf[..];
        write!(cursor, "bytes={start}-{end}").map_err(|e| e.to_string())?;
        64 - cursor.len()
    };
    h.insert(RANGE, HeaderValue::from_bytes(&range_buf[..range_len]).map_err(|e| e.to_string())?);
    let response = client.get(parsed).headers(h).send().map_err(|e| format!("CDN transport: {}", e.without_url()))?;
    let status = response.status().as_u16();
    let max_read = match status {
        206 => (count as u64).checked_add(1).ok_or("range overflow")?,
        200 => {
            let needed = end.checked_add(1).ok_or("range overflow")?;
            if needed > MAX_FULL_RESPONSE_BYTES {
                return Err("full CDN response exceeds limit".into());
            }
            needed
        }
        _ => return Err(format!("CDN HTTP {status}")),
    };
    // Reserve +1 on 206 so read_to_end's final EOF check does not reallocate and double the buffer.
    let cap = if status == 206 { count.saturating_add(1) } else { (max_read as usize).min(262_144) };
    let mut bytes = Vec::with_capacity(cap);
    response.take(max_read).read_to_end(&mut bytes).map_err(|e| e.to_string())?;
    response_bytes(status, bytes, start, end)
}

#[no_mangle]
pub extern "system" fn Java_app_myspoti_engine_android_RustAudioTransport_fetchNative(
    mut env: JNIEnv, _class: JClass, url: JString, headers: JString, start: i64, end: i64,
) -> jbyteArray {
    let result = (|| -> Result<_, String> {
        if start < 0 || end < start { return Err("invalid audio range".into()); }
        let url: String = env.get_string(&url).map_err(|e| e.to_string())?.into();
        let headers: String = env.get_string(&headers).map_err(|e| e.to_string())?.into();
        fetch(&url, &headers, start as u64, end as u64)
    })();
    match result {
        Ok(bytes) => match env.byte_array_from_slice(&bytes) {
            Ok(array) => array.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Err(error) => {
            let _ = env.throw_new("java/io/IOException", error);
            std::ptr::null_mut()
        }
    }
}

fn read_f32_array(env: &JNIEnv, arr: &JFloatArray, max_len: Option<usize>) -> Option<Vec<f32>> {
    let raw_len = env.get_array_length(arr).ok()?;
    if raw_len < 0 {
        return None;
    }
    let len = match max_len {
        Some(limit) => (raw_len as usize).min(limit),
        None => raw_len as usize,
    };
    let mut buf = vec![0.0f32; len];
    if len > 0 {
        env.get_float_array_region(arr, 0, &mut buf).ok()?;
    }
    Some(buf)
}

fn to_jbyte_array(env: &JNIEnv, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(array) => array.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_video_AudioAlign_featuresNative(
    env: JNIEnv,
    _class: JClass,
    samples: JFloatArray,
) -> jdoubleArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Some(pcm) = read_f32_array(&env, &samples, None) else {
            return std::ptr::null_mut();
        };
        let flat = dsp::audio_align_features(&pcm);
        let Ok(out) = env.new_double_array(flat.len() as i32) else {
            return std::ptr::null_mut();
        };
        if !flat.is_empty() && env.set_double_array_region(&out, 0, &flat).is_err() {
            return std::ptr::null_mut();
        }
        out.into_raw()
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_myspoti_automix_RustDsp_onsetFeaturesNative(
    env: JNIEnv,
    _class: JClass,
    mid: JFloatArray,
    length: jint,
    bass_low_hz: jdouble,
    bass_high_hz: jdouble,
) -> jfloatArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let limit = length.max(0) as usize;
        let Some(pcm) = read_f32_array(&env, &mid, Some(limit)) else {
            return std::ptr::null_mut();
        };
        let packed = dsp::automix_onset_features(&pcm, pcm.len(), bass_low_hz, bass_high_hz);
        let Ok(out) = env.new_float_array(packed.len() as i32) else {
            return std::ptr::null_mut();
        };
        if !packed.is_empty() && env.set_float_array_region(&out, 0, &packed).is_err() {
            return std::ptr::null_mut();
        }
        out.into_raw()
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_data_offline_DashFlacRemux_extractStreamInfoNative(
    env: JNIEnv,
    _class: JClass,
    init: JByteArray,
) -> jbyteArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Ok(bytes) = env.convert_byte_array(init) else {
            return std::ptr::null_mut();
        };
        match dash_flac::extract_stream_info_slice(&bytes) {
            Some(info) => to_jbyte_array(&env, info),
            None => std::ptr::null_mut(),
        }
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_data_offline_DashFlacRemux_extractMdatNative(
    env: JNIEnv,
    _class: JClass,
    seg: JByteArray,
) -> jbyteArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Ok(bytes) = env.convert_byte_array(seg) else {
            return std::ptr::null_mut();
        };
        let payload = dash_flac::extract_mdat_payloads_cow(&bytes);
        to_jbyte_array(&env, &payload)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_myspoti_extensions_SafeNet_isPrivateAddressNative(
    env: JNIEnv,
    _class: JClass,
    addr: JByteArray,
) -> jint {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Ok(raw_len) = env.get_array_length(&addr) else {
            return -1;
        };
        if raw_len != 4 && raw_len != 16 {
            return -1;
        }
        let len = raw_len as usize;
        let mut raw = [0i8; 16];
        if env.get_byte_array_region(&addr, 0, &mut raw[..len]).is_err() {
            return -1;
        }
        let mut bytes = [0u8; 16];
        for i in 0..len {
            bytes[i] = raw[i] as u8;
        }
        match safe_net::is_private_address(&bytes[..len]) {
            Some(true) => 1,
            Some(false) => 0,
            None => -1,
        }
    }))
    .unwrap_or(-1)
}

#[cfg(not(target_os = "android"))]
mod desktop_jni {
    use super::desktop_decoder;
    use super::desktop_librespot;
    use super::desktop_window;
    use jni::objects::{JByteArray, JClass, JFloatArray, JObject, JString};
    use jni::sys::{jboolean, jint, jlong, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
    use jni::JNIEnv;

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_openFileNative(
        mut env: JNIEnv,
        _this: JObject,
        path: JString,
    ) -> jlong {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if path.is_null() {
                return -1;
            }
            let Ok(path_str) = env.get_string(&path) else {
                return -1;
            };
            let path_owned: String = path_str.into();
            desktop_decoder::open_file(&path_owned).unwrap_or(-1)
        }))
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_openBytesNative(
        mut env: JNIEnv,
        _this: JObject,
        data: JByteArray,
        hint_ext: JString,
    ) -> jlong {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if data.is_null() {
                return -1;
            }
            let Ok(bytes) = env.convert_byte_array(&data) else {
                return -1;
            };
            let hint_owned: Option<String> = if hint_ext.is_null() {
                None
            } else {
                env.get_string(&hint_ext).ok().map(Into::into)
            };
            desktop_decoder::open_bytes(bytes, hint_owned.as_deref()).unwrap_or(-1)
        }))
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_probeInfoNative(
        env: JNIEnv,
        _this: JObject,
        handle: jlong,
    ) -> jlongArray {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let Ok(info) = desktop_decoder::probe_info(handle) else {
                return std::ptr::null_mut();
            };
            let Ok(out) = env.new_long_array(info.len() as i32) else {
                return std::ptr::null_mut();
            };
            if env.set_long_array_region(&out, 0, &info).is_err() {
                return std::ptr::null_mut();
            }
            out.into_raw()
        }))
        .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_probeCodecNative(
        env: JNIEnv,
        _this: JObject,
        handle: jlong,
    ) -> jstring {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let Ok(codec) = desktop_decoder::probe_codec(handle) else {
                return std::ptr::null_mut();
            };
            match env.new_string(codec) {
                Ok(s) => s.into_raw(),
                Err(_) => std::ptr::null_mut(),
            }
        }))
        .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_readInterleavedFloatNative(
        env: JNIEnv,
        _this: JObject,
        handle: jlong,
        out_samples: JFloatArray,
        max_frames: jint,
    ) -> jint {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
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
        }))
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_seekMsNative(
        _env: JNIEnv,
        _this: JObject,
        handle: jlong,
        position_ms: jlong,
    ) -> jboolean {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if desktop_decoder::seek_ms(handle, position_ms).is_ok() {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }))
        .unwrap_or(JNI_FALSE)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_NativeDesktopDecoder_closeNative(
        _env: JNIEnv,
        _this: JObject,
        handle: jlong,
    ) {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            desktop_decoder::close(handle);
        }));
    }

    fn extract_panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
        if let Some(s) = payload.downcast_ref::<&str>() {
            (*s).to_string()
        } else if let Some(s) = payload.downcast_ref::<String>() {
            s.clone()
        } else {
            "unexpected native panic".to_string()
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_connectCachedNative(
        mut env: JNIEnv,
        _class: JClass,
        cache_dir: JString,
    ) -> jstring {
        let dir: String = if cache_dir.is_null() {
            String::new()
        } else {
            env.get_string(&cache_dir).map(Into::into).unwrap_or_default()
        };
        let out = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            desktop_librespot::connect_cached(&dir)
        })) {
            Ok(json) => json,
            Err(payload) => {
                let msg = extract_panic_message(payload);
                desktop_librespot::format_panic_status(&dir, &msg)
            }
        };
        env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_connectAccessTokenNative(
        mut env: JNIEnv,
        _class: JClass,
        cache_dir: JString,
        access_token: JString,
    ) -> jstring {
        let dir: String = if cache_dir.is_null() {
            String::new()
        } else {
            env.get_string(&cache_dir).map(Into::into).unwrap_or_default()
        };
        let token: String = if access_token.is_null() {
            String::new()
        } else {
            env.get_string(&access_token).map(Into::into).unwrap_or_default()
        };
        let out = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            desktop_librespot::connect_access_token(&dir, &token)
        })) {
            Ok(json) => json,
            Err(payload) => {
                let msg = extract_panic_message(payload);
                desktop_librespot::format_panic_status(&dir, &msg)
            }
        };
        env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_statusNative(
        mut env: JNIEnv,
        _class: JClass,
        cache_dir: JString,
    ) -> jstring {
        let dir: String = if cache_dir.is_null() {
            String::new()
        } else {
            env.get_string(&cache_dir).map(Into::into).unwrap_or_default()
        };
        let out = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            desktop_librespot::status(&dir)
        })) {
            Ok(json) => json,
            Err(payload) => {
                let msg = extract_panic_message(payload);
                desktop_librespot::format_panic_status(&dir, &msg)
            }
        };
        env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_disconnectNative(
        mut env: JNIEnv,
        _class: JClass,
        cache_dir: JString,
        clear_saved: jboolean,
    ) {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let dir: String = if cache_dir.is_null() {
                String::new()
            } else {
                env.get_string(&cache_dir).map(Into::into).unwrap_or_default()
            };
            desktop_librespot::disconnect(&dir, clear_saved != JNI_FALSE);
        }));
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_openTrackNative(
        mut env: JNIEnv,
        _class: JClass,
        track_uri: JString,
        preferred_bitrate_kbps: jint,
    ) -> jlong {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if track_uri.is_null() {
                return -1;
            }
            let Ok(uri_str) = env.get_string(&track_uri) else {
                return -1;
            };
            let uri_owned: String = uri_str.into();
            desktop_librespot::open_track(&uri_owned, preferred_bitrate_kbps).unwrap_or(-1)
        }))
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_audio_DesktopLibrespotNative_lastErrorNative(
        env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let out = desktop_librespot::last_error();
            env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
        }))
        .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_applyWindowChromeNative(
        _env: JNIEnv,
        _class: JClass,
        caption_bgr: jint,
        border_bgr: jint,
        text_bgr: jint,
        dark_mode: jboolean,
    ) -> jboolean {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if desktop_window::apply_process_dark_titlebar(
                caption_bgr as u32,
                border_bgr as u32,
                text_bgr as u32,
                dark_mode != JNI_FALSE,
            ) {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }))
        .unwrap_or(JNI_FALSE)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_setProcessWindowsVisibleNative(
        _env: JNIEnv,
        _class: JClass,
        pid: jlong,
        visible: jboolean,
    ) -> jboolean {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if pid <= 0 || pid > u32::MAX as i64 {
                return JNI_FALSE;
            }
            if desktop_window::set_process_windows_visible(pid as u32, visible != JNI_FALSE) {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }))
        .unwrap_or(JNI_FALSE)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_revera_desktop_os_NativeDesktopWindow_bindChildProcessToParentNative(
        _env: JNIEnv,
        _class: JClass,
        pid: jlong,
    ) -> jboolean {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if pid <= 0 || pid > u32::MAX as i64 {
                return JNI_FALSE;
            }
            if desktop_window::bind_child_process_to_parent(pid as u32) {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }))
        .unwrap_or(JNI_FALSE)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connection_failure_does_not_disclose_a_signed_url() {
        let result = fetch("https://127.0.0.1:0/audio?signature=test-private-cdn-signature", "{}", 0, 1);
        let error = result.unwrap_err();
        assert!(!error.contains("test-private-cdn-signature"), "transport leaked a signed URL");
    }

    #[test]
    fn partial_content_must_have_the_requested_length() {
        assert_eq!(response_bytes(206, vec![1,2,3], 10, 12).unwrap(), vec![1,2,3]);
        assert!(response_bytes(206, vec![1,2], 10, 12).is_err());
    }
    #[test]
    fn full_response_is_sliced_by_absolute_range() {
        assert_eq!(response_bytes(200, vec![0,1,2,3,4], 2, 3).unwrap(), vec![2,3]);
        assert!(response_bytes(200, vec![0,1], 2, 3).is_err());
    }
    #[test]
    fn rejects_server_errors_and_invalid_ranges() {
        assert!(response_bytes(503, vec![], 0, 1).is_err());
        assert!(response_bytes(206, vec![], 9, 8).is_err());
    }
}
