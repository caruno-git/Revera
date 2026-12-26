/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.canvas

/**
 * Self-contained JavaScript decoder evaluated inside the attached Spotify Chromium tab via CDP.
 *
 * Primary path parses ISO-BMFF MP4 (`moov`/`stbl` progressive and `moof`/`trun` fragmented tracks,
 * including `tkhd` rotation matrices and `ctts` composition offsets) and decodes H.264 frames in a
 * single sequential O(N) pass through WebCodecs `VideoDecoder`, encoding downscaled JPEG frames on
 * a detached `<canvas>`. Falls back cleanly to a detached muted `<video>` play-through if a clip
 * uses a codec outside WebCodecs AVC. Never attaches elements to the DOM and revokes every handle
 * in `finally`.
 */
internal object DesktopCanvasCdpScript {
    const val INIT_CHUNKS_JS: String = "globalThis.__reveraCanvasChunks = []; delete globalThis.__reveraCanvasResult; 'ok';"
    const val CLEANUP_JS: String = "delete globalThis.__reveraCanvasChunks; delete globalThis.__reveraCanvasResult; 'ok';"

    fun buildAppendChunkJs(base64ChunkLiteral: String): String =
        "if (Array.isArray(globalThis.__reveraCanvasChunks)) globalThis.__reveraCanvasChunks.push($base64ChunkLiteral);"

    fun buildFetchBatchJs(startIndex: Int, count: Int): String = """
(() => {
  const res = globalThis.__reveraCanvasResult;
  if (!res || !Array.isArray(res.frames)) return '';
  return JSON.stringify(res.frames.slice($startIndex, ${startIndex + count}));
})()
""".trim()

