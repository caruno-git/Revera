// SPDX-License-Identifier: GPL-3.0-only
//! Precomputed 1024-point real FFT power spectrum plan and general radix-2 complex FFT.

use std::f64::consts::PI;
use std::sync::OnceLock;

pub(super) const N1024: usize = 1024;
pub(super) const M512: usize = N1024 / 2;

/// Precomputed 512-pt complex FFT + real-to-complex unpack tables for 1024-pt real STFT frames.
pub(super) struct Rfft1024Plan {
    bitrev: Vec<(u16, u16)>,
    tw_re: [f64; M512],
    tw_im: [f64; M512],
    unpack_re: [f64; M512 / 2],
    unpack_im: [f64; M512 / 2],
}

impl Rfft1024Plan {
    pub(super) fn get() -> &'static Self {
        static PLAN: OnceLock<Rfft1024Plan> = OnceLock::new();
        PLAN.get_or_init(|| {
            let mut bitrev = Vec::with_capacity(M512 / 2);
            let mut j = 0usize;
            for i in 1..M512 {
                let mut bit = M512 >> 1;
                while (j & bit) != 0 {
                    j ^= bit;
                    bit >>= 1;
                }
                j ^= bit;
                if i < j {
                    bitrev.push((i as u16, j as u16));
                }
            }

            let mut tw_re = [0.0f64; M512];
            let mut tw_im = [0.0f64; M512];
            let mut len = 2usize;
            while len <= M512 {
                let half = len >> 1;
                let step = -2.0 * PI / (len as f64);
                for k in 0..half {
                    let ang = step * (k as f64);
                    tw_re[half + k] = ang.cos();
                    tw_im[half + k] = ang.sin();
                }
                len <<= 1;
            }

            let mut unpack_re = [0.0f64; M512 / 2];
            let mut unpack_im = [0.0f64; M512 / 2];
            let unpack_step = -2.0 * PI / (N1024 as f64);
            for k in 0..M512 / 2 {
                let ang = unpack_step * (k as f64);
                unpack_re[k] = ang.cos();
                unpack_im[k] = ang.sin();
            }

            Rfft1024Plan {
                bitrev,
                tw_re,
                tw_im,
                unpack_re,
                unpack_im,
            }
        })
    }

    /// Computes the 513-bin power spectrum `|X[k]|^2` (`k = 0..=512`) of a 1024-pt real signal
    /// packed as even samples in `re[0..512]` and odd samples in `im[0..512]`.
    #[inline]
    pub(super) fn rfft_power(
        &self,
        re: &mut [f64; M512],
        im: &mut [f64; M512],
        power: &mut [f64; M512 + 1],
    ) {
        for &(i, j) in &self.bitrev {
            let (i, j) = (i as usize, j as usize);
            re.swap(i, j);
            im.swap(i, j);
        }

        // Stage 1 (len = 2, half = 1): twiddle is (1, 0), no multiplications needed.
        let mut i = 0usize;
        while i < M512 {
            let a_re = re[i];
            let b_re = re[i + 1];
            re[i] = a_re + b_re;
            re[i + 1] = a_re - b_re;
            let a_im = im[i];
            let b_im = im[i + 1];
            im[i] = a_im + b_im;
            im[i + 1] = a_im - b_im;
            i += 2;
        }

        let mut len = 4usize;
        while len <= M512 {
            let half = len >> 1;
            let tw_re = &self.tw_re[half..len];
            let tw_im = &self.tw_im[half..len];
            let mut i = 0usize;
            while i < M512 {
                for k in 0..half {
                    let a = i + k;
                    let b = a + half;
                    let cr = tw_re[k];
                    let ci = tw_im[k];
                    let br = re[b];
                    let bi = im[b];
                    let xr = br * cr - bi * ci;
                    let xi = br * ci + bi * cr;
                    re[b] = re[a] - xr;
                    im[b] = im[a] - xi;
                    re[a] += xr;
                    im[a] += xi;
                }
                i += len;
            }
            len <<= 1;
        }

        let dc = re[0] + im[0];
        let nyq = re[0] - im[0];
        power[0] = dc * dc;
        power[M512] = nyq * nyq;

        let quarter = M512 / 2;
        power[quarter] = re[quarter] * re[quarter] + im[quarter] * im[quarter];

        for k in 1..quarter {
            let m = M512 - k;
            let rk = re[k];
            let ik = im[k];
            let rm = re[m];
            let im_m = im[m];

            let e_re = 0.5 * (rk + rm);
            let e_im = 0.5 * (ik - im_m);
            let o_re = 0.5 * (ik + im_m);
            let o_im = 0.5 * (rm - rk);

            let wr = self.unpack_re[k];
            let wi = self.unpack_im[k];
            let t_re = o_re * wr - o_im * wi;
            let t_im = o_re * wi + o_im * wr;

            let xk_re = e_re + t_re;
            let xk_im = e_im + t_im;
            power[k] = xk_re * xk_re + xk_im * xk_im;

            let xm_re = e_re - t_re;
            let xm_im = t_im - e_im;
            power[m] = xm_re * xm_re + xm_im * xm_im;
        }
    }
}

