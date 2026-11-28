#!/usr/bin/env node
/**
 * End-to-end test of the ecosystem engine against a live relay.
 *
 *   node web/scripts/ecosystem-e2e.mjs https://your-relay.freebuff.site
 *
 * Creates a throwaway workspace, starts the real example app (examples/notes-app),
 * waits for it to register over the poll loop, invokes its actions from the
 * "panel" side, and checks the results come back. Cleans up after itself.
 */

import { spawn } from 'node:child_process';
import { setTimeout as sleep } from 'node:timers/promises';

const base = (process.argv[2] || '').replace(/\/$/, '');
if (!base) {
  console.error('Usage: node web/scripts/ecosystem-e2e.mjs <relay-url>');
  process.exit(2);
}

let passed = 0;
let failed = 0;
function check(label, ok, detail = '') {
  if (ok) {
    passed += 1;
    console.log(`  PASS  ${label}`);
  } else {
    failed += 1;
    console.log(`  FAIL  ${label}${detail ? `\n        ${detail}` : ''}`);
  }
}

async function call(path, { method = 'GET', key, body } = {}) {
  const response = await fetch(base + path, {
    method,
    headers: { 'content-type': 'application/json', ...(key ? { 'x-aether-key': key } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await response.text();
  let data = {};
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    data = { raw: text.slice(0, 300) };
  }
  return { status: response.status, data };
}

const created = await call('/api/workspaces', { method: 'POST', body: { name: 'ecosystem-e2e' } });
const key = created.data.apiKey;
check('workspace created', created.status === 201 && !!key, JSON.stringify(created.data));

const app = spawn('node', ['examples/notes-app/app.mjs'], {
  env: { ...process.env, AETHER_CLOUD_URL: base, AETHER_CLOUD_KEY: key },
  stdio: ['ignore', 'pipe', 'pipe'],
});
let appLog = '';
app.stdout.on('data', (chunk) => (appLog += chunk));
app.stderr.on('data', (chunk) => (appLog += chunk));

let registered = null;
for (let attempt = 0; attempt < 25 && !registered; attempt += 1) {
  await sleep(700);
  const listed = await call('/api/apps', { key });
  registered = (listed.data.apps || [])[0] || null;
}

check('app registers itself (no inbound port)', !!registered, appLog.slice(-400));
check('app is reported online', registered?.online === true, JSON.stringify(registered));
check('manifest actions are published', registered?.actions?.length === 3, JSON.stringify(registered?.actions));
check('manifest metadata survives', registered?.name === 'Notes' && registered?.version === '1.0.0');

async function waitForJob(action, predicate) {
  const started = Date.now();
  while (Date.now() - started < 20000) {
    const { data } = await call('/api/apps/jobs?limit=20', { key });
    const match = (data.jobs || []).find((job) => job.action === action && predicate(job));
    if (match) return match;
    await sleep(600);
  }
  return null;
}

const added = await call(`/api/apps/${registered.id}/invoke`, {
  method: 'POST',
  key,
  body: { action: 'notes.add', input: { text: 'hello from the ecosystem test' } },
});
check('invoke queues a job', added.status === 201 && !!added.data.job?.id, JSON.stringify(added.data));

const addDone = await waitForJob('notes.add', (job) => job.status === 'done');
check('second app executes the action', !!addDone, JSON.stringify(addDone));
check('action output comes back', /Saved/.test(addDone?.output || ''), addDone?.output);

await call(`/api/apps/${registered.id}/invoke`, {
  method: 'POST',
  key,
  body: { action: 'notes.list', input: {} },
});
const listed = await waitForJob('notes.list', (job) => job.status === 'done');
check('a second action round-trips', /hello from the ecosystem test/.test(listed?.output || ''), listed?.output);

const undeclared = await call(`/api/apps/${registered.id}/invoke`, {
  method: 'POST',
  key,
  body: { action: 'notes.wipeEverything' },
});
check('undeclared actions are refused', undeclared.status === 400, JSON.stringify(undeclared.data));

const badToken = await fetch(`${base}/api/apps/poll`, {
  method: 'POST',
  headers: { 'x-aether-app': 'aetha_not_a_real_token' },
});
check('bad app token is rejected', badToken.status === 401);

const other = await call('/api/workspaces', { method: 'POST', body: { name: 'ecosystem-other' } });
const foreign = await call(`/api/apps/${registered.id}/invoke`, {
  method: 'POST',
  key: other.data.apiKey,
  body: { action: 'notes.list' },
});
check('another workspace cannot reach the app', foreign.status === 404, JSON.stringify(foreign.data));
await call('/api/workspaces', { method: 'DELETE', key: other.data.apiKey });

app.kill('SIGKILL');
await call('/api/workspaces', { method: 'DELETE', key });
const gone = await call('/api/apps', { key });
check('cleanup removes the workspace', gone.status === 401, `status ${gone.status}`);

console.log(`\n  ${passed}/${passed + failed} passed`);
process.exit(failed === 0 ? 0 : 1);
