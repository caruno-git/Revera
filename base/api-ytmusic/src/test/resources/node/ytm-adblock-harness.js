'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync(process.argv[2], 'utf8');
const scenario = process.argv[3];
const playerUrl = 'https://music.youtube.com/youtubei/v1/player?prettyPrint=false';
const payload = () => ({
  videoDetails: { videoId: 'recording-1', title: 'Track' },
  streamingData: { adaptiveFormats: [{ url: 'https://audio.invalid/stream?sig=kept' }] },
  playabilityStatus: { status: 'OK' },
  adPlacements: [{ ad: 1 }], playerAds: [{ ad: 2 }], adSlots: [{ ad: 3 }],
});
function make(host = 'music.youtube.com', child = false) {
  const calls = [];
  let reply = () => new Response(JSON.stringify(payload()), { status: 201, headers: { 'content-type': 'application/json', 'x-player': 'kept' } });
  class XHR {
    open(method, url, ...rest) { this.opened = [method, url, ...rest]; this.responseType = ''; this.raw = ''; }
    get response() { return this.raw; }
    get responseText() {
      if (this.responseType !== '' && this.responseType !== 'text') throw new DOMException('Invalid response type', 'InvalidStateError');
      return this.raw;
    }
  }
  const sandbox = {
    URL, Headers, Response, Request, XMLHttpRequest: XHR,
    location: { hostname: host, origin: 'https://' + host, href: 'https://' + host + '/' },
    fetch: function(...args) { calls.push({ receiver: this, args }); return Promise.resolve().then(() => reply(...args)); },
  };
  sandbox.window = sandbox;
  sandbox.top = child ? {} : sandbox;
  vm.createContext(sandbox);
  const run = expression => vm.runInContext(expression, sandbox);
  const originalParse = run('JSON.parse');
  const originalFetch = sandbox.fetch;
  const originalXHR = sandbox.XMLHttpRequest;
  vm.runInContext(script, sandbox);
  return { sandbox, run, calls, originalParse, originalFetch, originalXHR, setReply: fn => { reply = fn; } };
}
function clean(data) {
  for (const k of ['adPlacements', 'playerAds', 'adSlots']) assert.equal(data[k], undefined, k);
  assert.equal(data.videoDetails.videoId, 'recording-1');
  assert.equal(data.streamingData.adaptiveFormats[0].url, 'https://audio.invalid/stream?sig=kept');
  assert.equal(data.playabilityStatus.status, 'OK');
}
(async () => {
  if (scenario === 'initial') {
    const env = make(); const { sandbox: w, run } = env;
    w.ytInitialPlayerResponse = payload(); clean(w.ytInitialPlayerResponse);
    w.ytInitialPlayerResponse.adPlacements = [{ later: 1 }];
    assert.equal(w.ytInitialPlayerResponse.adPlacements, undefined);
    const replacement = payload(); w.ytInitialPlayerResponse = replacement; clean(replacement);
    w.playerResponse = payload(); assert.equal(w.playerResponse.adPlacements, undefined);
    const parsed = run('JSON.parse(' + JSON.stringify(JSON.stringify({ ...payload(), playerResponse: payload(), unrelated: { adPlacements: [1] } })) + ')');
    clean(parsed); clean(parsed.playerResponse);
    assert.equal(parsed.unrelated.adPlacements.length, 1, 'no recursive deletion of unrelated metadata');
    const array = run('JSON.parse(' + JSON.stringify(JSON.stringify([{ playerResponse: payload() }])) + ')');
    clean(array[0].playerResponse);
    assert.equal(run('JSON.parse("null")'), null);
    assert.equal(run('JSON.parse("42")'), 42);
    assert.throws(() => run('JSON.parse("broken")'));
    assert.equal(run('JSON.parse(\'{"value":3}\', (k,v) => k === "value" ? v+4 : v).value'), 7, 'reviver retained');
    const hooked = run('JSON.parse'); vm.runInContext(script, w);
    assert.equal(run('JSON.parse'), hooked, 'duplicate injection does not stack proxies');
    assert.ok(w.__reveraYtmAdBlock.stats().pruned >= 9);
    assert.ok(w.__reveraYtmAdBlock.stats().blockedWrites >= 1);
  } else if (scenario === 'network') {
    const env = make(); const { sandbox: w } = env;
    let original;
    env.setReply(() => {
      original = new Response(JSON.stringify(payload()), { status: 201, statusText: 'Created', headers: { 'x-player': 'kept' } });
      Object.defineProperties(original, { url: { value: playerUrl }, redirected: { value: true } });
      return original;
    });
    const request = new Request(playerUrl, { method: 'POST', body: 'unchanged' });
    const options = { credentials: 'include' };
    const response = await w.fetch(request, options);
    assert.equal(env.calls.length, 1); assert.equal(env.calls[0].args[0], request); assert.equal(env.calls[0].args[1], options);
    assert.equal(response.status, 201); assert.equal(response.statusText, 'Created');
    assert.equal(response.headers.get('x-player'), 'kept'); assert.equal(response.url, playerUrl); assert.equal(response.redirected, true);
    clean(await response.json());
    assert.equal(original.bodyUsed, false, 'original body is not consumed');
    const next = await w.fetch('/youtubei/v1/next'); clean(JSON.parse(await next.text()));
    const browse = await w.fetch('/youtubei/v1/browse'); assert.equal((await browse.json()).adPlacements.length, 1);
    const foreign = await w.fetch('https://elsewhere.invalid/youtubei/v1/player'); assert.equal((await foreign.json()).playerAds.length, 1);
    env.setReply(() => new Response('<html>not json</html>', { status: 503 }));
    const html = await w.fetch(playerUrl); assert.equal(html.status, 503); assert.equal(await html.text(), '<html>not json</html>');
    const failure = new Error('network unavailable'); env.setReply(() => { throw failure; });
    await assert.rejects(w.fetch(playerUrl), e => e === failure);

    const xhr = new w.XMLHttpRequest(); xhr.open('POST', playerUrl, true);
    xhr.raw = JSON.stringify(payload()); clean(JSON.parse(xhr.responseText));
    const count = w.__reveraYtmAdBlock.stats().xhrResponses;
    xhr.responseText; xhr.response; assert.equal(w.__reveraYtmAdBlock.stats().xhrResponses, count, 'cached response');
    xhr.raw = '{"adPlacements":'; assert.equal(xhr.responseText, xhr.raw, 'partial JSON passes through');
    xhr.raw = JSON.stringify(payload()); clean(JSON.parse(xhr.responseText));
    xhr.open('POST', '/youtubei/v1/player'); xhr.responseType = 'json'; xhr.raw = payload(); clean(xhr.response);
    assert.throws(() => xhr.responseText, e => e.name === 'InvalidStateError');
    xhr.open('GET', '/youtubei/v1/browse'); xhr.raw = JSON.stringify(payload());
    assert.equal(JSON.parse(xhr.responseText).playerAds.length, 1, 'reused XHR loses the player override');
    xhr.open('GET', playerUrl); xhr.responseType = 'arraybuffer'; xhr.raw = new ArrayBuffer(4);
    assert.equal(xhr.response, xhr.raw, 'binary responses stay intact');
    assert.ok(w.__reveraYtmAdBlock.stats().fetchResponses >= 2);
  } else if (scenario === 'scope') {
    for (const env of [make('accounts.google.com'), make('www.youtube.com'), make('music.youtube.com', true)]) {
      assert.equal(env.run('JSON.parse'), env.originalParse);
      assert.equal(env.sandbox.fetch, env.originalFetch);
      assert.equal(env.sandbox.XMLHttpRequest, env.originalXHR);
      assert.equal(env.sandbox.__reveraYtmAdBlock, undefined);
    }
  } else throw new Error('Unknown scenario');
  console.log(JSON.stringify({ ok: true, scenario }));
})().catch(e => { console.error(e); process.exitCode = 1; });
