// SPDX-License-Identifier: GPL-3.0-only
//! Symphonia container probing, codec naming, and stream metadata calculation.

use symphonia::core::codecs::{
    CodecType, Decoder, DecoderOptions, CODEC_TYPE_AAC, CODEC_TYPE_ALAC, CODEC_TYPE_FLAC,
    CODEC_TYPE_MP1, CODEC_TYPE_MP2, CODEC_TYPE_MP3, CODEC_TYPE_NULL, CODEC_TYPE_OPUS,
    CODEC_TYPE_VORBIS,
};
use symphonia::core::formats::{FormatOptions, FormatReader};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::TimeBase;

#[derive(Clone, Debug)]
pub struct AudioInfo {
    pub sample_rate: i64,
    pub channels: i64,
    pub bit_depth: i64,
    pub duration_ms: i64,
    pub bitrate_kbps: i64,
    pub codec: String,
}

impl AudioInfo {
    pub fn as_array(&self) -> [i64; 5] {
        [
            self.sample_rate,
            self.channels,
            self.bit_depth,
            self.duration_ms,
            self.bitrate_kbps,
        ]
    }
}

pub(super) struct ProbedTrack {
    pub(super) format: Box<dyn FormatReader>,
    pub(super) decoder: Box<dyn Decoder>,
    pub(super) track_id: u32,
    pub(super) time_base: Option<TimeBase>,
    pub(super) n_frames: Option<u64>,
    pub(super) info: AudioInfo,
}

pub(super) fn hint_from_extension(ext: Option<&str>) -> Hint {
    let mut hint = Hint::new();
    if let Some(raw) = ext {
        let trimmed = raw.trim().trim_start_matches('.');
        if !trimmed.is_empty() {
            hint.with_extension(trimmed);
        }
    }
    hint
}

pub(super) fn probe_track(
    mss: MediaSourceStream,
    hint: Hint,
    byte_len: Option<u64>,
) -> Result<ProbedTrack, String> {
    let format_opts = FormatOptions {
        enable_gapless: true,
        ..Default::default()
    };
    let probed = symphonia::default::get_probe()
        .format(&hint, mss, &format_opts, &MetadataOptions::default())
        .map_err(|e| format!("probe failed: {e}"))?;
    let format = probed.format;

    let track = format
        .default_track()
        .filter(|t| t.codec_params.codec != CODEC_TYPE_NULL)
        .or_else(|| {
            format
                .tracks()
                .iter()
                .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
        })
        .ok_or_else(|| "no supported audio track found".to_string())?;

    let track_id = track.id;
    let params = track.codec_params.clone();
    let decoder = symphonia::default::get_codecs()
        .make(&params, &DecoderOptions::default())
        .map_err(|e| format!("decoder init failed: {e}"))?;

    let codec = codec_name(params.codec);
    let sample_rate = params.sample_rate.map(i64::from).unwrap_or(0);
    let channels = params.channels.map(|c| c.count() as i64).unwrap_or(0);
    let bit_depth = params
        .bits_per_sample
        .or(params.bits_per_coded_sample)
        .map(i64::from)
        .unwrap_or(16);
    let time_base = params.time_base;
    let n_frames = params.n_frames;
    let duration_ms = compute_duration_ms(n_frames, time_base, sample_rate);
    let bitrate_kbps = compute_bitrate_kbps(byte_len, duration_ms);

    Ok(ProbedTrack {
        format,
        decoder,
        track_id,
        time_base,
        n_frames,
        info: AudioInfo {
            sample_rate,
            channels,
            bit_depth,
            duration_ms,
            bitrate_kbps,
            codec,
        },
    })
}

pub(super) fn codec_name(codec: CodecType) -> String {
    match codec {
        CODEC_TYPE_FLAC => "flac".to_string(),
        CODEC_TYPE_MP3 => "mp3".to_string(),
        CODEC_TYPE_MP2 => "mp2".to_string(),
        CODEC_TYPE_MP1 => "mp1".to_string(),
        CODEC_TYPE_AAC => "aac".to_string(),
        CODEC_TYPE_VORBIS => "vorbis".to_string(),
        CODEC_TYPE_ALAC => "alac".to_string(),
        CODEC_TYPE_OPUS => "opus".to_string(),
        other => {
            if let Some(desc) = symphonia::default::get_codecs().get_codec(other) {
                if desc.short_name.starts_with("pcm") {
                    "pcm".to_string()
                } else {
                    desc.short_name.to_string()
                }
            } else {
                "audio".to_string()
            }
        }
    }
}

pub(super) fn compute_duration_ms(
    n_frames: Option<u64>,
    time_base: Option<TimeBase>,
    sample_rate: i64,
) -> i64 {
    let Some(frames) = n_frames else {
        return 0;
    };
    if let Some(tb) = time_base {
        let time = tb.calc_time(frames);
        let millis = (time.seconds as i128) * 1000 + (time.frac * 1000.0).round() as i128;
        return millis.clamp(0, i64::MAX as i128) as i64;
    }
    if sample_rate > 0 {
        let millis = (frames as i128 * 1000) / (sample_rate as i128);
        return millis.clamp(0, i64::MAX as i128) as i64;
    }
    0
}

pub(super) fn compute_bitrate_kbps(byte_len: Option<u64>, duration_ms: i64) -> i64 {
    let Some(bytes) = byte_len else {
        return 0;
    };
    if bytes == 0 || duration_ms <= 0 {
        return 0;
    }
    let kbps = (bytes as i128 * 8) / (duration_ms as i128);
    kbps.clamp(0, i64::MAX as i128) as i64
}
