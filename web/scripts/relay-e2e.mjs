#!/usr/bin/env node
/**
 * End-to-end: real host agent → live Cloudflare relay → command → result.
 *
 *   node web/scripts/relay-e2e.mjs https://your-site.freebuff.site
 */

import { spawn } from 'node:child_process';
import { setTimeout as sleep } from 'node:timers/promises';

const base = (process.argv[2] || '').replace(/\/$/, '');
if (!base) {
  console.error('usage: node web/scripts/relay-e2e.mjs <base-url>');
  process.exit(2);
}

let failures = 0;
const check = (label, ok, detail = '') => {
  if (ok) console.log(`PASS  ${label}`);
  else {
    failures += 1;
    console.log(`FAIL  ${label}${detail ? ` — ${detail}` : ''}`);
  }
};

async function api(path, { method = 'GET', body, headers = {} } = {}) {
  const response = await fetch(base + path, {
    method,
    headers: { 'content-type': 'application/json', ...headers },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await response.text();
  let data = {};
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    data = { raw: text.slice(0, 200) };
  }
  return { status: response.status, data };
}

const created = await api('/api/workspaces', { method: 'POST', body: { name: 'Relay E2E' } });
const apiKey = created.data.apiKey;
check('workspace created', created.status === 201 && !!apiKey);

const agent = spawn('node', ['host-agent/agent.js'], {
  env: {
    ...process.env,
    AETHER_PORT: '7799',
    AETHER_CLOUD_URL: base,
    AETHER_CLOUD_KEY: apiKey,
  },
  stdio: ['ignore', 'pipe', 'pipe'],
});

let agentLog = '';
agent.stdout.on('data', (chunk) => {
  agentLog += chunk.toString();
});
agent.stderr.on('data', (chunk) => {
  agentLog += chunk.toString();
});

let device = null;
for (let attempt = 0; attempt < 20 && !device; attempt += 1) {
  await sleep(1000);
  const fleet = await api('/api/devices', { headers: { 'x-aether-key': apiKey } });
  device = (fleet.data.devices || [])[0] || null;
}

check('agent registered over the relay', !!device, agentLog.slice(-300));
check('agent reports online', !!device && device.online === true);
check(
  'stats reached the relay',
  !!device && !!device.stats && typeof device.stats.cpu.percent === 'number',
);

if (device) {
  const queued = await api(`/api/devices/${device.id}/command`, {
    method: 'POST',
    headers: { 'x-aether-key': apiKey },
    body: { action: 'sys.info' },
  });
  check('command queued', queued.status === 201);

  let done = null;
  for (let attempt = 0; attempt < 20 && !done; attempt += 1) {
    await sleep(1000);
    const history = await api('/api/commands', { headers: { 'x-aether-key': apiKey } });
    done = (history.data.commands || []).find(
      (c) => c.action === 'sys.info' && (c.status === 'done' || c.status === 'error'),
    );
  }

  check('agent executed the command', !!done && done.status === 'done', agentLog.slice(-300));
  check(
    'result contains a real host summary',
    !!done && /Kernel|cores|Uptime/.test(done.output || ''),
    done ? done.output : '',
  );
}

agent.kill('SIGKILL');

// Leave no phantom rows behind: the test workspace deletes itself.
const cleaned = await api('/api/workspaces', {
  method: 'DELETE',
  headers: { 'x-aether-key': apiKey },
});
check('workspace cleaned up', cleaned.status === 200 && cleaned.data.ok === true);

console.log(failures === 0 ? '\nRELAY E2E PASSED' : `\n${failures} CHECK(S) FAILED`);
process.exit(failures === 0 ? 0 : 1);
