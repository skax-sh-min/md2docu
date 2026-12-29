const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const templates = join(__dirname, '..', '..', 'main', 'resources', 'templates');
const adminHtml = readFileSync(join(templates, 'admin.html'), 'utf8');
const adminScript = adminHtml.match(/<script>([\s\S]*?)<\/script>/)[1];
const indexHtml = readFileSync(join(templates, 'index.html'), 'utf8');
const indexScript = indexHtml.match(/<script>([\s\S]*?)<\/script>/)[1];
const flush = () => new Promise(resolve => setImmediate(resolve));

function harness(source, html) {
  const nodes = new Map();
  const requests = [];
  let interval;
  let timeout;
  let confirmation = true;
  const document = { getElementById(id) {
    assert(html.includes('id="' + id + '"'), 'Missing template element: ' + id);
    if (!nodes.has(id)) {
      const classes = new Set(['d-none']);
      nodes.set(id, {
        id, textContent: '', innerHTML: '', disabled: false, listeners: {},
        classList: {
          toggle(name, force) { if (force) classes.add(name); else classes.delete(name); },
          add(name) { classes.add(name); },
          remove(name) { classes.delete(name); },
          contains(name) { return classes.has(name); }
        },
        addEventListener(event, callback) { this.listeners[event] = callback; }
      });
    }
    return nodes.get(id);
  }};
  vm.runInNewContext(source, {
    document,
    fetch(url, options) {
      return new Promise((resolve, reject) => requests.push({
        url, options,
        respond(data, status = 200) { resolve({ ok: status >= 200 && status < 300, status, json: async () => data }); },
        fail() { reject(new Error('offline')); }
      }));
    },
    confirm() { return confirmation; },
    setInterval(callback) { interval = callback; },
    setTimeout(callback) { timeout = callback; }
  });
  return {
    requests, node: document.getElementById,
    click(id) { document.getElementById(id).listeners.click(); },
    poll() { return interval(); },
    retry() { return timeout(); },
    hasRetry() { return typeof timeout === 'function'; },
    confirm(value) { confirmation = value; }
  };
}

function connected(overrides = {}) {
  return {
    available: true, csrfToken: 'csrf-token', connection: 'CONNECTED',
    launcherUrl: 'http://127.0.0.1:7070', appId: 'md2docu', mode: 'OK',
    update: { source: 'github', current: '1.0', latest: '2.0', available: true,
      canCheck: true, canApply: true, canRestart: true, ...overrides }
  };
}

test('admin page renders launcher data as text and gates available actions', async () => {
  const h = harness(adminScript, adminHtml);
  h.requests[0].respond(connected({ notes: '<img src=x onerror=alert(1)>',
    job: { stage: 'waiting-stop', waitReason: '변환 중' } }));
  await flush();
  assert.equal(h.node('admin-notes').textContent, '<img src=x onerror=alert(1)>');
  assert.equal(h.node('admin-notes').innerHTML, '');
  assert.match(h.node('admin-job').textContent, /waiting-stop.*변환 중/);
  for (const id of ['check', 'apply', 'cancel', 'restart']) assert.equal(h.node('admin-' + id).disabled, false);
  assert.equal(h.node('admin-cancel-restart').disabled, true);
  assert(h.node('admin-connection-error').classList.contains('d-none'));
});

test('admin page uses session CSRF token and selected version, then refreshes', async () => {
  const h = harness(adminScript, adminHtml);
  h.requests[0].respond(connected());
  await flush();
  h.click('admin-apply');
  assert.equal(h.requests[1].url, '/api/admin/launcher/apply');
  assert.equal(h.requests[1].options.headers['X-CSRF-Token'], 'csrf-token');
  assert.deepEqual(JSON.parse(h.requests[1].options.body), { version: '2.0' });
  assert.equal(h.node('admin-restart').disabled, true);
  h.requests[1].respond({ message: '요청 접수' }, 202);
  await flush();
  assert.equal(h.node('admin-message').textContent, '요청 접수');
  assert.equal(h.requests[2].url, '/api/admin/launcher?live=true');
  h.requests[2].respond(connected({ available: false, canApply: false }));
  await flush();
  assert.equal(h.node('admin-apply').disabled, true);
});

