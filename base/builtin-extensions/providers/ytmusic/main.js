// SPDX-License-Identifier: GPL-3.0-only
// Built-in YouTube Music provider extension for Revera using the generic provider extension API.
'use strict';

var API_BASE = 'https://music.youtube.com/youtubei/v1/';
var CLIENT_VERSION = '1.20251103.01.00';
var VIDEO_ID_RE = /^[A-Za-z0-9_-]{11}$/;
var SONG_SEARCH_PARAMS = 'EgWKAQIIAWoMEAMQBBAJEAoQBRAV';

function getSession() {
  return myspoti.provider.session() || { signedIn: false, active: false, key: 'ytmusic' };
}

function settingBool(key, fallback) {
  var v = myspoti.settings.get(key);
  return v == null ? fallback : Boolean(v);
}

function ytmPost(endpoint, payload, query) {
  var url = API_BASE + endpoint + '?prettyPrint=false';
  if (query) {
    var q = myspoti.query(query);
    if (q) url += '&' + q;
  }
  var lang = (myspoti.locale || 'en').split(/[-_]/)[0] || 'en';
  var body = Object.assign({
    context: {
      client: {
        clientName: 'WEB_REMIX',
        clientVersion: CLIENT_VERSION,
        hl: lang,
        gl: 'US'
      }
    }
  }, payload || {});
  var res = myspoti.provider.http({
    url: url,
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-YouTube-Client-Name': '67',
      'X-YouTube-Client-Version': CLIENT_VERSION
    },
    body: body,
    timeout: 15000
  });
  if (!res || !res.ok) {
    if (res && (res.status === 401 || res.status === 403)) throw new Error('YouTube Music: not signed in');
    throw new Error('YouTube Music HTTP ' + (res ? res.status : 0));
  }
  return res.json();
}

function runsText(obj) {
  if (!obj) return '';
  if (typeof obj.simpleText === 'string') return obj.simpleText;
  if (Array.isArray(obj.runs)) {
    var out = '';
    for (var i = 0; i < obj.runs.length; i++) {
      if (obj.runs[i] && obj.runs[i].text != null) out += obj.runs[i].text;
    }
    return out;
  }
  return '';
}

function bestThumb(node) {
  if (!node) return '';
  var list = node.thumbnails || (node.musicThumbnailRenderer && node.musicThumbnailRenderer.thumbnail && node.musicThumbnailRenderer.thumbnail.thumbnails) || (node.thumbnail && node.thumbnail.thumbnails);
  if (!Array.isArray(list) || list.length === 0) return '';
  return list[list.length - 1].url || '';
}

function parseDurationMs(text) {
  var m = String(text || '').match(/(\d+):(\d{2})(?::(\d{2}))?/);
  if (!m) return 0;
  return m[3] != null
    ? (Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3])) * 1000
    : (Number(m[1]) * 60 + Number(m[2])) * 1000;
}

function norm(s) {
  return String(s || '').toLowerCase().replace(/\([^)]*\)|\[[^\]]*\]/g, ' ').replace(/[^a-z0-9\u0400-\u04ff]+/g, ' ').trim();
}

function collectObjects(node, predicate, out) {
  if (!node || typeof node !== 'object') return;
  if (Array.isArray(node)) {
    for (var i = 0; i < node.length; i++) collectObjects(node[i], predicate, out);
    return;
  }
  if (predicate(node)) out.push(node);
  var keys = Object.keys(node);
  for (var k = 0; k < keys.length; k++) collectObjects(node[keys[k]], predicate, out);
}

function extractVideoId(r) {
  if (r.playlistItemData && typeof r.playlistItemData.videoId === 'string') return r.playlistItemData.videoId;
  var ov = r.overlay && r.overlay.musicItemThumbnailOverlayRenderer && r.overlay.musicItemThumbnailOverlayRenderer.content &&
    r.overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer &&
    r.overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint &&
    r.overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint.watchEndpoint;
  return (ov && typeof ov.videoId === 'string') ? ov.videoId : null;
}