/// In-place radix-2 Cooley-Tukey FFT. `re.len()` must equal `im.len()` and be a power of two.
pub fn fft_inplace(re: &mut [f64], im: &mut [f64], inverse: bool) {
    let n = re.len();
    if n <= 1 || n != im.len() || !n.is_power_of_two() {
        return;
    }

    let mut j = 0usize;
    for i in 1..n {
        let mut bit = n >> 1;
        while (j & bit) != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j ^= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }

    let sign = if inverse { 1.0 } else { -1.0 };
    let mut len = 2usize;
    while len <= n {
        let half = len >> 1;
        let ang = 2.0 * PI / (len as f64) * sign;
        let wr = ang.cos();
        let wi = ang.sin();
        let mut i = 0usize;
        while i < n {
            let mut cr = 1.0;
            let mut ci = 0.0;
            for k in 0..half {
                let a = i + k;
                let b = a + half;
                let xr = re[b] * cr - im[b] * ci;
                let xi = re[b] * ci + im[b] * cr;
                re[b] = re[a] - xr;
                im[b] = im[a] - xi;
                re[a] += xr;
                im[a] += xi;
                let nr = cr * wr - ci * wi;
                ci = cr * wi + ci * wr;
                cr = nr;
            }
            i += len;
        }
        len <<= 1;
    }

    if inverse {
        let inv_n = 1.0 / (n as f64);
        for k in 0..n {
            re[k] *= inv_n;
            im[k] *= inv_n;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fft_round_trip_recovers_signal() {
        let orig = [1.0, -0.5, 0.25, 0.75, -1.0, 0.0, 0.5, -0.25];
        let mut re = orig;
        let mut im = [0.0; 8];
        fft_inplace(&mut re, &mut im, false);
        fft_inplace(&mut re, &mut im, true);
        for (a, b) in orig.iter().zip(re.iter()) {
            assert!((a - b).abs() < 1e-12);
        }
    }

    #[test]
    fn rfft1024_power_matches_full_complex_fft() {
        let mut full_re = [0.0f64; N1024];
        let mut full_im = [0.0f64; N1024];
        let mut half_re = [0.0f64; M512];
        let mut half_im = [0.0f64; M512];
        for i in 0..N1024 {
            let v = (2.0 * PI * 37.0 * (i as f64) / (N1024 as f64)).sin()
                + 0.4 * (2.0 * PI * 193.0 * (i as f64) / (N1024 as f64)).cos()
                + 0.1 * ((i as f64) / (N1024 as f64));
            full_re[i] = v;
            if i % 2 == 0 {
                half_re[i / 2] = v;
            } else {
                half_im[i / 2] = v;
            }
        }
        fft_inplace(&mut full_re, &mut full_im, false);
        let mut rfft_pow = [0.0f64; M512 + 1];
        Rfft1024Plan::get().rfft_power(&mut half_re, &mut half_im, &mut rfft_pow);
        for k in 0..=M512 {
            let expected = full_re[k] * full_re[k] + full_im[k] * full_im[k];
            assert!((rfft_pow[k] - expected).abs() < 1e-9 * (1.0 + expected));
        }
    }
}
