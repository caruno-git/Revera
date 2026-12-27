// SPDX-License-Identifier: GPL-3.0-only
//! Spectral flux feature extraction for audio-to-music-video alignment.

use std::f64::consts::PI;
use std::sync::OnceLock;

use super::fft::{Rfft1024Plan, M512, N1024};

const ALIGN_BANDS: usize = 32;

struct AlignTables {
    win: [f64; N1024],
    band_ranges: [(usize, usize); ALIGN_BANDS],
}

impl AlignTables {
    fn get() -> &'static Self {
        static TABLES: OnceLock<AlignTables> = OnceLock::new();
        TABLES.get_or_init(|| {
            const SR: f64 = 11_025.0;

            let mut win = [0.0f64; N1024];
            for (i, w) in win.iter_mut().enumerate() {
                *w = 0.5 - 0.5 * (2.0 * PI * (i as f64) / ((N1024 - 1) as f64)).cos();
            }

            let mut edges = [0.0f64; ALIGN_BANDS + 1];
            let ratio = 5000.0f64 / 80.0;
            for (i, e) in edges.iter_mut().enumerate() {
                *e = 80.0 * ratio.powf((i as f64) / (ALIGN_BANDS as f64));
            }

            let mut band_ranges = [(0usize, 0usize); ALIGN_BANDS];
            let mut seen = [false; ALIGN_BANDS];
            for b in 0..=M512 {
                let f = (b as f64) * SR / (N1024 as f64);
                for i in 0..ALIGN_BANDS {
                    if f >= edges[i] && f < edges[i + 1] {
                        if !seen[i] {
                            band_ranges[i].0 = b;
                            seen[i] = true;
                        }
                        band_ranges[i].1 = b + 1;
                        break;
                    }
                }
            }

            AlignTables { win, band_ranges }
        })
    }
}

/// Exact port of `AudioAlign.features(x: FloatArray)`:
/// 1024-pt Hann STFT at 11025 Hz, 220-sample hop, 32 log-spaced bands (80 Hz-5 kHz),
/// spectral flux, z-scored per band. Returns a flat `nf * 32` vector.
pub fn audio_align_features(samples: &[f32]) -> Vec<f64> {
    const HOP: usize = 220;
    const N: usize = N1024;
    const BANDS: usize = ALIGN_BANDS;

    if samples.len() < N {
        return Vec::new();
    }
    let nf = 1 + (samples.len() - N) / HOP;
    let plan = Rfft1024Plan::get();
    let tables = AlignTables::get();
    let win = &tables.win;
    let band_ranges = &tables.band_ranges;

    let mut out = vec![0.0f64; nf * BANDS];
    let mut re = [0.0f64; M512];
    let mut im = [0.0f64; M512];
    let mut power = [0.0f64; M512 + 1];
    let mut prev = [0.0f64; BANDS];
    let mut sum = [0.0f64; BANDS];

    for (fr, row) in out.chunks_exact_mut(BANDS).enumerate() {
        let off = fr * HOP;
        let frame = &samples[off..off + N];
        for k in 0..M512 {
            let i = k * 2;
            re[k] = (frame[i] as f64) * win[i];
            im[k] = (frame[i + 1] as f64) * win[i + 1];
        }
        plan.rfft_power(&mut re, &mut im, &mut power);
        for k in 0..BANDS {
            let (start, end) = band_ranges[k];
            let mut e = 0.0;
            for &p in &power[start..end] {
                e += p;
            }
            let v = (1.0 + e * 1e3).ln();
            let diff = if fr == 0 { 0.0 } else { v - prev[k] };
            row[k] = diff;
            sum[k] += diff;
            prev[k] = v;
        }
    }

    let denom = nf.max(1) as f64;
    let inv_denom = 1.0 / denom;
    let mut mean = [0.0f64; BANDS];
    for k in 0..BANDS {
        mean[k] = sum[k] * inv_denom;
    }

    let mut var = [0.0f64; BANDS];
    for row in out.chunks_exact(BANDS) {
        for k in 0..BANDS {
            let d = row[k] - mean[k];
            var[k] += d * d;
        }
    }

    let mut inv_std = [0.0f64; BANDS];
    for k in 0..BANDS {
        inv_std[k] = 1.0 / ((var[k] * inv_denom).sqrt() + 1e-6);
    }

    for row in out.chunks_exact_mut(BANDS) {
        for k in 0..BANDS {
            row[k] = (row[k] - mean[k]) * inv_std[k];
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn audio_align_features_produces_finite_zscored_bands() {
        let pcm: Vec<f32> = (0..4096)
            .map(|i| (2.0 * PI * 440.0 * (i as f64) / 11_025.0).sin() as f32)
            .collect();
        let feat = audio_align_features(&pcm);
        let expected_frames = 1 + (4096 - 1024) / 220;
        assert_eq!(feat.len(), expected_frames * 32);
        assert!(feat.iter().all(|v| v.is_finite()));
    }

    #[test]
    fn audio_align_features_returns_empty_for_short_input() {
        assert!(audio_align_features(&[0.0; 1023]).is_empty());
    }
}
