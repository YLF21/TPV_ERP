const { performance } = require('node:perf_hooks');
const { readTextLimited } = require('./terminal-linking.cjs');

const MAX_DRIFT_MS = 120000;
const TIMEOUT_MS = 5000;

async function checkStartupClock({ url, request = fetch, now = Date.now,
  monotonic = () => performance.now() }) {
  try {
    const started = now();
    const tick = monotonic();
    const response = await request(url, {
      method: 'GET', redirect: 'error', cache: 'no-store',
      signal: AbortSignal.timeout(TIMEOUT_MS),
      headers: { accept: 'application/json', 'cache-control': 'no-cache' }
    });
    if (!response.ok || !(response.headers.get('content-type') || '').includes('application/json')) {
      return { status: 'UNAVAILABLE' };
    }
    const body = JSON.parse(await readTextLimited(response, 1024));
    const elapsed = monotonic() - tick;
    const finished = now();
    if (!Number.isSafeInteger(body.serverEpochMillis) || body.serverEpochMillis <= 0
        || elapsed < 0 || elapsed > TIMEOUT_MS
        || Math.abs(finished - started - elapsed) > 1000) {
      return { status: 'UNAVAILABLE' };
    }
    // UTC epoch comparison, using the request midpoint to allow for network latency.
    const driftMs = started + elapsed / 2 - body.serverEpochMillis;
    return { status: Math.abs(driftMs) > MAX_DRIFT_MS ? 'MISMATCH' : 'OK', driftMs };
  } catch {
    return { status: 'UNAVAILABLE' };
  }
}

const messages = {
  es: {
    mismatch: 'La hora de este equipo no coincide con la del servidor.',
    fix: 'La diferencia supera los 2 minutos. Corrige la fecha y hora de Windows y reinicia el programa.',
    unavailable: 'No se pudo comprobar la hora con el servidor.',
    connection: 'Comprueba que el servidor esté encendido y que haya conexión. Después reinicia el programa. No se ha podido determinar si la hora es correcta.',
    close: 'Cerrar programa', restart: 'Reiniciar programa'
  },
  en: {
    mismatch: 'This computer’s time does not match the server’s time.',
    fix: 'The difference exceeds 2 minutes. Correct the Windows date and time, then restart the application.',
    unavailable: 'The time could not be checked with the server.',
    connection: 'Check that the server is running and connected, then restart the application. The clock could not be verified.',
    close: 'Close application', restart: 'Restart application'
  },
  zh: {
    mismatch: '此电脑的时间与服务器时间不一致。',
    fix: '时间差超过2分钟。请更正 Windows 日期和时间，然后重启软件。',
    unavailable: '无法向服务器核对时间。',
    connection: '请检查服务器是否已启动以及网络连接，然后重启软件。目前无法确认时间是否正确。',
    close: '关闭软件', restart: '重启软件'
  }
};

// One promise per process: activation/reload must neither bypass nor repeat the startup check.
function createStartupClockGate({ app, dialog, appName, check }) {
  let pending;
  return () => pending ||= (async () => {
    const result = await check();
    if (result.status === 'OK') return true;
    const locale = app.getLocale().toLowerCase().split(/[-_]/)[0];
    const text = messages[locale] || messages.es;
    const mismatch = result.status === 'MISMATCH';
    const choice = await dialog.showMessageBox({
      type: 'error', title: appName,
      message: mismatch ? text.mismatch : text.unavailable,
      detail: mismatch ? text.fix : text.connection,
      buttons: [text.close, text.restart], defaultId: 1, cancelId: 0, noLink: true
    });
    if (choice.response === 1) app.relaunch();
    app.quit();
    return false;
  })();
}

module.exports = { checkStartupClock, createStartupClockGate, MAX_DRIFT_MS };
