"""Fade, crossfade, boundary, and log-flag analyzers for tools/uitrace_check.py."""
import re


def natural_boundaries(traces, merged, samples, cmds, near_fn):
    """Song changes the engine made by itself (end of a song): when the old audio ended, when the new began, at what volume."""
    out = []
    S = [s for s in samples if not s[7]]
    ok = lambda u: u not in ("", "null", "None")
    for i in range(1, len(traces)):
        a, b = traces[i - 1], traces[i]
        if a["eng_uri"] == b["eng_uri"] or not ok(a["eng_uri"]) or not ok(b["eng_uri"]):
            continue
        if near_fn(cmds, b["ms"], ("next", "previous", "swipenext", "play"), before=1500, after=1500):
            continue
        cand = [j for j, sp in enumerate(merged) if sp[1] >= a["ms"] - 2500 and sp[0] <= b["ms"] + 1500]
        k = cand[0] if cand else None
        d = dict(eng_switch_ms=b["ms"], from_title=a["eng_title"], to_title=b["eng_title"], old_eng_pos=a["eng_pos"], old_dur=a["ui_dur"], line=b["no"])
        if k is not None:
            d["old_audio_end_ms"] = merged[k][1]
            d["switch_after_audio_end_ms"] = b["ms"] - merged[k][1]
            if merged[k][1] > b["ms"] + 1500:      # one unbroken span across the switch: no silence at all
                st, el = b["ms"], merged[k][2]
                d["audio_gap_ms"] = 0
            elif k + 1 < len(merged) and merged[k + 1][0] - merged[k][1] < 12000:
                st, el = merged[k + 1][0], merged[k + 1][2]
                d["audio_gap_ms"] = st - merged[k][1]
            else:
                st = None
            if st is not None:
                d["new_audio_start_ms"] = st
                v = [r[4] for r in S if r[1] == el and st + 1500 <= r[0] <= st + 4000]
                d["new_vol_min_1.5s_to_4s"] = min(v) if v else None
        out.append(d)
    return out


def _fit_cubic(rows, t_lo, t_hi, own, model):
    """Best start time t0 (ms) of [model](t - t0) -> 0..1, vol = own * k^3, over the samples in [t_lo, t_hi]. -> (t0, rms)"""
    pts = [(r[0], r[4]) for r in rows if t_lo <= r[0] <= t_hi]
    if len(pts) < 4:
        return None, None
    best = None
    for t0 in range(int(t_lo) - 300, int(t_hi) + 1, 4):
        e = sum((v - max(0.001, own * model(t - t0) ** 3)) ** 2 for t, v in pts)
        if best is None or e < best[0]:
            best = (e, t0)
    return best[1], round((best[0] / len(pts)) ** 0.5, 4)