test('restart confirmation, failures and reconnection are visible', async () => {
  const h = harness(adminScript, adminHtml);
  h.requests[0].respond(connected());
  await flush();
  h.confirm(false);
  h.click('admin-restart');
  assert.equal(h.requests.length, 1);
  h.confirm(true);
  h.click('admin-restart');
  h.requests[1].respond({ error: '거절됨' }, 403);
  await flush();
  assert.match(h.node('admin-message').textContent, /거절됨/);
  h.requests[2].fail();
  await flush();
  assert.equal(h.node('admin-restart').disabled, true);
  assert(!h.node('admin-connection-error').classList.contains('d-none'));
  h.poll();
  h.requests[3].respond(connected());
  await flush();
  assert.equal(h.node('admin-restart').disabled, false);
});

test('live polling enables cancellation when an update begins waiting', async () => {
  const h = harness(adminScript, adminHtml);
  assert.equal(h.requests[0].url, '/api/admin/launcher?live=true');
  h.requests[0].respond(connected());
  await flush();
  assert.equal(h.node('admin-cancel').disabled, true);
  h.poll();
  h.requests[1].respond(connected({ job: { stage: 'waiting-stop', waitReason: '변환 중' } }));
  await flush();
  assert.equal(h.node('admin-cancel').disabled, false);
});

test('admin page explains unavailable API and disabled permissions', async () => {
  const h = harness(adminScript, adminHtml);
  h.requests[0].respond({ available: true, connection: 'CONNECTED', mode: 'UNMANAGED', update: null });
  await flush();
  assert.match(h.node('admin-connection').textContent, /현재 연결 상태 미확인/);
  assert.match(h.node('admin-api-hint').textContent, /앱용 API/);
  h.poll();
  h.requests[1].respond(connected({ canCheck: false, canRestart: false }));
  await flush();
  assert.match(h.node('admin-api-hint').textContent, /업데이트 확인.*재시작/);
  assert.equal(h.node('admin-check').disabled, true);
  assert.equal(h.node('admin-restart').disabled, true);
});

test('admin page exposes lifecycle waiting and can cancel an app restart', async () => {
  const h = harness(adminScript, adminHtml);
  h.requests[0].respond(connected({ lifecycleOperation: {
    operation: 'restart', stage: 'waiting-stop', waitReason: '문서 변환 중'
  }}));
  await flush();
  assert.match(h.node('admin-lifecycle').textContent, /restart.*waiting-stop.*문서 변환 중/);
  assert.equal(h.node('admin-cancel-restart').disabled, false);
  h.click('admin-cancel-restart');
  assert.equal(h.requests[1].url, '/api/admin/launcher/cancel-restart');
  h.requests[1].respond({ message: '재시작 취소' }, 202);
  await flush();
  assert.equal(h.node('admin-message').textContent, '재시작 취소');
});

test('main-page admin link appears only for an available launcher', async () => {
  const source = indexScript.slice(indexScript.indexOf('  async function updateAdminLink()'));
  const h = harness(source, indexHtml);
  h.requests[0].respond({ available: false });
  await flush();
  assert(h.node('admin-settings-link').classList.contains('d-none'));
  h.retry();
  h.requests[1].respond({ available: true });
  await flush();
  assert(!h.node('admin-settings-link').classList.contains('d-none'));
  h.retry();
  h.requests[2].fail();
  await flush();
  assert(h.node('admin-settings-link').classList.contains('d-none'));
});

test('main-page local access denial stays hidden without polling', async () => {
  const source = indexScript.slice(indexScript.indexOf('  async function updateAdminLink()'));
  const h = harness(source, indexHtml);
  h.requests[0].respond({}, 404);
  await flush();
  assert(h.node('admin-settings-link').classList.contains('d-none'));
  assert.equal(h.hasRetry(), false);
});
