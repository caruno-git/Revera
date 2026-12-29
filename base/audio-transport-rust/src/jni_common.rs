// SPDX-License-Identifier: GPL-3.0-only
//! Cross-platform JNI entry points shared by Android and Desktop builds.

use jni::objects::{JByteArray, JClass, JFloatArray, JString};
use jni::sys::{jbyteArray, jdouble, jdoubleArray, jfloatArray, jint};
use jni::JNIEnv;

use crate::jni_helpers::{
    catch_jni, read_f32_array, to_jbyte_array, to_jdouble_array, to_jfloat_array,
};
use crate::{dash_flac, dsp, safe_net, transport};

#[no_mangle]
pub extern "system" fn Java_app_myspoti_engine_android_RustAudioTransport_fetchNative(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
    headers: JString,
    start: i64,
    end: i64,
) -> jbyteArray {
    catch_jni(std::ptr::null_mut(), || {
        let result = (|| -> Result<Vec<u8>, String> {
            if start < 0 || end < start {
                return Err("invalid audio range".into());
            }
            let url: String = env.get_string(&url).map_err(|e| e.to_string())?.into();
            let headers: String = env.get_string(&headers).map_err(|e| e.to_string())?.into();
            transport::fetch(&url, &headers, start as u64, end as u64)
        })();
        match result {
            Ok(bytes) => to_jbyte_array(&env, &bytes),
            Err(error) => {
                let _ = env.throw_new("java/io/IOException", error);
                std::ptr::null_mut()
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_video_AudioAlign_featuresNative(
    env: JNIEnv,
    _class: JClass,
    samples: JFloatArray,
) -> jdoubleArray {
    catch_jni(std::ptr::null_mut(), || {
        let Some(pcm) = read_f32_array(&env, &samples, None) else {
            return std::ptr::null_mut();
        };
        let flat = dsp::audio_align_features(&pcm);
        to_jdouble_array(&env, &flat)
    })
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
    catch_jni(std::ptr::null_mut(), || {
        let limit = length.max(0) as usize;
        let Some(pcm) = read_f32_array(&env, &mid, Some(limit)) else {
            return std::ptr::null_mut();
        };
        let packed = dsp::automix_onset_features(&pcm, pcm.len(), bass_low_hz, bass_high_hz);
        to_jfloat_array(&env, &packed)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_data_offline_DashFlacRemux_extractStreamInfoNative(
    env: JNIEnv,
    _class: JClass,
    init: JByteArray,
) -> jbyteArray {
    catch_jni(std::ptr::null_mut(), || {
        let Ok(bytes) = env.convert_byte_array(init) else {
            return std::ptr::null_mut();
        };
        match dash_flac::extract_stream_info_slice(&bytes) {
            Some(info) => to_jbyte_array(&env, info),
            None => std::ptr::null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_music_spotui_data_offline_DashFlacRemux_extractMdatNative(
    env: JNIEnv,
    _class: JClass,
    seg: JByteArray,
) -> jbyteArray {
    catch_jni(std::ptr::null_mut(), || {
        let Ok(bytes) = env.convert_byte_array(seg) else {
            return std::ptr::null_mut();
        };
        let payload = dash_flac::extract_mdat_payloads_cow(&bytes);
        to_jbyte_array(&env, &payload)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_myspoti_extensions_SafeNet_isPrivateAddressNative(
    env: JNIEnv,
    _class: JClass,
    addr: JByteArray,
) -> jint {
    catch_jni(-1, || {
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
    })
}
