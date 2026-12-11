import { test } from 'vitest';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { checkStartupClock, createStartupClockGate } from './startup-clock.cjs';

const instant = Date.parse('2026-12-08T12:00:00Z');
const json = value => new Response(JSON.stringify(value), { headers: { 'content-type': 'application/json' } });
function sample(drift, elapsed = 0, clockJump = 0) {
  let wallReads = 0, ticks = 0;
  return {
    url: 'https://store.example/api/v1/startup/time',
    now: () => instant + drift + (wallReads++ ? elapsed + clockJump : 0),
    monotonic: () => ticks++ ? elapsed : 0,
    request: async () => json({ serverEpochMillis: instant + elapsed / 2 })
  };
}

for (const drift of [-120001, -120000, -119999, 0, 119999, 120000, 120001]) {
  test(`clock offset ${drift} ms respects the inclusive two minute margin`, async () => {
    const result = await checkStartupClock(sample(drift));
    assert.equal(result.status, Math.abs(drift) > 120000 ? 'MISMATCH' : 'OK');
    assert.equal(result.driftMs, drift);
  });
}
test('network round trip is accounted for using a monotonic clock', async () => {
  assert.equal((await checkStartupClock(sample(119500, 3000))).status, 'OK');
});
test('timezone is irrelevant: comparison uses UTC epoch milliseconds', async () => {
  const options = sample(0);
  options.request = async () => json({ serverEpochMillis: Date.parse('2026-12-08T13:00:00+01:00') });
  assert.equal((await checkStartupClock(options)).status, 'OK');
});
test('a clock change during the check or excessive latency cannot pass', async () => {
  assert.equal((await checkStartupClock(sample(0, 100, -600000))).status, 'UNAVAILABLE');
  assert.equal((await checkStartupClock(sample(0, 5001))).status, 'UNAVAILABLE');
});
for (const value of [{}, { serverEpochMillis: '1780000000000' }, { serverEpochMillis: null }, { serverEpochMillis: -1 }]) {
  test(`invalid time response ${JSON.stringify(value)} blocks startup`, async () => {
    assert.equal((await checkStartupClock({ ...sample(0), request: async () => json(value) })).status, 'UNAVAILABLE');
  });
}
test('offline, old backend, HTML response and oversized body are unavailable, not a clock mismatch', async () => {
  for (const request of [
    async () => { throw new Error('offline'); },
    async () => new Response('', { status: 404 }),
    async () => new Response('<html>login</html>'),
    async () => json({ serverEpochMillis: instant, extra: 'x'.repeat(2048) })
  ]) assert.equal((await checkStartupClock({ ...sample(0), request })).status, 'UNAVAILABLE');
});
test('request has a timeout, bypasses caches, refuses redirects and sends no credentials', async () => {
  await checkStartupClock({ ...sample(0), request: async (url, options) => {
    assert.equal(url, 'https://store.example/api/v1/startup/time');
    assert.equal(options.cache, 'no-store');
    assert.equal(options.redirect, 'error');
    assert.ok(options.signal instanceof AbortSignal);
    assert.equal(options.headers.authorization, undefined);
    return json({ serverEpochMillis: instant });
  } });
});
for (const response of [0, 1]) {
  test(`blocking dialog ${response === 1 ? 'restarts' : 'closes'} without opening the app`, async () => {
    const calls = [];
    const gate = createStartupClockGate({ appName: 'esPOS',
      app: { getLocale: () => 'es-ES', quit: () => calls.push('quit'), relaunch: () => calls.push('relaunch') },
      check: async () => { calls.push('check'); return { status: 'MISMATCH' }; },
      dialog: { showMessageBox: async options => {
        assert.deepEqual(options.buttons, ['Cerrar programa', 'Reiniciar programa']);
        assert.equal(options.cancelId, 0);
        assert.match(options.detail, /2 minutos/);
        calls.push('dialog'); return { response };
      } }
    });
    assert.deepEqual(await Promise.all([gate(), gate()]), [false, false]);
    assert.deepEqual(calls, response === 1 ? ['check', 'dialog', 'relaunch', 'quit'] : ['check', 'dialog', 'quit']);
  });
}
test('success is checked once and never shows a blocking dialog', async () => {
  let checks = 0;
  const gate = createStartupClockGate({ app: {}, dialog: {},
    check: async () => { checks++; return { status: 'OK' }; } });
  assert.deepEqual(await Promise.all([gate(), gate()]), [true, true]);
  assert.equal(checks, 1);
});
test('connection failures explain that the clock could not be verified', async () => {
  const gate = createStartupClockGate({ appName: 'esPOS',
    app: { getLocale: () => 'es', quit() {} }, check: async () => ({ status: 'UNAVAILABLE' }),
    dialog: { showMessageBox: async options => {
      assert.match(options.message, /No se pudo comprobar/);
      assert.doesNotMatch(options.detail, /supera los 2/);
      return { response: 0 };
    } }
  });
  assert.equal(await gate(), false);
});

const main = fs.readFileSync(new URL('./main.cjs', import.meta.url), 'utf8');
const boot = main.slice(main.indexOf('app.whenReady().then('), main.indexOf('\napp.on("will-quit"'));
test('a fresh packaged installation can open the linking wizard without a server identity', async () => {
  const calls = [];
  let bootPromise;
  vm.runInNewContext(boot, {
    app: { isPackaged: true, whenReady: () => ({ then: fn => { bootPromise = fn(); } }) },
    initializeDesktopRuntime: async () => {}, linkingStorage: { read: () => null },
    startupClockGate: async () => assert.fail('No approved server exists yet'),
    startupReady: false, customerDisplayWindowed: false,
    customerDisplayController: { start() {} }, createWindow: () => calls.push('wizard'),
    connectionRecovery: null, process: { env: {} },
    dialog: { showErrorBox: () => assert.fail('Unexpected startup exception') }
  });
  await bootPromise;
  assert.deepEqual(calls, ['wizard']);
});

test('app activation cannot open a window while startup is blocked', () => {
  const activate = main.slice(main.indexOf('app.on("activate"'));
  for (const ready of [false, true]) {
    let handler, opened = 0;
    vm.runInNewContext(activate, {
      app: { on: (event, fn) => { handler = fn; } }, startupReady: ready,
      BrowserWindow: { getAllWindows: () => [] }, createWindow: () => opened++
    });
    handler();
    assert.equal(opened, ready ? 1 : 0);
  }
});

for (const kind of ['venta', 'gestion']) {
  for (const allowed of [false, true]) {
    test(`${kind} ${allowed ? 'opens' : 'does not open'} its window after startup clock result`, async () => {
      const calls = [];
      let bootPromise;
      vm.runInNewContext(boot, {
        app: { isPackaged: true, whenReady: () => ({ then: fn => { bootPromise = fn(); } }), quit: () => calls.push('quit') },
        initializeDesktopRuntime: async () => calls.push('initialize'),
        linkingStorage: { read: () => ({ identity: { terminalId: 'approved' } }) },
        startupClockGate: async () => { calls.push('clock'); return allowed; },
        startupReady: false, customerDisplayWindowed: false, desktopAppConfig: { key: kind },
        customerDisplayController: { start: () => calls.push('display') },
        createWindow: () => calls.push('window'), connectionRecovery: { startMonitor: () => calls.push('monitor') },
        dialog: { showErrorBox: () => assert.fail('Unexpected startup exception') }, process: { env: {} }
      });
      await bootPromise;
      assert.deepEqual(calls, allowed ? ['initialize', 'clock', 'display', 'window', 'monitor'] : ['initialize', 'clock']);
    });
  }
}
