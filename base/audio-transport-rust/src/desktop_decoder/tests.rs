// SPDX-License-Identifier: GPL-3.0-only

use std::f32::consts::TAU;
use std::fs::File;
use std::io::Write;

use super::probe::{compute_bitrate_kbps, compute_duration_ms};
use super::registry::get_session;
use super::*;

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
    wav.extend_from_slice(&1u16.to_le_bytes());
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

#[test]
fn rejects_invalid_handles_and_computes_metadata_bounds() {
    assert!(probe_info(0).is_err());
    assert!(probe_codec(-5).is_err());
    assert!(seek_ms(0, 100).is_err());
    assert_eq!(compute_duration_ms(None, None, 44_100), 0);
    assert_eq!(compute_duration_ms(Some(44_100), None, 44_100), 1_000);
    assert_eq!(compute_bitrate_kbps(Some(160_000), 4_000), 320);
    assert_eq!(compute_bitrate_kbps(Some(0), 4_000), 0);
}
