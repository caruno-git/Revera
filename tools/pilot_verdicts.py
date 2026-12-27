"""Failure-verdict rules shared by tools/pilot.py and tools/pilot_report.py."""
import os


def failures(an, extra=()):
    f = []
    for e in an["events"]:
        if e["scope"] == "spont" and not e.get("soft"):
            f.append(dict(kind=e["kind"], ms=e["ms"], detail=e["detail"], file=os.path.basename(an["base"]), line=e["line"], line2=e["line2"]))
    for m in an["cmd_metrics"]:
        if m.get("FAIL"):
            f.append(dict(kind="resume", ms=m["ms"], detail=f"{m['cmd']}: {m['FAIL']}", file=os.path.basename(an["base"]) + ".log", line=m["line"], line2=None))
    for k in ("player stalled", "call timeout", "not taken", "crash", "http 429"):
        for ms, no, text in an["log_flag_lines"].get(k, []):
            if k == "http 429" and "widevine" not in text.lower():
                continue
            f.append(dict(kind="log:" + k, ms=ms, detail=text, file=os.path.basename(an["base"]) + ".log", line=no, line2=None))
    f.extend(extra)
    return f


def resume_rows(an):
    return [m for m in an["cmd_metrics"] if m["cmd"] in ("resume",)]


def pct(v):
    return None if v is None else round(v, 3)


def fade_failures(an, fname):
    """The resume rise and the pause ramp (build 2009): see tools/uitrace_check.py fade_metrics."""
    f = []
    for r in an.get("rises", []):
        where = dict(file=fname + ".log", line=r["line"], ms=r["ms"])
        if r["t_move_ms"] is None:
            f.append(dict(kind="rise_no_audio", detail=f"resume at {r['ms']}: the element's clock never moved", **where))
            continue
        if r.get("vol_max_before_move") is not None and r["vol_max_before_move"] > 0.01:
            f.append(dict(kind="rise_not_silent", detail=f"element volume {r['vol_max_before_move']} before the clock moved (expected ~0.001)", **where))
        st = r.get("fit_start_after_move_ms")
        if st is not None and abs(st) > 100:
            f.append(dict(kind="rise_start_offset", detail=f"cubic rise starts {st} ms from the clock moving (expected within ~50 ms), fit rms {r.get('fit_rms')}", **where))
        if r.get("to_full_after_move_ms") is None or r["to_full_after_move_ms"] > 750:
            f.append(dict(kind="rise_slow", detail=f"full level {r.get('to_full_after_move_ms')} ms after the clock moved (expected ~500)", **where))
        if r.get("level_ratio_to_own") is not None and r["level_ratio_to_own"] < 0.98:
            f.append(dict(kind="rise_low_end", detail=f"level {r['level_after_median']} 2.5-6 s after = {r['level_ratio_to_own']} of the pre-pause level {r['own']}", **where))
        if r.get("vol_min_after_full") is not None and r["vol_min_after_full"] < 0.9 * r["own"]:
            f.append(dict(kind="rise_dip_after_full", detail=f"volume dipped to {r['vol_min_after_full']} after reaching the level", **where))
    for p in an.get("pause_fades", []):
        where = dict(file=fname + ".log", line=p["line"], ms=p["ms"])
        if p["to_pause_event_ms"] is None:
            f.append(dict(kind="pause_no_event", detail="no element pause event within 3 s", **where))
            continue
        if p["vol_at_pause_event"] is not None and p["vol_at_pause_event"] > 0.05:
            f.append(dict(kind="pause_not_silent", detail=f"element volume {p['vol_at_pause_event']} when the pause event fired", **where))
        if not 100 <= p["to_pause_event_ms"] <= 350:
            f.append(dict(kind="pause_latency", detail=f"pause event {p['to_pause_event_ms']} ms after the command (expected ~160 + call)", **where))
        if not p["monotonic_down"]:
            f.append(dict(kind="pause_not_monotonic", detail=f"ramp {p['ramp']}", **where))
    return f