function parseRowItem(r) {
  var cols = r.flexColumns || [];
  var title = cols[0] && cols[0].musicResponsiveListItemFlexColumnRenderer ? runsText(cols[0].musicResponsiveListItemFlexColumnRenderer.text) : '';
  var sub = cols[1] && cols[1].musicResponsiveListItemFlexColumnRenderer ? runsText(cols[1].musicResponsiveListItemFlexColumnRenderer.text) : '';
  var cover = bestThumb(r.thumbnail);
  var vid = extractVideoId(r);
  if (vid && VIDEO_ID_RE.test(vid)) {
    var artist = sub.split('•')[0].trim();
    return {
      kind: 'song',
      uri: 'ytmusic:track:' + vid,
      title: title,
      artist: artist,
      album: '',
      cover: cover,
      durationMs: parseDurationMs(sub)
    };
  }
  var be = r.navigationEndpoint && r.navigationEndpoint.browseEndpoint;
  if (!be || !be.browseId) return null;
  var bid = String(be.browseId);
  if (bid.indexOf('MPREb_') === 0) {
    return { kind: 'album', uri: 'ytmusic:album:' + bid, name: title, artist: sub, cover: cover };
  }
  if (bid.indexOf('UC') === 0) {
    return { kind: 'artist', uri: 'ytmusic:artist:' + bid, name: title, cover: cover };
  }
  var pid = bid.indexOf('VL') === 0 ? bid.substring(2) : bid;
  return { kind: 'playlist', uri: 'ytmusic:playlist:' + pid, name: title, owner: sub, cover: cover };
}

function parseTwoRowItem(r) {
  var title = runsText(r.title);
  var sub = runsText(r.subtitle);
  var cover = bestThumb(r.thumbnailRenderer);
  var nav = r.navigationEndpoint || {};
  if (nav.watchEndpoint && VIDEO_ID_RE.test(nav.watchEndpoint.videoId || '')) {
    return {
      kind: 'song',
      uri: 'ytmusic:track:' + nav.watchEndpoint.videoId,
      title: title,
      artist: sub.split('•')[0].trim(),
      cover: cover,
      durationMs: parseDurationMs(sub)
    };
  }
  var be = nav.browseEndpoint;
  if (!be || !be.browseId) return null;
  var bid = String(be.browseId);
  if (bid.indexOf('MPREb_') === 0) return { kind: 'album', uri: 'ytmusic:album:' + bid, name: title, artist: sub, cover: cover };
  if (bid.indexOf('UC') === 0) return { kind: 'artist', uri: 'ytmusic:artist:' + bid, name: title, cover: cover };
  var pid = bid.indexOf('VL') === 0 ? bid.substring(2) : bid;
  return { kind: 'playlist', uri: 'ytmusic:playlist:' + pid, name: title, owner: sub, cover: cover };
}

function extractContinuation(node) {
  var found = [];
  collectObjects(node, function (o) {
    return (o.nextContinuationData && typeof o.nextContinuationData.continuation === 'string') ||
      (o.continuationCommand && typeof o.continuationCommand.token === 'string');
  }, found);
  for (var i = 0; i < found.length; i++) {
    if (found[i].nextContinuationData && found[i].nextContinuationData.continuation) {
      return found[i].nextContinuationData.continuation;
    }
    if (found[i].continuationCommand && found[i].continuationCommand.token) {
      return found[i].continuationCommand.token;
    }
  }
  return null;
}

