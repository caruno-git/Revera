// SPDX-License-Identifier: GPL-3.0-only
//! Onset and multi-band loudness feature extraction for AutoMix analysis.

use std::f64::consts::PI;
use std::sync::OnceLock;

use super::fft::{Rfft1024Plan, M512, N1024};

const AUTOMIX_BANDS: usize = 40;

struct AutomixTables {
    win: [f64; N1024],
    edges: [usize; AUTOMIX_BANDS + 1],
    bass_bands: usize,
    low_bin: usize,
    high_bin: usize,
}

impl AutomixTables {
    fn get() -> &'static Self {
        static TABLES: OnceLock<AutomixTables> = OnceLock::new();
        TABLES.get_or_init(|| {
            const RATE: f64 = 22_050.0;
            const LOW_HZ: f64 = 180.0;
            const HIGH_HZ: f64 = 2500.0;
            let bin_hz = RATE / (N1024 as f64);

            let mut win = [0.0f64; N1024];
            for (i, w) in win.iter_mut().enumerate() {
                *w = 0.5 * (1.0 - (2.0 * PI * (i as f64) / ((N1024 - 1) as f64)).cos());
            }

            let mut edges = [0usize; AUTOMIX_BANDS + 1];
            let log_ratio = 10_000.0f64 / 30.0;
            for (i, edge) in edges.iter_mut().enumerate() {
                let hz = 30.0 * log_ratio.powf((i as f64) / (AUTOMIX_BANDS as f64));
                *edge = ((hz / bin_hz).round() as usize).clamp(1, M512);
            }
            for i in 1..=AUTOMIX_BANDS {
                if edges[i] <= edges[i - 1] {
                    edges[i] = (edges[i - 1] + 1).min(M512);
                }
            }

            let bass_bands = (0..AUTOMIX_BANDS)
                .filter(|&b| (edges[b + 1] as f64) * bin_hz <= 150.0)
                .count()
                .max(2);
            let low_bin = (LOW_HZ / bin_hz) as usize;
            let high_bin = (HIGH_HZ / bin_hz) as usize;

            AutomixTables {
                win,
                edges,
                bass_bands,
                low_bin,
                high_bin,
            }
        })
    }
}

#[inline]
fn db(power: f64) -> f32 {
    (10.0 * (power + 1e-12).log10()).max(-120.0) as f32
}

/// Exact port of `app.myspoti.automix.Features` onset + band dB pass.
/// Returns packed `[onset[frames], bassOnset[frames], lowDb[frames], midDb[frames], highDb[frames], rmsDb[frames], bassDb[frames]]`.
pub fn automix_onset_features(
    mid: &[f32],
    length: usize,
    bass_low_hz: f64,
    bass_high_hz: f64,
) -> Vec<f32> {
    const RATE: f64 = 22_050.0;
    const HOP: usize = 256;
    const N: usize = N1024;
    const BANDS: usize = AUTOMIX_BANDS;
    const POWER_NORM: f64 = (N * N) as f64 / 32.0;
    const INV_POWER_NORM: f64 = 1.0 / POWER_NORM;
    const BAND_SCALE: f64 = 1000.0 / ((N as f64) / 4.0);

    let effective_len = length.min(mid.len());
    let frames = if effective_len >= N {
        (effective_len - N) / HOP + 1
    } else {
        1
    };
    let bin_hz = RATE / (N as f64);

    let plan = Rfft1024Plan::get();
    let tables = AutomixTables::get();
    let win = &tables.win;
    let edges = &tables.edges;
    let bass_bands = tables.bass_bands;
    let low_bin = tables.low_bin;
    let high_bin = tables.high_bin;

    let bass_from = ((bass_low_hz / bin_hz).ceil() as usize).max(1);
    let bass_to = ((bass_high_hz / bin_hz).floor() as usize).min(M512);

    let mut out = vec![0.0f32; frames * 7];
    let (onset_out, rest) = out.split_at_mut(frames);
    let (bass_onset_out, rest) = rest.split_at_mut(frames);
    let (low_db_out, rest) = rest.split_at_mut(frames);
    let (mid_db_out, rest) = rest.split_at_mut(frames);
    let (high_db_out, rest) = rest.split_at_mut(frames);
    let (rms_db_out, bass_db_out) = rest.split_at_mut(frames);

    let mut re = [0.0f64; M512];
    let mut im = [0.0f64; M512];
    let mut power = [0.0f64; M512 + 1];
    let mut prev = [0.0f64; BANDS];
    let mut cur = [0.0f64; BANDS];

    for f in 0..frames {
        let start = f * HOP;
        if start + N <= effective_len {
            let frame = &mid[start..start + N];
            for k in 0..M512 {
                let i = k * 2;
                re[k] = (frame[i] as f64) * win[i];
                im[k] = (frame[i + 1] as f64) * win[i + 1];
            }
        } else {
            for k in 0..M512 {
                let i = k * 2;
                let s0 = if start + i < effective_len {
                    mid[start + i] as f64
                } else {
                    0.0
                };
                let s1 = if start + i + 1 < effective_len {
                    mid[start + i + 1] as f64
                } else {
                    0.0
                };
                re[k] = s0 * win[i];
                im[k] = s1 * win[i + 1];
            }
        }

        plan.rfft_power(&mut re, &mut im, &mut power);

        let mut low = 0.0;
        for &p in &power[1..low_bin] {
            low += p;
        }
        let mut mi = 0.0;
        for &p in &power[low_bin..high_bin] {
            mi += p;
        }
        let mut hi = 0.0;
        for &p in &power[high_bin..=M512] {
            hi += p;
        }
        let mut ba = 0.0;
        if bass_from <= bass_to {
            for &p in &power[bass_from..=bass_to] {
                ba += p;
            }
        }

        low_db_out[f] = db(low * INV_POWER_NORM);
        mid_db_out[f] = db(mi * INV_POWER_NORM);
        high_db_out[f] = db(hi * INV_POWER_NORM);
        rms_db_out[f] = db((low + mi + hi) * INV_POWER_NORM);
        bass_db_out[f] = db(ba * INV_POWER_NORM);

        for b in 0..BANDS {
            let mut s = 0.0;
            for &p in &power[edges[b]..edges[b + 1]] {
                s += p.sqrt();
            }
            cur[b] = (1.0 + s * BAND_SCALE).ln();
        }

        if f > 0 {
            let mut all = 0.0;
            let mut bass = 0.0;
            for b in 0..BANDS {
                let d = cur[b] - prev[b];
                if d > 0.0 {
                    all += d;
                    if b < bass_bands {
                        bass += d;
                    }
                }
            }
            onset_out[f] = all as f32;
            bass_onset_out[f] = bass as f32;
        }
        std::mem::swap(&mut prev, &mut cur);
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn automix_onset_features_matches_expected_layout() {
        let pcm: Vec<f32> = (0..4096)
            .map(|i| (2.0 * PI * 100.0 * (i as f64) / 22_050.0).sin() as f32)
            .collect();
        let out = automix_onset_features(&pcm, pcm.len(), 35.0, 140.0);
        let frames = (4096 - 1024) / 256 + 1;
        assert_eq!(out.len(), frames * 7);
        assert!(out.iter().all(|v| v.is_finite()));
    }

    #[test]
    fn automix_onset_features_pads_short_input_to_single_frame() {
        let out = automix_onset_features(&[0.0; 128], 128, 35.0, 140.0);
        assert_eq!(out.len(), 7);
        assert!(out.iter().all(|v| v.is_finite()));
    }
}
