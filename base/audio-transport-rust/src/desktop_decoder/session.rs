// SPDX-License-Identifier: GPL-3.0-only
//! Symphonia decoding session: interleaved f32 PCM conversion, buffering, and accurate seeking.

use std::io::ErrorKind;

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::Decoder;
use symphonia::core::errors::Error;
use symphonia::core::formats::{FormatReader, SeekMode, SeekTo, SeekedTo};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::probe::Hint;
use symphonia::core::units::{Time, TimeBase};

use super::probe::{
    compute_bitrate_kbps, compute_duration_ms, probe_track, AudioInfo, ProbedTrack,
};

const MAX_CONSECUTIVE_DECODE_ERRORS: usize = 32;
const MAX_ACCURATE_SKIP_FRAMES: usize = 96_000 * 2;

pub(super) struct DecoderSession {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    time_base: Option<TimeBase>,
    pub(super) info: AudioInfo,
    sample_buf: Option<SampleBuffer<f32>>,
    pending_samples: Vec<f32>,
    pending_pos: usize,
    pub(super) scratch_out: Vec<f32>,
    eof: bool,
}

impl DecoderSession {
    pub(super) fn open_mss(
        mss: MediaSourceStream,
        hint: Hint,
        byte_len: Option<u64>,
    ) -> Result<Self, String> {
        let ProbedTrack {
            format,
            decoder,
            track_id,
            time_base,
            n_frames,
            info,
        } = probe_track(mss, hint, byte_len)?;

        let mut session = Self {
            format,
            decoder,
            track_id,
            time_base,
            info,
            sample_buf: None,
            pending_samples: Vec::new(),
            pending_pos: 0,
            scratch_out: Vec::new(),
            eof: false,
        };

        if session.info.sample_rate <= 0 || session.info.channels <= 0 {
            let _ = session.decode_next_packet_into_pending();
            if session.info.duration_ms <= 0 && session.info.sample_rate > 0 {
                session.info.duration_ms =
                    compute_duration_ms(n_frames, time_base, session.info.sample_rate);
                session.info.bitrate_kbps =
                    compute_bitrate_kbps(byte_len, session.info.duration_ms);
            }
        }
        if session.info.sample_rate <= 0 {
            return Err("unable to determine audio sample rate".to_string());
        }
        if session.info.channels <= 0 {
            session.info.channels = 2;
        }

        Ok(session)
    }