function parseHome(resp) {
  var facets = [];
  var chips = [];
  collectObjects(resp, function (o) { return o.chipCloudChipRenderer != null; }, chips);
  for (var c = 0; c < chips.length; c++) {
    var cr = chips[c].chipCloudChipRenderer;
    var be = cr.navigationEndpoint && cr.navigationEndpoint.browseEndpoint;
    if (!be || !be.browseId) continue;
    facets.push({
      id: be.browseId + '|' + (be.params || ''),
      label: runsText(cr.text),
      selected: Boolean(cr.isSelected)
    });
  }
  var sections = [];
  var carousels = [];
  collectObjects(resp, function (o) { return o.musicCarouselShelfRenderer != null; }, carousels);
  for (var i = 0; i < carousels.length; i++) {
    var shelf = carousels[i].musicCarouselShelfRenderer;
    var header = shelf.header && shelf.header.musicCarouselShelfBasicHeaderRenderer;
    var title = header ? runsText(header.title) : '';
    var contents = shelf.contents || [];
    var items = [];
    for (var j = 0; j < contents.length; j++) {
      var entry = contents[j];
      var parsed = entry.musicTwoRowItemRenderer ? parseTwoRowItem(entry.musicTwoRowItemRenderer)
        : (entry.musicResponsiveListItemRenderer ? parseRowItem(entry.musicResponsiveListItemRenderer) : null);
      if (parsed) items.push(parsed);
    }
    if (items.length > 0) sections.push({ title: title, items: items });
  }
  var listNodes = [];
  collectObjects(resp, function (o) {
    return o.sectionListRenderer != null || o.sectionListContinuation != null || o.gridRenderer != null;
  }, listNodes);
  function continuationInItems(items) {
    if (!Array.isArray(items)) return null;
    for (var idx = 0; idx < items.length; idx++) {
      var ci = items[idx] && items[idx].continuationItemRenderer;
      if (ci) {
        var tok = extractContinuation(ci);
        if (tok) return tok;
      }
    }
    return null;
  }
  var continuation = null;
  for (var n = 0; n < listNodes.length && !continuation; n++) {
    var holder = listNodes[n].sectionListRenderer || listNodes[n].sectionListContinuation || listNodes[n].gridRenderer;
    if (holder && holder.continuations) continuation = extractContinuation(holder.continuations);
    if (!continuation && holder && holder.contents) continuation = continuationInItems(holder.contents);
    if (!continuation && holder && holder.items) continuation = continuationInItems(holder.items);
  }
  if (!continuation) {
    var actions = [];
    collectObjects(resp, function (o) { return o.appendContinuationItemsAction != null; }, actions);
    for (var a = 0; a < actions.length && !continuation; a++) {
      continuation = continuationInItems(actions[a].appendContinuationItemsAction.continuationItems);
    }
  }
  return { facets: facets, sections: sections, continuation: continuation || undefined };
}

function parseSearch(resp, tracksOnly) {
  var rows = [];
  collectObjects(resp, function (o) { return o.musicResponsiveListItemRenderer != null; }, rows);
  var tracks = [], albums = [], artists = [], playlists = [];
  for (var i = 0; i < rows.length; i++) {
    var item = parseRowItem(rows[i].musicResponsiveListItemRenderer);
    if (!item) continue;
    if (item.kind === 'song') tracks.push(item);
    else if (!tracksOnly && item.kind === 'album') albums.push(item);
    else if (!tracksOnly && item.kind === 'artist') artists.push(item);
    else if (!tracksOnly && item.kind === 'playlist') playlists.push(item);
  }
  return { tracks: tracks, albums: albums, artists: artists, playlists: playlists };
}

function parseLibrary(resp) {
  var items = [];
  collectObjects(resp, function (o) { return o.musicTwoRowItemRenderer != null; }, items);
  var entries = [];
  for (var i = 0; i < items.length; i++) {
    var parsed = parseTwoRowItem(items[i].musicTwoRowItemRenderer);
    if (!parsed || parsed.kind !== 'playlist') continue;
    entries.push({
      id: parsed.uri,
      uri: parsed.uri,
      name: parsed.name,
      subtitle: parsed.owner || '',
      cover: parsed.cover || '',
      isPlaylist: true
    });
  }
  return { entries: entries };
}