    fun buildDecodeJs(maxDimensionPx: Int, targetFps: Int): String = """
(async () => {
  try {
    const chunks = globalThis.__reveraCanvasChunks;
    globalThis.__reveraCanvasChunks = [];
    if (!Array.isArray(chunks) || chunks.length === 0) {
      return JSON.stringify({ ok: false, err: 'empty chunks' });
    }
    const b64 = chunks.join('');
    const bin = atob(b64);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    const maxDim = Math.max(96, Math.min(720, $maxDimensionPx));
    const fps = Math.max(8, Math.min(30, $targetFps));
    const maxFrames = 180;
    const maxDurSec = 10.0;

    const decodeWebCodecs = async () => {
      if (typeof VideoDecoder === 'undefined' || typeof EncodedVideoChunk === 'undefined') return null;
      const dv = new DataView(bytes.buffer);
      const u16 = o => dv.getUint16(o);
      const u32 = o => dv.getUint32(o);
      const i32 = o => dv.getInt32(o);
      const u64 = o => dv.getUint32(o) * 4294967296 + dv.getUint32(o + 4);
      const fourcc = o => String.fromCharCode(bytes[o], bytes[o + 1], bytes[o + 2], bytes[o + 3]);
      const boxes = (start, end) => {
        const out = [];
        let pos = start;
        while (pos + 8 <= end) {
          let sz = u32(pos);
          const t = fourcc(pos + 4);
          let hdr = 8;
          if (sz === 1 && pos + 16 <= end) { sz = u64(pos + 8); hdr = 16; }
          else if (sz === 0) { sz = end - pos; }
          if (sz < hdr || pos + sz > end) break;
          out.push({ t, s: pos + hdr, e: pos + sz, rawStart: pos });
          pos += sz;
        }
        return out;
      };
      const find = (bs, t) => bs.find(b => b.t === t);
      const top = boxes(0, bytes.length);
      const moov = find(top, 'moov');
      if (!moov) return null;
      const moovChildren = boxes(moov.s, moov.e);
      let vid = null;
      for (const trak of moovChildren.filter(b => b.t === 'trak')) {
        const tbs = boxes(trak.s, trak.e);
        const mdia = find(tbs, 'mdia');
        if (!mdia) continue;
        const mbs = boxes(mdia.s, mdia.e);
        const hdlr = find(mbs, 'hdlr');
        if (!hdlr || hdlr.s + 12 > hdlr.e || fourcc(hdlr.s + 8) !== 'vide') continue;
        const mdhd = find(mbs, 'mdhd');
        if (!mdhd) continue;
        const ver = bytes[mdhd.s];
        const timescale = ver === 1 ? u32(mdhd.s + 20) : u32(mdhd.s + 12);
        const minf = find(mbs, 'minf');
        if (!minf) continue;
        const stbl = find(boxes(minf.s, minf.e), 'stbl');
        if (!stbl) continue;
        let trackId = 1;
        let rotation = 0;
        const tkhd = find(tbs, 'tkhd');
        if (tkhd) {
          const tv = bytes[tkhd.s];
          trackId = tv === 1 ? u32(tkhd.s + 20) : u32(tkhd.s + 12);
          const mOff = tkhd.s + (tv === 1 ? 52 : 40);
          if (mOff + 20 <= tkhd.e) {
            const a = i32(mOff) / 65536;
            const b = i32(mOff + 4) / 65536;
            const deg = Math.round(Math.atan2(b, a) * 180 / Math.PI);
            rotation = ((deg % 360) + 360) % 360;
          }
        }
        vid = { trackId, timescale: timescale || 1000, rotation, stbl: boxes(stbl.s, stbl.e) };
        break;
      }
      if (!vid) return null;
      const stsd = find(vid.stbl, 'stsd');
      if (!stsd || stsd.s + 94 > stsd.e) return null;
      const entryOff = stsd.s + 8;
      const entrySz = u32(entryOff);
      if (entryOff + entrySz > stsd.e || entrySz < 86) return null;
      const srcW = u16(entryOff + 32);
      const srcH = u16(entryOff + 34);
      if (srcW <= 0 || srcH <= 0) return null;
      const avcc = find(boxes(entryOff + 86, entryOff + entrySz), 'avcC');
      if (!avcc || avcc.e - avcc.s < 7) return null;
      const desc = bytes.subarray(avcc.s, avcc.e);
      const hex = n => n.toString(16).padStart(2, '0');
      const codecStr = 'avc1.' + hex(desc[1]) + hex(desc[2]) + hex(desc[3]);
      const cfg = { codec: codecStr, codedWidth: srcW, codedHeight: srcH, description: desc };
      const support = await VideoDecoder.isConfigSupported(cfg);
      if (!support || !support.supported) return null;

      const samples = [];
      const stsz = find(vid.stbl, 'stsz');
      const stszCount = stsz ? u32(stsz.s + 8) : 0;
      if (stsz && stszCount > 0) {
        const fixedSz = u32(stsz.s + 4);
        const sizes = new Uint32Array(stszCount);
        for (let i = 0; i < stszCount; i++) sizes[i] = fixedSz || u32(stsz.s + 12 + i * 4);
        const stco = find(vid.stbl, 'stco');
        const co64 = find(vid.stbl, 'co64');
        const chunkOffsets = [];
        if (stco) {
          const n = u32(stco.s + 4);
          for (let i = 0; i < n; i++) chunkOffsets.push(u32(stco.s + 8 + i * 4));
        } else if (co64) {
          const n = u32(co64.s + 4);
          for (let i = 0; i < n; i++) chunkOffsets.push(u64(co64.s + 8 + i * 8));
        }
        const stsc = find(vid.stbl, 'stsc');
        const stscRows = [];
        if (stsc) {
          const n = u32(stsc.s + 4);
          for (let i = 0; i < n; i++) stscRows.push({ first: u32(stsc.s + 8 + i * 12), spc: u32(stsc.s + 12 + i * 12) });
        }
        const offsets = new Float64Array(stszCount);
        let si = 0;
        for (let ci = 0; ci < chunkOffsets.length && si < stszCount; ci++) {
          let spc = 1;
          for (let r = stscRows.length - 1; r >= 0; r--) {
            if (ci + 1 >= stscRows[r].first) { spc = stscRows[r].spc; break; }
          }
          let cur = chunkOffsets[ci];
          for (let k = 0; k < spc && si < stszCount; k++) {
            offsets[si] = cur;
            cur += sizes[si];
            si++;
          }
        }
        const stts = find(vid.stbl, 'stts');
        const dts = new Float64Array(stszCount);
        if (stts) {
          const n = u32(stts.s + 4);
          let curT = 0, ti = 0;
          for (let i = 0; i < n; i++) {
            const cnt = u32(stts.s + 8 + i * 8);
            const delta = u32(stts.s + 12 + i * 8);
            for (let k = 0; k < cnt && ti < stszCount; k++) { dts[ti++] = curT; curT += delta; }
          }
        }
        const pts = new Float64Array(dts);
        const ctts = find(vid.stbl, 'ctts');
        if (ctts) {
          const ver = bytes[ctts.s];
          const n = u32(ctts.s + 4);
          let idx = 0;
          for (let i = 0; i < n; i++) {
            const cnt = u32(ctts.s + 8 + i * 8);
            const off = ver === 1 ? i32(ctts.s + 12 + i * 8) : u32(ctts.s + 12 + i * 8);
            for (let k = 0; k < cnt && idx < stszCount; k++) pts[idx++] += off;
          }
        }
        const stss = find(vid.stbl, 'stss');
        const keys = new Set();
        if (stss) {
          const n = u32(stss.s + 4);
          for (let i = 0; i < n; i++) keys.add(u32(stss.s + 8 + i * 4) - 1);
        }
        for (let i = 0; i < stszCount; i++) {
          const off = offsets[i];
          const sz = sizes[i];
          if (sz <= 0 || off + sz > bytes.length) continue;
          samples.push({ off, sz, ptsUs: Math.round((pts[i] * 1000000) / vid.timescale), key: !stss || keys.has(i) || i === 0 });
        }
      } else {
        let defDur = Math.round(vid.timescale / 24);
        let defSz = 0;
        const mvex = find(moovChildren, 'mvex');
        if (mvex) {
          for (const trex of boxes(mvex.s, mvex.e).filter(b => b.t === 'trex')) {
            if (u32(trex.s + 4) === vid.trackId) {
              defDur = u32(trex.s + 12) || defDur;
              defSz = u32(trex.s + 16);
            }
          }
        }
        let runningTime = 0;
        for (const moof of top.filter(b => b.t === 'moof')) {
          for (const traf of boxes(moof.s, moof.e).filter(b => b.t === 'traf')) {
            const trbs = boxes(traf.s, traf.e);
            const tfhd = find(trbs, 'tfhd');
            if (!tfhd || u32(tfhd.s + 4) !== vid.trackId) continue;
            const flags = (bytes[tfhd.s + 1] << 16) | (bytes[tfhd.s + 2] << 8) | bytes[tfhd.s + 3];
            let p = tfhd.s + 8;
            let baseDataOff = moof.rawStart;
            if (flags & 0x01) { baseDataOff = u64(p); p += 8; }
            if (flags & 0x02) p += 4;
            const fragDur = (flags & 0x08) ? u32(p) : defDur;
            if (flags & 0x08) p += 4;
            const fragSz = (flags & 0x10) ? u32(p) : defSz;
            const tfdt = find(trbs, 'tfdt');
            if (tfdt) runningTime = bytes[tfdt.s] === 1 ? u64(tfdt.s + 4) : u32(tfdt.s + 4);
            for (const trun of trbs.filter(b => b.t === 'trun')) {
              const tflags = (bytes[trun.s + 1] << 16) | (bytes[trun.s + 2] << 8) | bytes[trun.s + 3];
              const count = u32(trun.s + 4);
              let tp = trun.s + 8;
              let dataOff = baseDataOff;
              if (tflags & 0x0001) { dataOff += i32(tp); tp += 4; }
              let firstFlags = null;
              if (tflags & 0x0004) { firstFlags = u32(tp); tp += 4; }
              const trunVer = bytes[trun.s];
              for (let k = 0; k < count; k++) {
                const dur = (tflags & 0x0100) ? u32(tp) : fragDur;
                if (tflags & 0x0100) tp += 4;
                const sz = (tflags & 0x0200) ? u32(tp) : fragSz;
                if (tflags & 0x0200) tp += 4;
                let sFlags = (k === 0 && firstFlags !== null) ? firstFlags : 0;
                if (tflags & 0x0400) { sFlags = u32(tp); tp += 4; }
                let cto = 0;
                if (tflags & 0x0800) { cto = trunVer === 1 ? i32(tp) : u32(tp); tp += 4; }
                const isNonSync = ((sFlags >>> 16) & 1) !== 0;
                if (sz > 0 && dataOff >= 0 && dataOff + sz <= bytes.length) {
                  samples.push({
                    off: dataOff, sz,
                    ptsUs: Math.round(((runningTime + cto) * 1000000) / vid.timescale),
                    key: samples.length === 0 || (k === 0 && !isNonSync) || (!isNonSync && (tflags & 0x0400) !== 0)
                  });
                }
                dataOff += sz;
                runningTime += dur;
              }
            }
          }
        }
      }
      if (samples.length === 0) return null;

      const swapAxes = vid.rotation === 90 || vid.rotation === 270;
      const dispW = swapAxes ? srcH : srcW;
      const dispH = swapAxes ? srcW : srcH;
      const scale = Math.min(1, maxDim / Math.max(dispW, dispH));
      const outW = Math.max(2, Math.round(dispW * scale));
      const outH = Math.max(2, Math.round(dispH * scale));
      const canvas = document.createElement('canvas');
      canvas.width = outW;
      canvas.height = outH;
      const ctx = canvas.getContext('2d', { alpha: false });
      if (!ctx) return null;

      const drawRotated = frame => {
        if (vid.rotation === 0) {
          ctx.drawImage(frame, 0, 0, outW, outH);
          return;
        }
        ctx.save();
        ctx.translate(outW / 2, outH / 2);
        ctx.rotate((vid.rotation * Math.PI) / 180);
        if (swapAxes) ctx.drawImage(frame, -outH / 2, -outW / 2, outH, outW);
        else ctx.drawImage(frame, -outW / 2, -outH / 2, outW, outH);
        ctx.restore();
      };

      const targetIntervalUs = Math.round(1000000 / fps);
      let lastKeptUs = -1e12;
      const captured = [];
      let decErr = null;
      const decoder = new VideoDecoder({
        output: frame => {
          try {
            const ts = frame.timestamp;
            if (ts - lastKeptUs >= targetIntervalUs - 4000 && captured.length < maxFrames) {
              lastKeptUs = ts;
              drawRotated(frame);
              const du = canvas.toDataURL('image/jpeg', 0.74);
              const idx = du.indexOf(',');
              if (idx > 0) captured.push({ tsUs: ts, b64: du.slice(idx + 1) });
            }
          } finally {
            frame.close();
          }
        },
        error: e => { decErr = String(e); }
      });
      try {
        decoder.configure(cfg);
        const maxDurUs = Math.round(maxDurSec * 1000000);
        for (let i = 0; i < samples.length; i++) {
          const s = samples[i];
          if (s.ptsUs > maxDurUs && i > 0) break;
          decoder.decode(new EncodedVideoChunk({
            type: s.key ? 'key' : 'delta',
            timestamp: s.ptsUs,
            data: bytes.subarray(s.off, s.off + s.sz)
          }));
        }
        await decoder.flush();
      } finally {
        try { decoder.close(); } catch (e) { void e; }
      }
      if (decErr || captured.length === 0) return null;
      const frames = [];
      const defaultDelay = Math.round(1000 / fps);
      for (let i = 0; i < captured.length; i++) {
        let dMs = defaultDelay;
        if (i + 1 < captured.length) {
          const diff = Math.round((captured[i + 1].tsUs - captured[i].tsUs) / 1000);
          if (diff >= 20 && diff <= 500) dMs = diff;
        }
        frames.push({ d: dMs, b: captured[i].b64 });
      }
      const totalMs = frames.reduce((acc, f) => acc + f.d, 0);
      return { width: outW, height: outH, durationMs: totalMs, frames };
    };

    const decodeVideoElementFallback = async () => {
      const blob = new Blob([bytes], { type: 'video/mp4' });
      const url = URL.createObjectURL(blob);
      const video = document.createElement('video');
      video.muted = true;
      video.playsInline = true;
      video.preload = 'auto';
      video.src = url;
      try {
        await new Promise((res, rej) => {
          const tm = setTimeout(() => rej(new Error('video metadata timeout')), 4500);
          video.onloadeddata = () => { clearTimeout(tm); res(); };
          video.onerror = () => { clearTimeout(tm); rej(new Error('video element decode error')); };
          video.load();
        });
        const srcW = video.videoWidth || 360;
        const srcH = video.videoHeight || 640;
        const dur = Math.min(Math.max(video.duration || 3.0, 0.5), maxDurSec);
        const scale = Math.min(1, maxDim / Math.max(srcW, srcH));
        const outW = Math.max(2, Math.round(srcW * scale));
        const outH = Math.max(2, Math.round(srcH * scale));
        const canvas = document.createElement('canvas');
        canvas.width = outW;
        canvas.height = outH;
        const ctx = canvas.getContext('2d', { alpha: false });
        if (!ctx) return null;
        const frames = [];
        const stepSec = 1.0 / Math.min(fps, 14);
        const count = Math.max(1, Math.min(90, Math.round(dur / stepSec)));
        const delayMs = Math.round((dur * 1000) / count);
        for (let i = 0; i < count; i++) {
          const t = Math.min(i * (dur / count), Math.max(0, dur - 0.02));
          if (i > 0) {
            await new Promise(res => {
              const tm = setTimeout(res, 400);
              video.addEventListener('seeked', () => { clearTimeout(tm); res(); }, { once: true });
              video.currentTime = t;
            });
          }
          ctx.drawImage(video, 0, 0, outW, outH);
          const du = canvas.toDataURL('image/jpeg', 0.72);
          const idx = du.indexOf(',');
          if (idx > 0) frames.push({ d: delayMs, b: du.slice(idx + 1) });
        }
        return frames.length > 0 ? { width: outW, height: outH, durationMs: frames.length * delayMs, frames } : null;
      } finally {
        video.src = '';
        video.load();
        URL.revokeObjectURL(url);
      }
    };

    const result = (await decodeWebCodecs()) || (await decodeVideoElementFallback());
    if (!result || !result.frames || result.frames.length === 0) {
      return JSON.stringify({ ok: false, err: 'no frames decoded' });
    }
    globalThis.__reveraCanvasResult = result;
    return JSON.stringify({
      ok: true,
      width: result.width,
      height: result.height,
      durationMs: result.durationMs,
      frameCount: result.frames.length
    });
  } catch (e) {
    return JSON.stringify({ ok: false, err: String(e) });
  }
})()
""".trim()
}
