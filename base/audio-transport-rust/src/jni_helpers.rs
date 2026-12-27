// SPDX-License-Identifier: GPL-3.0-only
//! Shared JNI conversion and panic-isolation helpers.

use jni::objects::JFloatArray;
#[cfg(not(target_os = "android"))]
use jni::objects::JString;
#[cfg(not(target_os = "android"))]
use jni::sys::{jboolean, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
use jni::sys::{jbyteArray, jdoubleArray, jfloatArray};
use jni::JNIEnv;

pub(crate) fn catch_jni<T, F>(fallback: T, f: F) -> T
where
    F: FnOnce() -> T,
{
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).unwrap_or(fallback)
}

pub(crate) fn read_f32_array(
    env: &JNIEnv,
    arr: &JFloatArray,
    max_len: Option<usize>,
) -> Option<Vec<f32>> {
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

pub(crate) fn to_jbyte_array(env: &JNIEnv, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(array) => array.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

pub(crate) fn to_jdouble_array(env: &JNIEnv, values: &[f64]) -> jdoubleArray {
    let Ok(out) = env.new_double_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if !values.is_empty() && env.set_double_array_region(&out, 0, values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

pub(crate) fn to_jfloat_array(env: &JNIEnv, values: &[f32]) -> jfloatArray {
    let Ok(out) = env.new_float_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if !values.is_empty() && env.set_float_array_region(&out, 0, values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[cfg(not(target_os = "android"))]
pub(crate) fn to_jlong_array(env: &JNIEnv, values: &[i64]) -> jlongArray {
    let Ok(out) = env.new_long_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if !values.is_empty() && env.set_long_array_region(&out, 0, values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[cfg(not(target_os = "android"))]
pub(crate) fn to_jstring(env: &JNIEnv, value: impl AsRef<str>) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(not(target_os = "android"))]
pub(crate) fn read_required_string(env: &mut JNIEnv, value: &JString) -> Option<String> {
    if value.is_null() {
        return None;
    }
    env.get_string(value).ok().map(Into::into)
}

#[cfg(not(target_os = "android"))]
pub(crate) fn read_string_or_empty(env: &mut JNIEnv, value: &JString) -> String {
    read_required_string(env, value).unwrap_or_default()
}

#[cfg(not(target_os = "android"))]
pub(crate) fn bool_to_jboolean(value: bool) -> jboolean {
    if value {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[cfg(not(target_os = "android"))]
pub(crate) fn extract_panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        (*s).to_string()
    } else if let Some(s) = payload.downcast_ref::<String>() {
        s.clone()
    } else {
        "unexpected native panic".to_string()
    }
}