def fade_metrics(samples, events, cmds, rise_ms=500, pause_ms=160):
    """Per resume: when the element is silent, when its clock moves, when the volume starts to rise (cubic fit),
    how long to the full level, the level reached. Per pause: the ramp down (cubic fit) and the pause event."""
    S = [s for s in samples if not s[7]]
    rises, pauses = [], []
    for idx, (ms, name, no) in enumerate(cmds):
        nxt = cmds[idx + 1][0] if idx + 1 < len(cmds) else ms + 20000
        before = [s for s in S if s[0] <= ms]
        if not before:
            continue
        last = before[-1]
        el, ct0 = last[1], last[2]
        E = [s for s in S if s[1] == el]
        if name == "pause" and not last[3]:
            pe = next((e for e in events if e[2] == el and ms <= e[0] <= ms + 3000 and e[1] == "pause"), None)
            lvl = max(s[4] for s in E if ms - 600 <= s[0] <= ms) or last[4]
            ramp = [(s[0] - ms, s[4]) for s in E if ms - 60 <= s[0] <= (pe[0] if pe else ms + 400)]
            d = dict(cmd="pause", ms=ms, line=no, level_before=lvl, to_pause_event_ms=(pe[0] - ms) if pe else None,
                     vol_at_pause_event=pe[4] if pe else None, ramp=ramp[::max(1, len(ramp) // 10)])
            t0, rms = _fit_cubic(E, ms - 50, (pe[0] if pe else ms + 300), lvl, lambda dt: max(0.0, 1 - dt / pause_ms))
            d["fit_start_after_cmd_ms"] = None if t0 is None else t0 - ms
            d["fit_rms"] = rms
            vols = [v for _, v in ramp]
            d["monotonic_down"] = all(b <= a + 0.02 for a, b in zip(vols, vols[1:]))
            pauses.append(d)
        elif name == "resume":
            own = max([s[4] for s in E if ms - 12000 <= s[0] <= ms] or [1.0])  # the level the element is brought back to while paused
            horizon = min(nxt, ms + 12000)
            win = [s for s in E if ms <= s[0] <= horizon]
            tm = next((s for s in win if not s[3] and s[2] > ct0 + 0.03), None)
            d = dict(cmd="resume", ms=ms, line=no, el=el, own=own, ct_before=ct0, t_move_ms=(tm[0] - ms) if tm else None)
            if tm:
                silent = [s for s in win if s[4] <= 0.0015]
                d["t_silent_ms"] = (silent[0][0] - ms) if silent else None
                # media.rise sets the silence ~20-100 ms after the command; until then the element still has the level it
                # was restored to while paused (not heard: paused). From the first sample below half of it, up to the clock
                # moving, it must stay silent.
                setp = next((s for s in win if s[4] < 0.5 * own), None)
                d["t_rise_set_ms"] = (setp[0] - ms) if setp else None
                gate = [s for s in win if setp and setp[0] <= s[0] < tm[0] - 60]
                d["vol_max_before_move"] = max((s[4] for s in gate), default=None)
                d["vol_at_move"] = tm[4]
                # exact (event-stamped) view: volumechange events carry the element's own currentTime at the moment
                vc = [e for e in events if e[2] == el and e[1] == "volumechange" and ms <= e[0] <= horizon]
                sil = next((e for e in vc if e[4] <= 0.0015), None)
                up = next((e for e in vc if sil and e[0] > sil[0] and e[4] > 0.002), None)
                d["ev_silence_set_ms"] = (sil[0] - ms) if sil else None
                d["ev_silence_set_clock_ahead_s"] = round(sil[3] - ct0, 3) if sil else None
                d["ev_rise_first_ms"] = (up[0] - ms) if up else None
                d["ev_rise_first_clock_ahead_s"] = round(up[3] - ct0, 3) if up else None
                t0, rms = _fit_cubic(E, setp[0] if setp else tm[0] - 100, tm[0] + rise_ms + 200, own, lambda dt: min(1.0, max(0.0, dt / rise_ms)))
                d["fit_start_after_move_ms"] = None if t0 is None else t0 - tm[0]
                d["fit_rms"] = rms
                after = [s for s in E if tm[0] + 1000 <= s[0] <= min(horizon - 100, tm[0] + 6000) and not s[3]]
                lvl_end = sorted(s[4] for s in after)[len(after) // 2] if after else None
                d["level_after_median"] = lvl_end
                d["level_ratio_to_own"] = round(lvl_end / own, 3) if lvl_end and own else None
                full = next((s for s in E if s[0] >= tm[0] and s[4] >= 0.98 * own), None)
                d["to_full_after_move_ms"] = (full[0] - tm[0]) if full else None
                low = [s[4] for s in E if (full[0] if full else tm[0]) <= s[0] <= min(horizon - 100, tm[0] + 6000) and not s[3]]
                d["vol_min_after_full"] = min(low) if low else None
                d["ramp"] = [(s[0] - tm[0], s[4]) for s in E if tm[0] - 100 <= s[0] <= tm[0] + 700][::2]
            rises.append(d)
    return rises, pauses


def crossfade_metrics(samples, bounds, traces, other, own=1.0):
    """Per natural song change: the element volume 12 s before to 6 s after the switch (every 500 ms), the longest span at
    volume < 0.1 / < 0.02 while the clock advances, silence (no clock progress) around the switch, the level 3-6 s after."""
    S = [s for s in samples if not s[7]]
    out = []
    xlines = [(o[0], o[3], o[2][:140]) for o in other if "crossfade" in o[2].lower()]
    for b in bounds:
        sw = b["eng_switch_ms"]
        rows = [s for s in S if sw - 12000 <= s[0] <= sw + 6000]
        if not rows:
            continue
        tl = []
        for t in range(-12000, 6001, 500):
            near = min(rows, key=lambda s: abs(s[0] - (sw + t)))
            tl.append((t, near[4], near[1], 0 if near[3] else 1))

        def longest(th):
            best = cur = 0
            start = None
            for a, c in zip(rows, rows[1:]):
                low = c[4] < th and not c[3]
                if low:
                    start = start if start is not None else a[0]
                    cur = c[0] - start
                    best = max(best, cur)
                else:
                    start = None
            return best

        aft = [s[4] for s in rows if sw + 3000 <= s[0] <= sw + 6000]
        pre = [s for s in rows if s[0] < sw - 6500]
        out.append(dict(switch_ms=sw, line=b["line"], from_title=b["from_title"], to_title=b["to_title"], audio_gap_ms=b.get("audio_gap_ms"),
                        vol_before_fade=(pre[-1][4] if pre else None), longest_below_0_1_ms=longest(0.1), longest_below_0_02_ms=longest(0.02),
                        vol_min_overall=min(s[4] for s in rows), level_3_6s_after_min=min(aft) if aft else None,
                        timeline=tl, log=[x for x in xlines if sw - 14000 <= x[0] <= sw + 6000]))
    return out


_LOG_FLAG_PATTERNS = [
    ("player stalled", re.compile(r"player stalled", re.I)),
    ("reload", re.compile(r"(?<![a-z])reload", re.I)),
    ("crossfade", re.compile(r"crossfade", re.I)),
    ("volume", re.compile(r"volume", re.I)),
    ("ad", re.compile(r'\bad (muted|stuck)|ad .*asked the page|blocked ad request|"kind":"ad"', re.I)),
    ("http 429", re.compile(r"http 429", re.I)),
    ("call timeout", re.compile(r"timeout after \d+ ms", re.I)),
    ("not taken", re.compile(r"not taken|command failed|transport failed|page not answering|page silent", re.I)),
    ("crash", re.compile(r"FATAL|AndroidRuntime", re.I)),
]


def log_flags(other):
    out = {}
    for ms, _tag, text, no in other:
        for k, rx in _LOG_FLAG_PATTERNS:
            if rx.search(text):
                out.setdefault(k, []).append((ms, no, text[:200]))
    return out
