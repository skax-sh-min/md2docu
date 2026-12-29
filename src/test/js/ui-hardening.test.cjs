const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const html = readFileSync(join(__dirname, '..', '..', 'main', 'resources', 'templates', 'index.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function section(start, end) {
  return script.slice(script.indexOf(start), script.indexOf(end, script.indexOf(start)));
}

test('upload controls use labels and bundled Bootstrap assets', () => {
  assert.doesNotMatch(html, /cdn\.jsdelivr\.net/);
  assert.match(html, /href="\/vendor\/bootstrap\/bootstrap\.min\.css"/);
  assert.match(html, /src="\/vendor\/bootstrap\/bootstrap\.bundle\.min\.js"/);
  assert.match(html, /<label[^>]+id="drop-zone"[^>]+for="file-input"/);
  assert.match(html, /class="visually-hidden" id="file-input"/);
  assert.match(html, /<label[^>]+id="drop-zone-docx"[^>]+for="file-input-docx"/);
});

test('download failure and expiry replace stale result links with recovery guidance', async () => {
  const nodes = new Map();
  const timers = [];
  const clicks = [];
  function node(id) {
    if (!nodes.has(id)) nodes.set(id, {
      id, style: {}, textContent: '', classList: {
        add() {}, remove() {}, toggle() {}
      }, attributes: {}, listeners: {},
      setAttribute(name, value) { this.attributes[name] = value; },
      removeAttribute(name) { delete this.attributes[name]; },
      addEventListener(name, callback) { this.listeners[name] = callback; }
    });
    return nodes.get(id);
  }
  let downloadOk = true;
  const context = {
    document: {
      getElementById: node,
      createElement(tag) {
        return { tag, click() { clicks.push(this); }, remove() {} };
      },
      body: { appendChild() {} }
    },
    fetch: async url => downloadOk
      ? { ok: true, status: 200, blob: async () => ({ url }) }
      : { ok: false, status: 404 },
    setTimeout(callback) { timers.push(callback); return timers.length; },
    clearTimeout() {},
    Date,
    URL: { createObjectURL: () => 'blob:test', revokeObjectURL() {} }
  };
  const source = section('  let resultExpiryTimer = null;', '  function hideResults()');
  vm.runInNewContext(source, context);
  const expiresAt = new Date(Date.now() + 60_000).toISOString();
  await context.showResult({ downloadUrl: '/api/download/job', fileName: 'document.docx', expiresAt, warnings: [] });
  assert.equal(node('result-box').style.display, '');
  assert.equal(clicks.length, 1);
  assert.equal(node('download-link').attributes['aria-disabled'], 'false');
  timers[0]();
  assert.equal(node('download-link').attributes['aria-disabled'], 'true');
  assert.match(node('result-retention').textContent, /다시 변환/);
  downloadOk = false;
  await context.downloadResult();
  assert.equal(node('download-link').attributes['aria-disabled'], 'true');
  assert.match(node('error-box').textContent, /만료되었거나/);
});