    fn decode_next_packet_into_pending(&mut self) -> Result<bool, String> {
        if self.eof {
            return Ok(false);
        }
        let mut decode_errors = 0usize;
        loop {
            let packet = match self.format.next_packet() {
                Ok(pkt) => pkt,
                Err(Error::IoError(ref io_err)) if io_err.kind() == ErrorKind::UnexpectedEof => {
                    self.eof = true;
                    return Ok(false);
                }
                Err(Error::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(Error::DecodeError(_)) => {
                    decode_errors += 1;
                    if decode_errors >= MAX_CONSECUTIVE_DECODE_ERRORS {
                        self.eof = true;
                        return Ok(false);
                    }
                    continue;
                }
                Err(err) => {
                    let msg = err.to_string();
                    if msg.contains("end of stream") || msg.contains("unexpected end") {
                        self.eof = true;
                        return Ok(false);
                    }
                    return Err(format!("read packet failed: {msg}"));
                }
            };

            if packet.track_id() != self.track_id {
                continue;
            }

            let decoded = match self.decoder.decode(&packet) {
                Ok(buf) => {
                    decode_errors = 0;
                    buf
                }
                Err(Error::DecodeError(_)) => {
                    decode_errors += 1;
                    if decode_errors >= MAX_CONSECUTIVE_DECODE_ERRORS {
                        return Err("too many consecutive decode errors".to_string());
                    }
                    continue;
                }
                Err(Error::IoError(ref io_err)) if io_err.kind() == ErrorKind::UnexpectedEof => {
                    self.eof = true;
                    return Ok(false);
                }
                Err(Error::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(err) => return Err(format!("decode failed: {err}")),
            };

            let frames = decoded.frames();
            if frames == 0 {
                continue;
            }

            let spec = *decoded.spec();
            let decoded_channels = spec.channels.count() as i64;
            if self.info.sample_rate <= 0 && spec.rate > 0 {
                self.info.sample_rate = i64::from(spec.rate);
            }
            if self.info.channels <= 0 && decoded_channels > 0 {
                self.info.channels = decoded_channels;
            }

            let required_capacity = decoded.capacity() as u64;
            let needs_new_buf = match &self.sample_buf {
                Some(buf) => buf.capacity() < frames * spec.channels.count(),
                None => true,
            };
            if needs_new_buf {
                self.sample_buf = Some(SampleBuffer::<f32>::new(required_capacity, spec));
            }
            if let Some(buf) = self.sample_buf.as_mut() {
                buf.copy_interleaved_ref(decoded);
                let samples = buf.samples();
                if !samples.is_empty() {
                    if self.pending_pos >= self.pending_samples.len() {
                        self.pending_samples.clear();
                        self.pending_pos = 0;
                    }
                    self.pending_samples.extend_from_slice(samples);
                    return Ok(true);
                }
            }
        }
    }

    pub(super) fn read_interleaved_f32(
        &mut self,
        out: &mut [f32],
        max_frames: usize,
    ) -> Result<usize, String> {
        let channels = usize::try_from(self.info.channels).unwrap_or(0);
        if channels == 0 || max_frames == 0 || out.is_empty() {
            return Ok(0);
        }
        let target_frames = max_frames.min(out.len() / channels);
        if target_frames == 0 {
            return Ok(0);
        }
        let target_samples = target_frames * channels;
        let mut written = 0usize;

        while written < target_samples {
            if self.pending_pos < self.pending_samples.len() {
                let avail = self.pending_samples.len() - self.pending_pos;
                let take = avail.min(target_samples - written);
                out[written..written + take].copy_from_slice(
                    &self.pending_samples[self.pending_pos..self.pending_pos + take],
                );
                self.pending_pos += take;
                written += take;
                if self.pending_pos >= self.pending_samples.len() {
                    self.pending_samples.clear();
                    self.pending_pos = 0;
                }
                continue;
            }
            if !self.decode_next_packet_into_pending()? {
                break;
            }
        }

        // Only report complete frames to avoid splitting interleaved samples across calls.
        let frames_written = written / channels;
        let aligned_samples = frames_written * channels;
        if written > aligned_samples {
            let leftover = &out[aligned_samples..written];
            self.pending_samples.splice(0..0, leftover.iter().copied());
            self.pending_pos = 0;
        }
        Ok(frames_written)
    }

    pub(super) fn read_interleaved_with<F, R>(
        &mut self,
        raw_array_len: usize,
        max_frames: usize,
        copy_fn: F,
    ) -> Result<usize, String>
    where
        F: FnOnce(&[f32]) -> Result<R, String>,
    {
        let channels = usize::try_from(self.info.channels).unwrap_or(0);
        if channels == 0 {
            return Err("invalid channel count".to_string());
        }
        if max_frames == 0 || raw_array_len == 0 {
            return Ok(0);
        }
        let target_frames = max_frames.min(raw_array_len / channels);
        if target_frames == 0 {
            return Ok(0);
        }
        let target_samples = target_frames * channels;
        let mut scratch = std::mem::take(&mut self.scratch_out);
        if scratch.len() < target_samples {
            scratch.resize(target_samples, 0.0f32);
        }
        let decode_res = self.read_interleaved_f32(&mut scratch[..target_samples], target_frames);
        let final_res = match decode_res {
            Ok(frames_read) => {
                let samples_read = frames_read * channels;
                copy_fn(&scratch[..samples_read]).map(|_| frames_read)
            }
            Err(err) => Err(err),
        };
        self.scratch_out = scratch;
        final_res
    }

    pub(super) fn seek_ms(&mut self, position_ms: i64) -> Result<(), String> {
        let clamped_ms = position_ms.max(0) as u64;
        let time = Time::new(clamped_ms / 1000, (clamped_ms % 1000) as f64 / 1000.0);
        let seeked = self
            .format
            .seek(
                SeekMode::Accurate,
                SeekTo::Time {
                    time,
                    track_id: Some(self.track_id),
                },
            )
            .or_else(|_| {
                self.format.seek(
                    SeekMode::Coarse,
                    SeekTo::Time {
                        time,
                        track_id: Some(self.track_id),
                    },
                )
            })
            .map_err(|e| format!("seek failed: {e}"))?;

        self.decoder.reset();
        self.pending_samples.clear();
        self.pending_pos = 0;
        self.eof = false;

        self.skip_frames_after_seek(seeked)
    }

    fn skip_frames_after_seek(&mut self, seeked: SeekedTo) -> Result<(), String> {
        if seeked.required_ts <= seeked.actual_ts || self.info.sample_rate <= 0 {
            return Ok(());
        }
        let skip_frames = if let Some(tb) = self.time_base {
            let req = tb.calc_time(seeked.required_ts);
            let act = tb.calc_time(seeked.actual_ts);
            let delta_sec = (req.seconds as f64 + req.frac) - (act.seconds as f64 + act.frac);
            if delta_sec > 0.0 {
                (delta_sec * self.info.sample_rate as f64).round() as usize
            } else {
                0
            }
        } else {
            (seeked.required_ts - seeked.actual_ts) as usize
        };

        let bounded_skip = skip_frames.min(MAX_ACCURATE_SKIP_FRAMES);
        if bounded_skip == 0 {
            return Ok(());
        }

        let channels = usize::try_from(self.info.channels).unwrap_or(2).max(1);
        let mut remaining = bounded_skip;
        let discard_samples = 1024 * channels;
        let mut discard = std::mem::take(&mut self.scratch_out);
        if discard.len() < discard_samples {
            discard.resize(discard_samples, 0.0f32);
        }
        let mut skip_err: Option<String> = None;
        while remaining > 0 {
            let chunk = remaining.min(1024);
            match self.read_interleaved_f32(&mut discard[..chunk * channels], chunk) {
                Ok(0) => break,
                Ok(got) => remaining = remaining.saturating_sub(got),
                Err(err) => {
                    skip_err = Some(err);
                    break;
                }
            }
        }
        self.scratch_out = discard;
        match skip_err {
            Some(err) => Err(err),
            None => Ok(()),
        }
    }
}
