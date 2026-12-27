// SPDX-License-Identifier: GPL-3.0-only
//! Native audio transport, DSP, media remuxing, and desktop audio/window JNI library.

pub mod dash_flac;
#[cfg(not(target_os = "android"))]
pub mod desktop_decoder;
#[cfg(not(target_os = "android"))]
pub mod desktop_librespot;
#[cfg(not(target_os = "android"))]
pub mod desktop_smtc;
#[cfg(not(target_os = "android"))]
pub mod desktop_window;
pub mod dsp;
pub mod safe_net;

mod jni_common;
#[cfg(not(target_os = "android"))]
mod jni_desktop;
mod jni_helpers;
mod transport;

pub use jni_common::{
    Java_app_myspoti_automix_RustDsp_onsetFeaturesNative,
    Java_app_myspoti_engine_android_RustAudioTransport_fetchNative,
    Java_app_myspoti_extensions_SafeNet_isPrivateAddressNative,
    Java_com_music_spotui_data_offline_DashFlacRemux_extractMdatNative,
    Java_com_music_spotui_data_offline_DashFlacRemux_extractStreamInfoNative,
    Java_com_music_spotui_video_AudioAlign_featuresNative,
};