def boundary_failures(an, limit_s=3.0):
    f = []
    for b in an["boundaries"]:
        gap = b.get("audio_gap_ms")
        if gap is None:
            f.append(dict(kind="boundary_no_audio", ms=b["eng_switch_ms"], detail=f"engine moved to {b['to_title']!r} but no audio progress followed: {b}", file=os.path.basename(an["base"]) + ".log", line=b["line"]))
            continue
        if gap > limit_s * 1000:
            f.append(dict(kind="boundary_gap", ms=b["eng_switch_ms"], detail=f"{gap} ms of silence between songs ({b['from_title']!r} -> {b['to_title']!r})", file=os.path.basename(an["base"]) + ".log", line=b["line"]))
        v = b.get("new_vol_min_1.5s_to_4s")
        if v is not None and v < 0.9:
            f.append(dict(kind="boundary_low_volume", ms=b["eng_switch_ms"], detail=f"new song volume min {v} 1.5-4 s after its start", file=os.path.basename(an["base"]) + ".log", line=b["line"]))
    return f


def xfade_failures(an, own=1.0):
    """The crossfade scenario: the 3 natural ends (2 with crossfade, 1 without) of X_crossfade."""
    # the ramp itself is not a "low volume" anomaly: those inside a crossfade window (log line -> switch) are expected
    f = [x for x in failures(an) if not (x["kind"] == "low_volume" and any(c["log"] and c["log"][0][0] - 500 <= x["ms"] <= c["switch_ms"] + 500 for c in an["crossfades"]))]
    xf = an["crossfades"]
    if len(xf) < 3:
        f.append(dict(kind="boundaries_missing", detail=f"{len(xf)} natural song changes seen, 3 expected", file="X_crossfade.log"))
    for i, x in enumerate(xf):
        tag = "crossfade" if i < 2 else "crossfade 0"
        gap = x.get("audio_gap_ms")
        if gap is not None and gap > 1000 and i < 2:
            f.append(dict(kind="xfade_gap", ms=x["switch_ms"], detail=f"{tag}: {gap} ms with no audio progress at the switch", file="X_crossfade.log", line=x["line"]))
        if x["level_3_6s_after_min"] is not None and x["level_3_6s_after_min"] < 0.9 * own:
            f.append(dict(kind="xfade_stuck_low", ms=x["switch_ms"], detail=f"{tag}: level {x['level_3_6s_after_min']} 3-6 s after the new song started", file="X_crossfade.log", line=x["line"]))
        if i < 2 and x["longest_below_0_1_ms"] > 1500:
            f.append(dict(kind="xfade_long_low", ms=x["switch_ms"], detail=f"{tag}: {x['longest_below_0_1_ms']} ms below volume 0.1", file="X_crossfade.log", line=x["line"]))
        if i >= 2 and x["vol_min_overall"] < 0.9 * own:
            f.append(dict(kind="xfade_off_still_fading", ms=x["switch_ms"], detail=f"crossfade 0: volume fell to {x['vol_min_overall']} around the switch", file="X_crossfade.log", line=x["line"]))
    return f


def timer_failures(timers, error_file, metric_file):
    """Evaluate page visibility and timer-throttling checks captured during long pauses."""
    f = []
    for lab, c in (timers or {}).items():
        if "error" in c:
            f.append(dict(kind="timer_check", detail=f"{lab}: {c['error']}", file=error_file))
        else:
            if c.get("vis") != "visible":
                f.append(dict(kind="visibility", detail=f"{lab}: visibilityState={c['vis']} hidden={c['hidden']} after {c['after_s']} s", file=metric_file))
            if max(c["chain8x38_ms"]) > 800:
                f.append(dict(kind="timer_throttled", detail=f"{lab}: 8 x setTimeout(38) took {c['chain8x38_ms']} ms after {c['after_s']} s", file=metric_file))
    return f
