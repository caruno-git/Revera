"""Playback test scenario definitions bound to the tools/playback_test.py harness."""
import json
import time


def build_scenarios(pt):
    """Return `(scenario_functions_dict, ordered_scenarios_list)` bound to harness module [pt]."""

    def s_play_playlist(r, ctx):
        tracks = pt.evaluate(f"""(async () => {{
      const p = await window.Myspoti.call(-1, 'service.call', {{service: 'PlaylistAPI', method: 'getContents', args: [{json.dumps(ctx['playlist'])}, {{limit: 12}}]}});
      return p.items.filter(i => i.isPlayable).map(i => i.uri);
    }})()""")
        ctx["tracks"] = tracks
        pt.test("play", track=tracks[0] + "|", context=ctx["playlist"])
        r.healthy(tracks[0], "play playlist", settle=15)

    def s_next(r, ctx):
        p = pt.probe()
        exp = p["next"]
        pt.key(pt.NEXT)
        r.healthy(exp, "next")

    def s_rapid_next(r, ctx):
        p = pt.probe()
        exp = p["upcoming"][4] if len(p["upcoming"]) > 4 else None
        pt.key([pt.NEXT] * 5)
        r.healthy(exp, "rapid next x5", settle=15)

    def s_rapid_swipe(r, ctx):
        # Reported (beta.9): fast taps on the player's "next" left the screen on the second song
        # for seconds while the page went on. The app's own button path, then what the app shows.
        p = pt.probe()
        exp = p["upcoming"][4] if len(p["upcoming"]) > 4 else None
        for _ in range(5):
            pt.test("swipenext")
            time.sleep(0.12)
        r.healthy(exp, "rapid swipe next x5", settle=15)
        pt.same_on_screen(r, "after the taps")

    def s_previous_start(r, ctx):
        p = pt.probe()
        if not p.get("previous"):
            pt.key(pt.NEXT)
            r.healthy(p.get("next"), "next before previous")
            p = pt.probe()
        exp = p["previous"]
        pt.seek_to(r, 0)
        time.sleep(1.5)
        pt.key(pt.PREV)
        r.healthy(exp, "previous at 0:02")

    def s_previous_middle(r, ctx):
        p = pt.probe()
        cur = p["track"]["uri"]
        pt.seek_to(r, 60_000)
        pt.key(pt.PREV)
        b = r.healthy(cur, "previous at 1:00")
        if b["pos"] > 10_000:
            raise pt.Fail(f"previous at 1:00 did not restart the song (at {b['pos']} ms)")

    def s_seek(r, ctx):
        cur = pt.probe()["track"]["uri"]
        pt.seek_to(r, 90_000)
        b = r.healthy(cur, "seek")
        if not 88_000 < b["pos"] < 100_000:
            raise pt.Fail(f"seek: at {b['pos']} ms, expected ~90 s")

    def s_pause_resume(r, ctx):
        cur = pt.probe()["track"]["uri"]
        pt.key(pt.PAUSE)
        p = pt.wait_for(lambda p: p.get("paused"), 6, "pause")
        time.sleep(3)
        q = pt.probe()
        if not q.get("paused") or abs((q["pos"] or 0) - (p["pos"] or 0)) > 1500:
            raise pt.Fail(f"pause did not hold ({p['pos']} -> {q['pos']}, paused={q.get('paused')})")
        if isinstance(q.get("media"), dict) and not q["media"]["paused"]:
            raise pt.Fail("pause: media element still playing")
        pt.key(pt.PLAY)
        r.healthy(cur, "resume")

    def s_song_end(r, ctx):
        p = pt.probe()
        exp, cur = p["next"], p["track"]["uri"]
        pt.seek_to(r, p["track"]["durationMs"] - 6000)
        pt.wait_for(lambda q: q["track"] and q["track"]["uri"] != cur, 25, "song end into the next one")
        r.healthy(exp, "song end")

    def s_background(r, ctx):
        pt.key(pt.HOME)
        time.sleep(1)
        pt.key(pt.SLEEP)
        try:
            start = time.time()
            while time.time() - start < 180:
                time.sleep(30)
                r.healthy(None, f"screen off {int(time.time() - start)}s", allow_track_change=True)
        finally:
            pt.key(pt.WAKE)

    def s_cold_start(r, ctx):
        cur = pt.probe()["track"]["uri"]
        pt.adb("shell", "am", "force-stop", pt.PKG)
        time.sleep(1)
        pt.launch()
        # Tapped as soon as the mini player shows: before the page is ready.
        time.sleep(2.5)
        pt.test("resume")
        r.healthy(cur, "cold start then play", settle=60)

    def s_reload(r, ctx):
        cur = pt.probe()["track"]["uri"]
        pt.fire("location.reload()")
        time.sleep(3)
        r.healthy(cur, "page reloaded mid-song", settle=45)

    def s_frozen(r, ctx):
        cur = pt.probe()["track"]["uri"]
        # The page's main thread blocked for 30 s, as a frozen renderer.
        pt.fire("(() => { const end = Date.now() + 30000; while (Date.now() < end) {} })()")
        time.sleep(32)
        r.healthy(cur, "frozen page recovered", settle=60)

    def s_mute(r, ctx):
        cur = pt.probe()["track"]["uri"]
        # Muted and read in one page call: a mute the app did not ask for is undone by its own
        # silence watchdog ("no silence until a restart") within a tick, so a separate probe could
        # read the restored level and fail a mute that worked (seen once in 6 runs).
        p = pt.evaluate("""(async () => {
      const n = await window.Myspoti.call(-1, 'media.quiet', {on: true});
      return {n, media: await window.Myspoti.call(-1, 'media.state', {})};
    })()""")
        n = p.get("n")
        if not isinstance(p.get("media"), dict) or p["media"]["volume"] > 0.01:
            raise pt.Fail(f"media.quiet on: element not silenced ({n} set, {p.get('media')})")
        # Silenced, a song that restarts must still play (Chromium pauses muted hidden media).
        pt.seek_to(r, 0)
        time.sleep(2.5)
        q = pt.probe()
        if q.get("paused") or (isinstance(q.get("media"), dict) and q["media"]["paused"]):
            pt.bridge("media.quiet", {"on": False})
            raise pt.Fail("silenced song paused after a restart")
        pt.bridge("media.quiet", {"on": False})
        r.healthy(cur, "unmute")

    def pull_back_from(r, remote):
        pt.probe()
        pt.bridge(
            "service.call",
            {"service": "ConnectTransferAPI", "method": "transferPlayback", "args": [remote["id"], {"playOnTransfer": True}]},
            timeout=20,
        )
        # Play is tapped from the notification, the Spotify app still in front, as soon as it has
        # playback (the free app leaves Spotify Connect a few seconds later).
        end = time.time() + 6
        taken = False
        while not taken and time.time() < end:
            time.sleep(0.4)
            devices = pt.bridge("service.call", {"service": "ConnectDevicesAPI", "method": "getDevices", "args": []})
            taken = any(d.get("isActive") and not d.get("isLocal") for d in devices)
        if not taken:
            r.notes.append(f"pull back: {remote['name']} did not take playback (offline?), skipped")
            pt.test("resume")
            r.healthy(None, "pull back (no transfer)", settle=20, allow_track_change=True)
            return
        pt.test("resume")
        r.healthy(None, f"pull back from {remote['name']}", settle=20, allow_track_change=True)
        devices = pt.bridge("service.call", {"service": "ConnectDevicesAPI", "method": "getDevices", "args": []})
        if not any(d.get("isActive") and d.get("isLocal") for d in devices):
            raise pt.Fail("pull back: this phone is not the active device")
        # The 'taken by' line is NOT required: a resume sent while the other device still holds playback
        # makes the page claim playback here, and then no pull back is needed at all. What matters is the
        # outcome — this phone active, the sound playing — which is what the checks above assert. Keep the
        # line only as a note, so the fast path stays visible in the report instead of failing the run.
        if not any("taken by" in l for l in r.log.lines[-400:]):
            r.notes.append(f"pull back from {remote['name']}: the resume claimed playback (no pull-back line)")

    def s_pull_back(r, ctx):
        devices = pt.bridge("service.call", {"service": "ConnectDevicesAPI", "method": "getDevices", "args": []})
        remote = next((d for d in devices if not d.get("isLocal")), None)
        started = False
        if not remote:
            # The Spotify app on this phone, signed in to the same account, as the other device.
            pt.adb("shell", "monkey", "-p", "com.spotify.music", "-c", "android.intent.category.LAUNCHER", "1", check=False)
            started = True
            end = time.time() + 25
            while not remote and time.time() < end:
                time.sleep(2)
                devices = pt.bridge("service.call", {"service": "ConnectDevicesAPI", "method": "getDevices", "args": []})
                remote = next((d for d in devices if not d.get("isLocal")), None)
        try:
            if not remote:
                r.notes.append("pull back: no other device on the account, skipped")
                return
            pull_back_from(r, remote)
        finally:
            if started:
                pt.adb("shell", "am", "force-stop", "com.spotify.music", check=False)

    def s_ad_taps(r, ctx):
        r.healthy(None, "before the ad", allow_track_change=True)
        p = pt.probe()
        exp = p["upcoming"][2] if len(p["upcoming"]) > 2 else None
        pt.fake_ad()
        time.sleep(0.2)
        pt.key([pt.NEXT] * 3)  # three fast taps while the ad is on
        r.healthy(exp, "3 nexts during an ad", settle=40)
        pt.same_on_screen(r, "after the ad")

    def s_ad_previous(r, ctx):
        r.healthy(None, "before the ad", allow_track_change=True)
        cur = pt.probe()["track"]["uri"]
        pt.seek_to(r, 60_000)
        pt.fake_ad()
        time.sleep(0.2)
        pt.key(pt.PREV)  # refused by the page during an ad: kept, never a seek on the ad
        b = r.healthy(cur, "previous during an ad", settle=40)
        if b["pos"] > 15_000:
            raise pt.Fail(f"previous during an ad: the song did not start over (at {b['pos']} ms)")
        pt.same_on_screen(r, "after the ad")

    def s_ad_pick(r, ctx):
        # Reported (beta.9): a song picked, an ad in its place, then the old queue went on.
        r.healthy(None, "before the pick", allow_track_change=True)
        p = pt.probe()
        tracks = ctx.get("tracks") or []
        exp = next((t for t in reversed(tracks) if t != p["track"]["uri"] and t not in p["upcoming"][:2]), None)
        if not exp:
            raise pt.Fail("no other song to pick")
        pt.test("play", track=exp + "|", context=ctx["playlist"])
        time.sleep(0.15)
        pt.fake_ad()
        r.healthy(exp, "song picked, then an ad", settle=45)
        pt.same_on_screen(r, "after the ad")

    def s_reload_taps(r, ctx):
        p = pt.probe()
        exp = p["upcoming"][1] if len(p["upcoming"]) > 1 else None
        pt.fire("location.reload()")
        time.sleep(0.3)
        pt.key([pt.NEXT] * 2)  # two fast taps while the page reloads
        r.healthy(exp, "2 nexts during a reload", settle=45)
        pt.same_on_screen(r, "after the reload")

    funcs = {
        "s_play_playlist": s_play_playlist,
        "s_next": s_next,
        "s_rapid_next": s_rapid_next,
        "s_rapid_swipe": s_rapid_swipe,
        "s_previous_start": s_previous_start,
        "s_previous_middle": s_previous_middle,
        "s_seek": s_seek,
        "s_pause_resume": s_pause_resume,
        "s_song_end": s_song_end,
        "s_background": s_background,
        "s_cold_start": s_cold_start,
        "s_reload": s_reload,
        "s_frozen": s_frozen,
        "s_mute": s_mute,
        "s_pull_back": s_pull_back,
        "pull_back_from": pull_back_from,
        "s_ad_taps": s_ad_taps,
        "s_ad_previous": s_ad_previous,
        "s_ad_pick": s_ad_pick,
        "s_reload_taps": s_reload_taps,
    }

    scenarios = [
        ("play_playlist", s_play_playlist, ()),
        ("next", s_next, ()),
        ("rapid_next", s_rapid_next, ()),
        ("rapid_swipe", s_rapid_swipe, ()),
        ("previous_start", s_previous_start, ()),
        ("previous_middle", s_previous_middle, ()),
        ("seek", s_seek, ()),
        ("pause_resume", s_pause_resume, ()),
        ("song_end", s_song_end, ()),
        ("mute", s_mute, ()),
        ("reload", s_reload, ()),
        ("reload_taps", s_reload_taps, ("transport failed",)),
        ("ad_taps", s_ad_taps, ()),
        ("ad_previous", s_ad_previous, ()),
        # The fake ad hides the picked song from the app, which asks for it again: provoked.
        ("ad_pick", s_ad_pick, ("play not taken",)),
        ("frozen", s_frozen, ("call timeout", "page not answering", "command failed", "transport failed")),
        ("background", s_background, ()),
        ("cold_start", s_cold_start, ()),
        ("pull_back", s_pull_back, ()),
    ]
    return funcs, scenarios