function parsePlaylistSlice(resp) {
  var shelves = [];
  collectObjects(resp, function (o) {
    return o.musicPlaylistShelfRenderer != null || o.musicPlaylistShelfContinuation != null;
  }, shelves);
  var lists = [];
  var shelfObjs = [];
  for (var s = 0; s < shelves.length; s++) {
    var sh = shelves[s].musicPlaylistShelfRenderer || shelves[s].musicPlaylistShelfContinuation;
    if (sh) {
      shelfObjs.push(sh);
      if (Array.isArray(sh.contents)) lists.push(sh.contents);
    }
  }
  if (lists.length === 0) {
    var appends = [];
    collectObjects(resp, function (o) { return o.appendContinuationItemsAction != null; }, appends);
    for (var a = 0; a < appends.length; a++) {
      var act = appends[a].appendContinuationItemsAction;
      var target = String((act && act.targetId) || '').toLowerCase();
      if (target.indexOf('suggest') >= 0 || target.indexOf('recommend') >= 0) continue;
      if (act && Array.isArray(act.continuationItems)) lists.push(act.continuationItems);
    }
  }
  var tracks = [];
  var seen = {};
  for (var l = 0; l < lists.length; l++) {
    var entries = lists[l];
    for (var i = 0; i < entries.length; i++) {
      var row = entries[i] && entries[i].musicResponsiveListItemRenderer;
      if (!row) continue;
      var item = parseRowItem(row);
      if (!item || item.kind !== 'song' || !item.uri) continue;
      if (!seen[item.uri]) {
        seen[item.uri] = true;
        tracks.push(item);
      }
    }
  }
  var continuation = null;
  for (var k = 0; k < shelfObjs.length && !continuation; k++) {
    if (shelfObjs[k].continuations) continuation = extractContinuation(shelfObjs[k].continuations);
  }
  if (!continuation) {
    for (var l2 = 0; l2 < lists.length && !continuation; l2++) {
      for (var j = 0; j < lists[l2].length && !continuation; j++) {
        var ci = lists[l2][j] && lists[l2][j].continuationItemRenderer;
        if (ci) continuation = extractContinuation(ci);
      }
    }
  }
  return { tracks: tracks, continuation: continuation, hasShelf: lists.length > 0 };
}

function parseContext(resp, uri, type) {
  var slice = parsePlaylistSlice(resp);
  var tracks = slice.tracks;
  if (!slice.hasShelf) {
    var rows = [];
    collectObjects(resp, function (o) { return o.musicResponsiveListItemRenderer != null; }, rows);
    var seen = {};
    for (var i = 0; i < rows.length; i++) {
      var item = parseRowItem(rows[i].musicResponsiveListItemRenderer);
      if (item && item.kind === 'song' && item.uri && !seen[item.uri]) {
        seen[item.uri] = true;
        tracks.push(item);
      }
    }
  }
  var headers = [];
  collectObjects(resp, function (o) { return o.musicDetailHeaderRenderer != null || o.musicResponsiveHeaderRenderer != null; }, headers);
  var h = headers[0] ? (headers[0].musicDetailHeaderRenderer || headers[0].musicResponsiveHeaderRenderer) : {};
  return {
    uri: uri,
    type: type,
    name: runsText(h.title) || (type === 'liked' ? 'Liked Music' : ''),
    subtitle: runsText(h.subtitle),
    description: runsText(h.description),
    cover: bestThumb(h.thumbnail) || (tracks[0] ? tracks[0].cover : ''),
    tracks: tracks,
    continuation: slice.continuation || undefined
  };
}

