use std::collections::HashMap;
use std::fs::File;
use std::io::{Cursor, ErrorKind};
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{
    CodecType, Decoder, DecoderOptions, CODEC_TYPE_AAC, CODEC_TYPE_ALAC, CODEC_TYPE_FLAC,
    CODEC_TYPE_MP1, CODEC_TYPE_MP2, CODEC_TYPE_MP3, CODEC_TYPE_NULL, CODEC_TYPE_OPUS,
    CODEC_TYPE_VORBIS,
};
use symphonia::core::errors::Error;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSourceStream, MediaSourceStreamOptions};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::{Time, TimeBase};

const MAX_CONSECUTIVE_DECODE_ERRORS: usize = 32;
const MAX_ACCURATE_SKIP_FRAMES: usize = 96_000 * 2;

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

struct DecoderSession {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    time_base: Option<TimeBase>,
    info: AudioInfo,
    sample_buf: Option<SampleBuffer<f32>>,
    pending_samples: Vec<f32>,
    pending_pos: usize,
    scratch_out: Vec<f32>,
    eof: bool,
}

impl DecoderSession {
    fn open_mss(
        mss: MediaSourceStream,
        hint: Hint,
        byte_len: Option<u64>,
    ) -> Result<Self, String> {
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
        let channels = params
            .channels
            .map(|c| c.count() as i64)
            .unwrap_or(0);
        let bit_depth = params
            .bits_per_sample
            .or(params.bits_per_coded_sample)
            .map(i64::from)
            .unwrap_or(16);
        let time_base = params.time_base;
        let duration_ms = compute_duration_ms(params.n_frames, time_base, sample_rate);
        let bitrate_kbps = compute_bitrate_kbps(byte_len, duration_ms);

        let mut session = Self {
            format,
            decoder,
            track_id,
            time_base,
            info: AudioInfo {
                sample_rate,
                channels,
                bit_depth,
                duration_ms,
                bitrate_kbps,
                codec,
            },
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
                    compute_duration_ms(params.n_frames, time_base, session.info.sample_rate);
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

    fn read_interleaved_f32(&mut self, out: &mut [f32], max_frames: usize) -> Result<usize, String> {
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
                out[written..written + take]
                    .copy_from_slice(&self.pending_samples[self.pending_pos..self.pending_pos + take]);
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

    fn read_interleaved_with<F, R>(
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

    fn seek_ms(&mut self, position_ms: i64) -> Result<(), String> {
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

        if seeked.required_ts > seeked.actual_ts && self.info.sample_rate > 0 {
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
            if bounded_skip > 0 {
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
                if let Some(err) = skip_err {
                    return Err(err);
                }
            }
        }
        Ok(())
    }
}

fn codec_name(codec: CodecType) -> String {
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

fn compute_duration_ms(n_frames: Option<u64>, time_base: Option<TimeBase>, sample_rate: i64) -> i64 {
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

fn compute_bitrate_kbps(byte_len: Option<u64>, duration_ms: i64) -> i64 {
    let Some(bytes) = byte_len else {
        return 0;
    };
    if bytes == 0 || duration_ms <= 0 {
        return 0;
    }
    let kbps = (bytes as i128 * 8) / (duration_ms as i128);
    kbps.clamp(0, i64::MAX as i128) as i64
}

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
static SESSIONS: OnceLock<Mutex<HashMap<i64, Arc<Mutex<DecoderSession>>>>> = OnceLock::new();

fn registry() -> &'static Mutex<HashMap<i64, Arc<Mutex<DecoderSession>>>> {
    SESSIONS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn insert_session(session: DecoderSession) -> i64 {
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    if let Ok(mut map) = registry().lock() {
        map.insert(handle, Arc::new(Mutex::new(session)));
    }
    handle
}

fn get_session(handle: i64) -> Result<Arc<Mutex<DecoderSession>>, String> {
    if handle <= 0 {
        return Err("invalid decoder handle".to_string());
    }
    let map = registry()
        .lock()
        .map_err(|_| "decoder registry lock poisoned".to_string())?;
    map.get(&handle)
        .cloned()
        .ok_or_else(|| "decoder handle not found".to_string())
}

pub fn open_file(path: &str) -> Result<i64, String> {
    let file_path = Path::new(path);
    let file = File::open(file_path).map_err(|e| format!("open file failed: {e}"))?;
    let byte_len = file.metadata().ok().map(|m| m.len());
    let mut hint = Hint::new();
    if let Some(ext) = file_path.extension().and_then(|e| e.to_str()) {
        if !ext.is_empty() {
            hint.with_extension(ext);
        }
    }
    let mss = MediaSourceStream::new(Box::new(file), MediaSourceStreamOptions::default());
    let session = DecoderSession::open_mss(mss, hint, byte_len)?;
    Ok(insert_session(session))
}

pub fn open_bytes(bytes: Vec<u8>, hint_ext: Option<&str>) -> Result<i64, String> {
    let byte_len = Some(bytes.len() as u64);
    let mut hint = Hint::new();
    if let Some(ext) = hint_ext {
        let trimmed = ext.trim().trim_start_matches('.');
        if !trimmed.is_empty() {
            hint.with_extension(trimmed);
        }
    }
    let cursor = Cursor::new(bytes);
    let mss = MediaSourceStream::new(Box::new(cursor), MediaSourceStreamOptions::default());
    let session = DecoderSession::open_mss(mss, hint, byte_len)?;
    Ok(insert_session(session))
}

pub fn open_media_source(
    source: Box<dyn symphonia::core::io::MediaSource>,
    hint_ext: Option<&str>,
    byte_len: Option<u64>,
    bitrate_override_kbps: Option<i64>,
) -> Result<i64, String> {
    let mut hint = Hint::new();
    if let Some(ext) = hint_ext {
        let trimmed = ext.trim().trim_start_matches('.');
        if !trimmed.is_empty() {
            hint.with_extension(trimmed);
        }
    }
    let mss = MediaSourceStream::new(source, MediaSourceStreamOptions::default());
    let mut session = DecoderSession::open_mss(mss, hint, byte_len)?;
    if let Some(kbps) = bitrate_override_kbps.filter(|&v| v > 0) {
        if session.info.bitrate_kbps <= 0 {
            session.info.bitrate_kbps = kbps;
        }
    }
    Ok(insert_session(session))
}

pub fn probe_info(handle: i64) -> Result<[i64; 5], String> {
    let arc = get_session(handle)?;
    let session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    Ok(session.info.as_array())
}

pub fn probe_codec(handle: i64) -> Result<String, String> {
    let arc = get_session(handle)?;
    let session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    Ok(session.info.codec.clone())
}

pub fn read_interleaved_f32(
    handle: i64,
    out: &mut [f32],
    max_frames: usize,
) -> Result<usize, String> {
    let arc = get_session(handle)?;
    let mut session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    session.read_interleaved_f32(out, max_frames)
}

pub fn read_interleaved_with<F, R>(
    handle: i64,
    raw_array_len: usize,
    max_frames: usize,
    copy_fn: F,
) -> Result<usize, String>
where
    F: FnOnce(&[f32]) -> Result<R, String>,
{
    let arc = get_session(handle)?;
    let mut session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    session.read_interleaved_with(raw_array_len, max_frames, copy_fn)
}

pub fn seek_ms(handle: i64, position_ms: i64) -> Result<(), String> {
    let arc = get_session(handle)?;
    let mut session = arc
        .lock()
        .map_err(|_| "decoder session lock poisoned".to_string())?;
    session.seek_ms(position_ms)
}

pub fn close(handle: i64) {
    if handle <= 0 {
        return;
    }
    if let Ok(mut map) = registry().lock() {
        map.remove(&handle);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::f32::consts::TAU;
    use std::io::Write;

    fn build_stereo_wav(sample_rate: u32, duration_frames: usize) -> Vec<u8> {
        let channels: u16 = 2;
        let bits_per_sample: u16 = 16;
        let block_align = channels * (bits_per_sample / 8);
        let byte_rate = sample_rate * u32::from(block_align);
        let data_size = (duration_frames * usize::from(block_align)) as u32;
        let riff_size = 36 + data_size;

        let mut wav = Vec::with_capacity((44 + data_size) as usize);
        wav.extend_from_slice(b"RIFF");
        wav.extend_from_slice(&riff_size.to_le_bytes());
        wav.extend_from_slice(b"WAVE");
        wav.extend_from_slice(b"fmt ");
        wav.extend_from_slice(&16u32.to_le_bytes());
        wav.extend_from_slice(&1u16.to_le_bytes()); // PCM
        wav.extend_from_slice(&channels.to_le_bytes());
        wav.extend_from_slice(&sample_rate.to_le_bytes());
        wav.extend_from_slice(&byte_rate.to_le_bytes());
        wav.extend_from_slice(&block_align.to_le_bytes());
        wav.extend_from_slice(&bits_per_sample.to_le_bytes());
        wav.extend_from_slice(b"data");
        wav.extend_from_slice(&data_size.to_le_bytes());

        for i in 0..duration_frames {
            let t = i as f32 / sample_rate as f32;
            let left = (0.5 * (TAU * 440.0 * t).sin() * 32767.0) as i16;
            let right = (0.25 * (TAU * 880.0 * t).sin() * 32767.0) as i16;
            wav.extend_from_slice(&left.to_le_bytes());
            wav.extend_from_slice(&right.to_le_bytes());
        }
        wav
    }

    #[test]
    fn decodes_and_seeks_pcm_wav_from_bytes() {
        let sample_rate = 44_100u32;
        let total_frames = sample_rate as usize;
        let wav = build_stereo_wav(sample_rate, total_frames);

        let handle = open_bytes(wav, Some("wav")).expect("open wav bytes");
        let info = probe_info(handle).expect("probe info");
        assert_eq!(info[0], 44_100);
        assert_eq!(info[1], 2);
        assert_eq!(info[2], 16);
        assert_eq!(info[3], 1_000);
        assert!(info[4] >= 1_400);
        assert_eq!(probe_codec(handle).expect("probe codec"), "pcm");

        let mut total_read = 0usize;
        let mut peak_l = 0.0f32;
        let mut peak_r = 0.0f32;
        let mut buf = vec![0.0f32; 1024 * 2];
        loop {
            let frames = read_interleaved_f32(handle, &mut buf, 1024).expect("read frames");
            if frames == 0 {
                break;
            }
            for f in 0..frames {
                peak_l = peak_l.max(buf[f * 2].abs());
                peak_r = peak_r.max(buf[f * 2 + 1].abs());
            }
            total_read += frames;
        }
        assert_eq!(total_read, total_frames);
        assert!((peak_l - 0.5).abs() < 0.02, "unexpected left peak {peak_l}");
        assert!((peak_r - 0.25).abs() < 0.02, "unexpected right peak {peak_r}");

        seek_ms(handle, 500).expect("seek to 500ms");
        let mut after_seek = 0usize;
        loop {
            let frames = read_interleaved_f32(handle, &mut buf, 1024).expect("read after seek");
            if frames == 0 {
                break;
            }
            after_seek += frames;
        }
        let expected_half = total_frames / 2;
        assert!(
            after_seek.abs_diff(expected_half) <= 512,
            "expected ~{expected_half} frames after 500ms seek, got {after_seek}"
        );

        close(handle);
        assert!(probe_info(handle).is_err());
    }

    #[test]
    fn opens_and_decodes_wav_file() {
        let wav = build_stereo_wav(48_000, 4_800);
        let tmp_path = std::env::temp_dir().join("orpheon_desktop_decoder_test.wav");
        {
            let mut f = File::create(&tmp_path).expect("create temp wav");
            f.write_all(&wav).expect("write temp wav");
        }
        let path_str = tmp_path.to_string_lossy().to_string();
        let handle = open_file(&path_str).expect("open wav file");
        let info = probe_info(handle).expect("probe info");
        assert_eq!(info[0], 48_000);
        assert_eq!(info[1], 2);
        assert_eq!(info[3], 100);
        let mut buf = vec![0.0f32; 512 * 2];
        let frames = read_interleaved_f32(handle, &mut buf, 512).expect("read frames");
        assert!(frames > 0);
        close(handle);
        let _ = std::fs::remove_file(&tmp_path);
    }

    #[test]
    fn read_interleaved_with_reuses_scratch_buffer_and_matches_direct_decode() {
        let total_frames = 8_192usize;
        let wav = build_stereo_wav(44_100, total_frames);

        let direct_handle = open_bytes(wav.clone(), Some("wav")).expect("open direct wav");
        let scratch_handle = open_bytes(wav, Some("wav")).expect("open scratch wav");

        let mut direct_all = Vec::with_capacity(total_frames * 2);
        let mut tmp = vec![0.0f32; 1024 * 2];
        loop {
            let frames = read_interleaved_f32(direct_handle, &mut tmp, 1024).expect("direct read");
            if frames == 0 {
                break;
            }
            direct_all.extend_from_slice(&tmp[..frames * 2]);
        }
        close(direct_handle);

        let mut scratch_all = Vec::with_capacity(total_frames * 2);
        let mut first_ptr: Option<*const f32> = None;
        let mut first_cap: usize = 0;

        // First read allocates scratch_out to 1024 * 2 floats; subsequent reads reuse exact buffer.
        loop {
            let frames = read_interleaved_with(scratch_handle, 1024 * 2, 1024, |samples| {
                scratch_all.extend_from_slice(samples);
                Ok(())
            })
            .expect("scratch read");

            let arc = get_session(scratch_handle).expect("session exists");
            let guard = arc.lock().expect("lock session");
            let ptr = guard.scratch_out.as_ptr();
            let cap = guard.scratch_out.capacity();
            drop(guard);

            match first_ptr {
                None => {
                    assert!(cap >= 1024 * 2);
                    first_ptr = Some(ptr);
                    first_cap = cap;
                }
                Some(expected_ptr) => {
                    assert_eq!(ptr, expected_ptr, "scratch_out reallocated unexpectedly");
                    assert_eq!(cap, first_cap, "scratch_out capacity changed unexpectedly");
                }
            }

            if frames == 0 {
                break;
            }
        }

        assert_eq!(scratch_all.len(), direct_all.len());
        assert_eq!(scratch_all, direct_all);

        // Verify raw_array_len clamping and callback error propagation without losing scratch buffer.
        seek_ms(scratch_handle, 0).expect("seek to start");
        let clamped_frames = read_interleaved_with(scratch_handle, 501, 1024, |samples| {
            assert_eq!(samples.len(), 500);
            Ok(())
        })
        .expect("clamped read");
        assert_eq!(clamped_frames, 250);

        let cb_err = read_interleaved_with::<_, ()>(scratch_handle, 512, 256, |_samples| {
            Err("jni region copy error".to_string())
        });
        assert!(cb_err.is_err());

        let arc = get_session(scratch_handle).expect("session still valid");
        assert_eq!(arc.lock().expect("lock").scratch_out.capacity(), first_cap);

        close(scratch_handle);
    }
}
