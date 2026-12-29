// Only for a disposable, isolated loopback drill. No credentials, HAR or response dumps.
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const [chrome, admin, api, file, policy, isolated] = process.argv.slice(2);
const local = value => /^http:\/\/127\.0\.0\.1:\d+$/.test(value) && new URL(value).origin === value;
if (isolated !== '--isolated-no-user-data' || !local(admin) || !local(api) || !['token', 'tokenless'].includes(policy)) {
  throw new Error('Require Chrome, two isolated loopback origins, manifest, token|tokenless, --isolated-no-user-data');
}
const assets = Object.keys(JSON.parse(readFileSync(file, 'utf8')).assets);
if (!assets.includes('/') || !assets.every(path => path === '/' || /^\/assets\/[\w.-]+\.(js|css)$/.test(path))) {
  throw new Error('Use a verified Admin manifest containing only the entry and built JS/CSS');
}
const allowed = new Set(assets.map(path => admin + path));
const overview = api + '/api/v1/admin/overview';
const expected = policy === 'token' ? 401 : 200;
const counts = { static: 0, overview: 0, preflight: 0, blocked: 0, wrongTarget: 0, unexpected: 0 };
const profile = mkdtempSync(join(tmpdir(), 'admin-browser-'));
const child = spawn(chrome, [
  '--headless', '--no-first-run', '--no-default-browser-check', '--disable-background-networking',
  '--disable-extensions', '--disable-sync', '--disable-quic', '--remote-debugging-pipe',
  '--proxy-server=http://127.0.0.1:1', '--proxy-bypass-list=127.0.0.1',
  '--user-data-dir=' + profile, 'about:blank',
], { stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'], env: { HOME: profile, PATH: process.env.PATH } });

let seq = 0;
const pending = new Map();
const call = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  const id = ++seq;
  pending.set(id, { resolve, reject });
  child.stdio[3].write(JSON.stringify({ id, method, params, sessionId }) + '\0');
});
let failed = false;
function terminate() {
  failed = true;
  child.kill('SIGKILL');
  for (const item of pending.values()) item.reject(new Error('Chrome stopped'));
  pending.clear();
}
for (const signal of ['SIGTERM', 'SIGINT']) process.once(signal, terminate);
child.stdio[3].on('error', terminate);
child.on('error', terminate);
child.on('exit', terminate);
const deadline = setTimeout(terminate, 60000);
let buffer = '';
child.stdio[4].setEncoding('utf8').on('data', chunk => {
  buffer += chunk;
  let end;
  while ((end = buffer.indexOf('\0')) !== -1) {
    const { id, method, params, sessionId, result, error } = JSON.parse(buffer.slice(0, end));
    buffer = buffer.slice(end + 1);
    const item = pending.get(id);
    if (item) {
      pending.delete(id);
      error ? item.reject(new Error('CDP command rejected')) : item.resolve(result);
    }
    if (method === 'Fetch.requestPaused') {
      const { requestId, request, redirectedRequestId } = params;
      const sensitive = Object.keys(request.headers).some(key => /^(cookie|authorization|x-admin-token)$/i.test(key));
      const asset = allowed.has(request.url) && request.method === 'GET';
      const read = request.url === overview && ['GET', 'OPTIONS'].includes(request.method);
      const pass = (asset || read) && !sensitive && !redirectedRequestId;
      if (sensitive || redirectedRequestId || !['GET', 'OPTIONS'].includes(request.method)) counts.unexpected++;
      if (request.url.includes('/api/v1/admin/overview') && !read) counts.wrongTarget++;
      if (!pass) counts.blocked++;
      const action = pass ? call('Fetch.continueRequest', { requestId }, sessionId)
        : call('Fetch.failRequest', { requestId, errorReason: 'BlockedByClient' }, sessionId);
      action.catch(terminate);
    }
    if (method === 'Network.responseReceived') {
      const { url, status, mimeType } = params.response;
      if (allowed.has(url) && status === 200) counts.static++;
      if (url === overview) {
        if (params.type === 'Preflight' && [200, 204].includes(status)) counts.preflight++;
        else if (status === expected && mimeType === 'application/json') counts.overview++;
        else counts.unexpected++;
      }
    }
  }
});

try {
  const { targetId } = await call('Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await call('Target.attachToTarget', { targetId, flatten: true });
  const page = (method, params) => call(method, params, sessionId);
  await page('Network.enable');
  await page('Network.setBypassServiceWorker', { bypass: true });
  await page('Network.setCacheDisabled', { cacheDisabled: true });
  await page('Fetch.enable', { patterns: [{ urlPattern: '*', requestStage: 'Request' }] });
  await page('Page.navigate', { url: admin + '/' });
  await delay(6500); // First request, retry and the 5 s overview poll.
  if (failed) throw new Error('browser unavailable');
  const { result } = await page('Runtime.evaluate', {
    expression: '[!!document.querySelector("#root .admin-title"), /^\\d+$/.test(document.querySelector(".kpi-value")?.textContent)]',
    returnByValue: true,
  });
  const [rendered, readable] = result.value;
  const ok = rendered && readable === (policy === 'tokenless') && counts.static >= assets.length
    && counts.overview >= 2 && counts.blocked >= 3 && !counts.wrongTarget && !counts.unexpected;
  console.log(JSON.stringify({ ok, rendered, readable, counts }));
  process.exitCode = ok ? 0 : 1;
} catch {
  console.error('Browser verification incomplete');
  process.exitCode = 1;
} finally {
  clearTimeout(deadline);
  if (child.pid && child.exitCode === null && child.signalCode === null) {
    const exit = once(child, 'exit');
    child.kill('SIGTERM');
    const kill = setTimeout(() => child.kill('SIGKILL'), 2000);
    await exit;
    clearTimeout(kill);
  }
  rmSync(profile, { recursive: true, force: true, maxRetries: 3 });
}