function findBestVideo(track, searchResp) {
  var results = parseSearch(searchResp, true).tracks;
  var wantTitle = norm(track.title);
  var wantArtist = norm(track.artist);
  var wantDur = Number(track.durationMs || 0);
  var best = null, bestScore = -1;
  for (var i = 0; i < results.length; i++) {
    var t = results[i];
    var vid = t.uri.replace('ytmusic:track:', '');
    var nt = norm(t.title), na = norm(t.artist);
    var score = 0;
    if (wantTitle && nt === wantTitle) score += 100;
    else if (wantTitle && (nt.indexOf(wantTitle) >= 0 || wantTitle.indexOf(nt) >= 0)) score += 60;
    else if (wantTitle) continue;
    if (wantArtist && na.indexOf(wantArtist) >= 0) score += 40;
    if (wantDur > 0 && t.durationMs > 0) {
      var diff = Math.abs(wantDur - t.durationMs);
      if (diff <= 3000) score += 40;
      else if (diff <= 10000) score += 20;
      else if (diff > 30000) score -= 40;
    }
    if (score > bestScore) { bestScore = score; best = { videoId: vid, durationMs: t.durationMs || wantDur }; }
  }
  return best;
}

function resolveVideo(track) {
  if (track && typeof track.uri === 'string' && track.uri.indexOf('ytmusic:track:') === 0) {
    var id = track.uri.substring('ytmusic:track:'.length);
    if (VIDEO_ID_RE.test(id)) return { videoId: id, durationMs: Number(track.durationMs || 0) };
  }
  if (!track || !track.title) return null;
  var q = String(track.title) + (track.artist ? ' ' + String(track.artist) : '');
  return findBestVideo(track, ytmPost('search', { query: q, params: SONG_SEARCH_PARAMS }));
}

function findLyricsBrowseId(nextResp) {
  var matches = [];
  collectObjects(nextResp, function (o) {
    var be = o.tabRenderer && o.tabRenderer.endpoint && o.tabRenderer.endpoint.browseEndpoint;
    if (!be || !be.browseId) return false;
    var cfg = be.browseEndpointContextSupportedConfigs && be.browseEndpointContextSupportedConfigs.browseEndpointContextMusicConfig;
    return String(be.browseId).indexOf('MPLYt') === 0 || (cfg && cfg.pageType === 'MUSIC_PAGE_TYPE_TRACK_LYRICS');
  }, matches);
  if (matches.length > 0) return matches[0].tabRenderer.endpoint.browseEndpoint.browseId;
  var fb = [];
  collectObjects(nextResp, function (o) { return o.browseEndpoint && typeof o.browseEndpoint.browseId === 'string' && o.browseEndpoint.browseId.indexOf('MPLYt') === 0; }, fb);
  return fb.length > 0 ? fb[0].browseEndpoint.browseId : null;
}

function parseLyrics(resp) {
  var timed = [];
  collectObjects(resp, function (o) { return Array.isArray(o.timedLyricsData) && o.timedLyricsData.length > 0; }, timed);
  if (timed.length > 0) {
    var lines = [];
    for (var i = 0; i < timed[0].timedLyricsData.length; i++) {
      var item = timed[0].timedLyricsData[i];
      if (!item || !item.lyricLine) continue;
      var range = item.cueRange || {};
      var line = { time: Number(range.startTimeMilliseconds || 0), text: String(item.lyricLine) };
      if (range.endTimeMilliseconds != null) line.end = Number(range.endTimeMilliseconds);
      lines.push(line);
    }
    if (lines.length > 0) return { provider: 'YouTube Music', synced: true, lines: lines };
  }
  var shelves = [];
  collectObjects(resp, function (o) { return o.musicDescriptionShelfRenderer && o.musicDescriptionShelfRenderer.description; }, shelves);
  if (shelves.length > 0) {
    var plain = runsText(shelves[0].musicDescriptionShelfRenderer.description).trim();
    if (plain.length > 0) return { provider: 'YouTube Music', synced: false, plain: plain };
  }
  return null;
}

myspoti.provide('status', function () {
  return getSession().signedIn
    ? { live: true, detail: 'Signed in' }
    : { live: false, detail: 'Sign in to YouTube Music' };
});

