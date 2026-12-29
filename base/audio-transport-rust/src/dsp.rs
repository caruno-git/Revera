// SPDX-License-Identifier: GPL-3.0-only
//! Spectral DSP routines: FFT, audio-alignment spectral flux, and AutoMix onset features.

mod align;
mod fft;
mod onset;

pub use align::audio_align_features;
pub use fft::fft_inplace;
pub use onset::automix_onset_features;
