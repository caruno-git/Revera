// Run the actual bridge against a page fixture; no browser, network or device is used.
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync(process.argv[2], 'utf8');

function page(initialDevices) {
  let devices = initialDevices, clock = 1700000000000, reads = 0, fail = false;
  class Document {}
  class Media {
    constructor() { this.paused = true; this.muted = false; this.volume = 1; this.currentTime = 17.374; }
    addEventListener() {}
  }
  const media = new Media();
  const player = { getState: () => null, getEvents: () => ({ addListener() {} }) };
  const values = {
    PlayerAPI: player,
    PlaybackAPI: { getVolume: async () => 1 },
    LibraryAPI: {}, TokenProvider: {},
    PlayerSDK: { harmony: { _streamer: { _playerPromise: Promise.resolve({ _player: media }) } } },
    ConnectDevicesAPI: { getDevices: async () => { reads++; if (fail) throw new Error('offline'); return devices; } },
  };
  const entries = new Map(Object.entries(values).map(([name, value]) => [Symbol(name), value]));
  const platform = { getRegistry: () => ({ _map: entries, resolve: key => entries.get(key) }), getGraphQLLoader: () => ({}) };
  const root = { __reactContainer$fixture: { memoizedProps: { value: platform } }, querySelectorAll: () => [] };
  const window = { addEventListener() {}, __mspHostPost() {} };
  const document = { body: root, getElementById: () => root, addEventListener() {} };
  class Clock extends Date { static now() { return clock; } }
  vm.runInNewContext(script, {
    window, document, Document, HTMLMediaElement: Media, navigator: {}, location: { pathname: '/preferences' },
    Date: Clock, setTimeout: () => 1, clearTimeout() {},
  });
  assert.equal(window.Myspoti.version, 1, 'the real bridge must finish service discovery');
  return {
    state: () => window.Myspoti.call(1, 'media.state', {}),
    devices(value) { devices = value; },
    advance() { clock += 6001; },
    fail() { fail = true; },
    recover() { fail = false; },
    reads: () => reads,
  };
}

(async () => {
  for (const [devices, active, remote] of [
    [[], false, false],
    [[{ isLocal: true, isActive: false }], false, false],
    [[{ isLocal: true, isActive: true }], true, false],
    [[{ isLocal: false, isActive: true }], false, true],
    [[{ isLocal: true, isActive: false }, { isLocal: false, isActive: true }], false, true],
  ]) {
    const state = await page(devices).state();
    assert.equal(state.active, active);
    assert.equal(state.remote, remote, 'only a positively active non-local device is remote playback');
  }
  const cached = page([{ isLocal: false, isActive: true }]);
  assert.equal((await cached.state()).remote, true);
  cached.devices([]);
  assert.equal((await cached.state()).remote, true, 'cache stays internally consistent');
  assert.equal(cached.reads(), 1);
  cached.advance();
  assert.equal((await cached.state()).remote, false, 'a successful empty list clears the old remote flag');
  assert.equal(cached.reads(), 2);

  const offline = page([{ isLocal: false, isActive: true }]);
  await offline.state(); offline.advance(); offline.fail();
  const failed = await offline.state();
  // The page must not reuse a positive ownership observation after a failed lookup.
  // Kotlin's readMedia retains only a conservative prior remote=true hold.
  assert.equal(failed.active, null, 'a failed read must not claim local ownership');
  assert.equal(failed.remote, null, 'a failed read is unknown, not remote=false');
  assert.equal(offline.reads(), 2);
  offline.recover();
  const restored = await offline.state();
  assert.equal(offline.reads(), 3, 'failure invalidates the device cache');
  assert.equal(restored.remote, true, 'successful retry restores positive remote evidence');
  offline.devices([]); offline.advance();
  assert.equal((await offline.state()).remote, false, 'only a successful empty result clears remote ownership');
  const unknown = page([]); unknown.fail();
  const initialFailure = await unknown.state();
  assert.equal(initialFailure.active, null, 'an initial failure cannot establish local ownership');
  assert.equal(initialFailure.remote, null, 'an initial failure is unknown');
  console.log('Connect device state: all scenarios passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