myspoti.on('setting', function (ev) {
  if (!ev || !ev.key) return;
  if (ev.key === 'sign_in' && ev.pressed) myspoti.provider.signIn();
  else if (ev.key === 'sign_out' && ev.pressed) myspoti.provider.signOut();
  else myspoti.provider.notifyChanged();
});

myspoti.provide('audio-source', function (track) {
  if (!getSession().signedIn || !settingBool('audio_source', true)) return null;
  if (!track || (track.kind && track.kind !== 'track')) return null;
  var found = resolveVideo(track);
  if (!found) return null;
  return {
    webVideoId: found.videoId,
    durationMs: found.durationMs > 0 ? found.durationMs : undefined,
    source: 'YouTube Music',
    recordingId: found.videoId,
    expiresInMs: 600000
  };
});

myspoti.provide('lyrics', function (track) {
  if (!getSession().signedIn) return { outcome: 'sign-in', detail: 'Sign in to YouTube Music to use its lyrics' };
  var found = resolveVideo(track);
  if (!found) return null;
  var browseId = findLyricsBrowseId(ytmPost('next', { videoId: found.videoId, isAudioOnly: true }));
  if (!browseId) return null;
  return parseLyrics(ytmPost('browse', { browseId: browseId }));
});

myspoti.provide('provider-call', function (req) {
  if (!req || !req.op) return null;
  var p = req.payload || {};
  if (req.op === 'home') {
    var body = p.continuation ? { continuation: p.continuation }
      : (p.facet ? { browseId: p.facet.split('|')[0], params: p.facet.split('|')[1] || undefined } : { browseId: 'FEmusic_home' });
    return parseHome(ytmPost('browse', body, p.continuation ? { ctoken: p.continuation, continuation: p.continuation, type: 'next' } : null));
  }
  if (req.op === 'library') return parseLibrary(ytmPost('browse', { browseId: 'FEmusic_liked_playlists' }));
  if (req.op === 'liked') {
    if (p.continuation) {
      var lSlice = parsePlaylistSlice(ytmPost('browse', { continuation: p.continuation }, { ctoken: p.continuation, continuation: p.continuation, type: 'next' }));
      return { tracks: lSlice.tracks, continuation: lSlice.continuation || undefined };
    }
    return parseContext(ytmPost('browse', { browseId: 'VLLM' }), 'ytmusic:playlist:LM', 'liked');
  }
  if (req.op === 'playlist') {
    if (p.continuation) {
      var pSlice = parsePlaylistSlice(ytmPost('browse', { continuation: p.continuation }, { ctoken: p.continuation, continuation: p.continuation, type: 'next' }));
      return { tracks: pSlice.tracks, continuation: pSlice.continuation || undefined };
    }
    var pid = String(p.uri || '').replace('ytmusic:playlist:', '');
    return parseContext(ytmPost('browse', { browseId: pid.indexOf('VL') === 0 ? pid : 'VL' + pid }), p.uri, 'playlist');
  }
  if (req.op === 'album') {
    var aid = String(p.uri || '').replace('ytmusic:album:', '');
    return parseContext(ytmPost('browse', { browseId: aid }), p.uri, 'album');
  }
  if (req.op === 'artist') {
    var arid = String(p.uri || '').replace('ytmusic:artist:', '');
    var ctx = parseContext(ytmPost('browse', { browseId: arid }), p.uri, 'artist');
    return { uri: p.uri, name: ctx.name, cover: ctx.cover, topTracks: ctx.tracks, albums: [] };
  }
  if (req.op === 'search') return parseSearch(ytmPost('search', { query: String(p.query || '') }), p.type === 'tracks');
  if (req.op === 'track') {
    var vid = String(p.uri || '').replace('ytmusic:track:', '');
    var n = ytmPost('next', { videoId: vid, isAudioOnly: true });
    var found = parseSearch(n, true).tracks[0];
    return found || { uri: p.uri, title: '', artist: '', durationMs: 0 };
  }
  return null;
});
